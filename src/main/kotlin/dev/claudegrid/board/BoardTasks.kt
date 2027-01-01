package dev.claudegrid.board

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.util.concurrency.AppExecutorUtil
import dev.claudegrid.api.GridApiAccess
import dev.claudegrid.api.GridHttpHandler
import dev.claudegrid.api.string
import dev.claudegrid.session.BOARD_OWNER
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.ClaudeSessionManager.Companion.toQuestion
import dev.claudegrid.session.ClaudeSessionManager.Companion.toReport
import dev.claudegrid.session.Delivery
import dev.claudegrid.session.Outcome
import dev.claudegrid.session.SessionReport
import dev.claudegrid.session.SessionStatus
import dev.claudegrid.session.Slides
import dev.claudegrid.session.WorkerSpec
import dev.claudegrid.state.BoardTaskState
import dev.claudegrid.state.ClaudeGridState
import dev.claudegrid.state.OnAccept
import java.awt.Color
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.LocalDate
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.swing.Timer
import kotlin.math.min

/**
 * The tasks of the board: reads and changes the list in the project, starts agents for approved tasks and follows them.
 *
 * What the user asks for is done one after the other on a thread of its own, since that needs the file; it goes to the EDT
 * for the sessions and for what is remembered. What the page shows is made of the list as it was read last and of what the
 * sessions are doing right now, so it never waits for a file.
 */
@Service(Service.Level.PROJECT)
class BoardTasks(private val project: Project) : Disposable {
    private val manager get() = ClaudeSessionManager.getInstance(project)
    private val memory get() = ClaudeGridState.getInstance(project).state
    private val board get() = BoardManager.getInstance(project)
    private val worker = AppExecutorUtil.createBoundedApplicationPoolExecutor("Claude Grid Board", 1)

    /** Replaced in tests. */
    internal var root: Path? = project.basePath?.let(Path::of)
    internal var startTime = START_TIME

    /** What was read last; null until then. */
    @Volatile
    private var known: Known? = null
    private val names = PageKeys()
    private val queue = BoardQueue({ memory }, ::shown)

    private class Known(val settings: BoardSettings, val list: TaskList, val done: Int, val problem: String?)

    /** How a task is shown, by the names of the page. SENT: the user has sent it back, and like READY it waits to be started. */
    internal enum class Shown { IDEA, READY, WORKING, ASK, CHECK, STUCK, SENT }

    /** Tasks an agent has begun with. */
    private val begun = setOf(TaskState.WORKING, TaskState.CHECK, TaskState.STUCK)

    init {
        val connection = project.messageBus.connect(this)
        connection.subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun structureChanged() = sessionsChanged()
            override fun sessionUpdated(session: ClaudeSession) = sessionsChanged()
            override fun maxParallelChanged() = sessionsChanged()
        })
        connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val files = watched().map { FileUtil.toSystemIndependentName(it.toString()) }
                if (events.any { event -> files.any { FileUtil.isAncestor(event.path, it, false) } }) refresh()
            }
        })
    }

    /** Whether the list was read. Until then there is nothing to show, not even that there are no tasks. */
    val isLoaded: Boolean get() = known != null

    /** The project's own, for the theme of the IDE. */
    val colours: Map<String, Color> get() = known?.settings?.colours(BoardColours.isDark()).orEmpty()

    // --- Reading ---

    private val refreshing = AtomicBoolean()

    /** Reads the list again, notes what the agents have done since, and in auto mode gives free agents what is next. */
    fun refresh() {
        // One that waits already will see everything there is.
        if (refreshing.compareAndSet(false, true)) inTurn {
            refreshing.set(false)
            read()
            follow()
            onEdt { compareSoon() }
            sendWaiting()
            startByItself()
        }
    }

    private fun sessionsChanged() {
        publish()
        // What is only kept for the archive has nothing to do with the sessions.
        if (memory.boardTasks.any { it.archivedAt == 0L }) refresh()
    }

    private fun inTurn(action: () -> Unit) {
        if (worker.isShutdown) return
        worker.execute {
            try {
                action()
            } catch (e: ProcessCanceledException) {
                // The project is closed.
            } catch (e: Exception) {
                if (!worker.isShutdown) LOG.warn("The board could not do something", e)
            }
        }
    }

    private fun watched(): List<Path> = known?.settings?.let { listOf(it.tasks, it.settingsFile) }.orEmpty()

    private fun read(): Known {
        val settings = BoardSettings.read(root ?: throw ProcessCanceledException())
        val files = TaskFiles(settings.tasks)
        val now = try {
            settings.problem?.let { throw BoardProblem(it) }
            awaitSaved(files)
            Known(settings, files.read(), files.countArchived(), null)
        } catch (e: BoardProblem) {
            Known(settings, known?.list ?: TaskList(""), known?.done ?: 0, e.message)
        } catch (e: Exception) {
            LOG.info("Cannot read ${settings.tasks}", e)
            Known(settings, known?.list ?: TaskList(""), known?.done ?: 0, "${settings.tasks.fileName} cannot be read: ${e.message ?: e.javaClass.simpleName}")
        }
        val before = known
        names.keep(now.list.tasks.map { it.key })
        known = now
        // Only what the IDE has seen once is watched.
        if (before?.settings?.tasks != settings.tasks) {
            LocalFileSystem.getInstance().refreshNioFiles(listOf(settings.tasks, settings.settingsFile), true, false, null)
        }
        onEdt { publish() }
        return now
    }

    /**
     * The IDE writes a document to the disk a moment after it was saved, and empties the file first. Whoever reads it in
     * between sees an old list or none at all, and would write that back.
     */
    private fun awaitSaved(files: TaskFiles) {
        for (path in listOf(files.list, files.archive)) {
            LocalFileSystem.getInstance().findFileByNioFile(path)?.let(ManagingFS.getInstance()::flushPendingUpdates)
        }
    }

    private fun publish() = project.messageBus.syncPublisher(ClaudeGridListener.TOPIC).tasksChanged()

    /** Runs [action] on the EDT and waits for it. The EDT never waits for this thread. */
    private fun <T> onEdt(action: () -> T): T {
        var result: Result<T>? = null
        ApplicationManager.getApplication().invokeAndWait({ if (!project.isDisposed) result = runCatching(action) }, ModalityState.nonModal())
        return (result ?: throw ProcessCanceledException()).getOrThrow()
    }

    // --- What is remembered on this computer. On the EDT. ---

    private fun remembered(task: ListedTask): BoardTaskState? = task.number?.toString()?.let { key -> memory.boardTasks.find { it.key == key } }

    /** [task] needs a number. It is on the board, unless [change] says otherwise. */
    private fun remember(task: ListedTask, change: BoardTaskState.() -> Unit) {
        val key = checkNotNull(task.number).toString()
        val now = memory.boardTasks.find { it.key == key }?.copy() ?: BoardTaskState().also { it.key = key }
        now.archivedAt = 0
        now.change()
        memory.boardTasks = (memory.boardTasks.filter { it.key != key } + now).takeLast(MAX_REMEMBERED).toMutableList()
        ClaudeGridState.saveSoon(project)
    }

    /** Only a list that is not equal to the old one is saved, so nothing may be changed inside of it. */
    private fun BoardTaskState.copy() = BoardTaskState().also { it.copyFrom(this) }

    private fun forget(task: ListedTask) {
        memory.boardTasks = memory.boardTasks.filterTo(mutableListOf()) { it.key != task.number?.toString() }
        leaveBoard(task)
    }

    private fun leaveBoard(task: ListedTask) {
        task.number?.let { queue.forget(it.toString()) }
        board.forgetDrafts(task.key)
    }

    /** An approval in the file alone does not count: a repository must not be able to start an agent. */
    private fun approvedHere(task: ListedTask) = task.state == TaskState.READY && remembered(task)?.approved == task.fingerprint

    /** An agent on this computer was given [task] as it is now. */
    private fun begunHere(task: ListedTask) = remembered(task)?.let { it.session != null && it.started == task.fingerprint } == true

    // --- Agents ---

    /** What is known about the last session of a task, open or closed. */
    private class Agent(
        val session: ClaudeSession?,
        val report: SessionReport?,
        /** What it has asked while the user was away. */
        val asked: JsonObject?,
        val exists: Boolean,
        /** Claude has not confirmed the last message it was given. */
        val unconfirmed: Boolean,
    )

    private fun agentOf(task: ListedTask): Agent? {
        val id = remembered(task)?.session ?: return null
        // Another caller may have reopened it for something else.
        manager.sessions.find { it.id == id }?.let { return if (it.owner == BOARD_OWNER) Agent(it, it.report, it.setAside, true, it.delivery != null) else null }
        val closed = manager.closedSessions.find { it.id == id }
        return Agent(null, closed?.toReport(), closed?.toQuestion(), closed != null, closed?.undelivered != null)
    }

    /** The open session that works or has worked on [task]. */
    private fun sessionOf(task: ListedTask): ClaudeSession? = agentOf(task)?.session

    /**
     * What [agent] has come to, or null while that is not clear yet. The user may go on in its pane by hand, so a finished
     * one can be working again.
     */
    private fun verdict(agent: Agent): TaskState? {
        val session = agent.session
        val reported = agent.report?.let { if (it.outcome == Outcome.DONE) TaskState.CHECK else TaskState.STUCK }
        if (session == null) return reported ?: TaskState.STUCK
        return when {
            // What it has reported is about the time before the message.
            session.delivery?.pending == true -> TaskState.WORKING
            // After a restart of the IDE it only comes back to its conversation.
            session.status == SessionStatus.STARTING && !session.awaitingPrompt -> reported
            session.status.active -> TaskState.WORKING
            reported != null -> reported
            // Somebody who has interrupted it is about to say something.
            session.status == SessionStatus.IDLE && settlesAt(session) != null -> null
            else -> TaskState.STUCK
        }
    }

    /** When it will be clear what is the matter with [session], unless it says so itself; null if there is nothing to wait for. */
    private fun settlesAt(session: ClaudeSession): Long? = when {
        session.status == SessionStatus.IDLE && session.report == null && session.delivery == null -> session.statusSince + NO_REPORT_TIME
        session.status == SessionStatus.STARTING && session.awaitingPrompt -> session.statusSince + startTime
        else -> null
    }?.takeIf { it > System.currentTimeMillis() }

    /**
     * Claude asks something before it begins, for example whether this folder can be trusted. No hook tells about that; it
     * only takes too long.
     */
    private fun isHeldUp(session: ClaudeSession) =
        session.status == SessionStatus.STARTING && session.awaitingPrompt && settlesAt(session) == null

    private fun shown(task: ListedTask): Shown? = reached(task).let { if (isReported(it) && remembered(task)?.message != null) Shown.SENT else it }

    private fun isReported(shown: Shown?) = shown == Shown.CHECK || shown == Shown.STUCK

    /** How far [task] has come, whatever the user has sent back since. */
    private fun reached(task: ListedTask): Shown? {
        if (task.state == TaskState.DONE) return null
        if (task.state !in begun) return if (approvedHere(task)) Shown.READY else Shown.IDEA
        val agent = agentOf(task)
        // Before the panes are restored, or without an agent on this computer, the list knows best.
        val state = (if (agent != null && manager.isRestored) verdict(agent) else null) ?: task.state
        return when (state) {
            TaskState.CHECK -> Shown.CHECK
            TaskState.STUCK -> Shown.STUCK
            else -> when {
                agent == null -> Shown.STUCK
                agent.session?.status == SessionStatus.NEEDS_INPUT -> Shown.ASK
                agent.session?.let(::isHeldUp) == true -> Shown.ASK
                else -> Shown.WORKING
            }
        }
    }

    /**
     * When auto mode gives [session] the message that waits for it, or null if it does not. One that has lost a message is started
     * again for that, so nobody should be at work there, and the lost one may still come, behind what the user has typed.
     */
    private fun sendsAt(session: ClaudeSession?): Long? {
        val lost = session?.delivery ?: return 0
        if (!lost.mayRepeat) return null
        if (lost.way == Delivery.Way.LEFT) return 0
        val inPane = manager.userIsIn(session)
        val at = (if (inPane) System.currentTimeMillis() else session.statusSince) + manager.confirmTime
        if (at > System.currentTimeMillis()) lookAgain(at)
        return at.takeUnless { inPane }
    }

    /** Why a message is still here although it was given to [agent], in one sentence; null if it was not, or is on its way. */
    private fun whyLost(task: ListedTask, agent: Agent?): String? {
        if (remembered(task)?.sending != true || agent?.unconfirmed != true) return null
        val delivery = agent.session?.delivery ?: return if (board.auto) null else LOST
        return when {
            delivery.pending -> null
            !delivery.confirms -> LOST_COMMAND
            board.auto && delivery.mayRepeat -> LOST_FOR_NOW
            else -> LOST
        }
    }

    /** Why an agent has stopped, if it did not say so itself. */
    private fun whyStopped(agent: Agent?): String {
        val session = agent?.session
        return when {
            agent == null -> "No agent on this computer is working on it."
            session == null -> "Its session was closed before it was done."
            session.status == SessionStatus.ERROR -> "An error stopped it: ${session.statusDetail}."
            session.status == SessionStatus.EXITED -> "Claude was ended in its pane before it was done."
            session.status == SessionStatus.DORMANT -> "The IDE was closed before it was done."
            else -> "It stopped without a report."
        }
    }

    /** Notes in the list what the agents have come to. On the thread of the board. */
    private fun follow() {
        class News(val key: String, val state: TaskState, val notes: List<String>, val reported: Long, val arrived: Boolean = false)

        /** What the user has accepted, once its agent is through with the rest. */
        val finished = mutableListOf<ListedTask>()

        val list = known?.takeIf { it.problem == null }?.list ?: return
        val news = onEdt {
            // An agent that ends together with the IDE has not come to anything.
            if (!manager.isRestored || manager.projectClosing) return@onEdt emptyList()
            list.tasks.mapNotNull { task ->
                val remembered = remembered(task)?.takeIf { it.session != null || it.message != null } ?: return@mapNotNull null
                if (task.state == TaskState.DONE) return@mapNotNull null
                if (task.state !in begun) {
                    // Somebody has decided it in the file. The session stays, but it is no longer about this task.
                    if (remembered.started == task.fingerprint) remember(task) {
                        session = null
                        accepted = null
                    }
                    // Whoever goes on with it reads there what was to be sent.
                    return@mapNotNull remembered.message?.let { message ->
                        News(task.key, task.state, listOfNotNull("sent back: ${BoardPrompts.line(message)}".takeIf { remembered.accepted == null }), remembered.noted)
                    }
                }
                val agent = agentOf(task) ?: return@mapNotNull null
                agent.session?.let(::settlesAt)?.let(::lookAgain)
                // The list says nothing of a message before Claude has it.
                if (agent.session?.delivery?.pending == true) return@mapNotNull null
                val arrived = remembered.message?.takeIf { remembered.sending && agent.exists && !agent.unconfirmed }
                val state = verdict(agent) ?: TaskState.WORKING.takeIf { arrived != null } ?: return@mapNotNull null
                val report = agent.report?.takeIf { state != TaskState.WORKING && it.at > remembered.noted }
                val stopped = state == TaskState.STUCK && (task.state == TaskState.WORKING || arrived != null) && agent.report == null
                // Usually a limit or the connection, so the next one would not get any further.
                if (stopped && agent.session?.status == SessionStatus.ERROR) {
                    stopAuto("an error stopped the agent of task ${task.number} (${agent.session.statusDetail}).")
                }
                val note = when {
                    report != null -> "${report.outcome.name.lowercase()}: ${BoardPrompts.short(report.summary)}"
                    stopped -> "stopped: ${whyStopped(agent)}"
                    else -> null
                }
                val pullRequest = report?.pullRequest?.takeIf { it != PullRequests.of(task.notes) }?.let(PullRequests::note)
                // What was reported stays the last: without a session it is all that the page can say.
                val notes = listOfNotNull(arrived?.let { noteFor(it, remembered.accepted) }, pullRequest, note)
                if (remembered.accepted != null && (remembered.message == null || arrived != null) && state == TaskState.CHECK && agent.report != null) {
                    finished += task
                    return@mapNotNull News(task.key, TaskState.DONE, notes, 0)
                }
                if (state == task.state && notes.isEmpty()) null else News(task.key, state, notes, report?.at ?: remembered.noted, arrived != null)
            }
        }
        if (news.isEmpty()) return
        change { now ->
            news.fold(now) { changed, new ->
                val task = changed.tasks.find { it.key == new.key && (it.state in begun) == (new.state in begun || new.state == TaskState.DONE) } ?: return@fold changed
                changed.replace(task, task.copy(state = new.state, notes = task.notes + new.notes.map { "${today()}, $it" }))
            }
        }
        onEdt {
            for (new in news) known?.list?.tasks?.find { it.key == new.key }?.let { task ->
                remember(task) {
                    noted = new.reported
                    if (new.arrived || new.state !in begun) {
                        message = null
                        sending = false
                    }
                    if (new.state !in begun) accepted = null
                }
            }
            for (task in finished) if (known?.list?.tasks?.none { it.key == task.key } == true) {
                // The user may have gone on in its pane by hand.
                fileAway(task, close = sessionOf(task)?.let(manager.userIsIn) != true)
            }
            publish()
        }
    }

    private val nextLook = AtomicLong(Long.MAX_VALUE)

    /** Reads again [at] that time, or before. That look asks for the next one, if there is still something to wait for. */
    private fun lookAgain(at: Long) {
        if (nextLook.getAndUpdate { min(it, at) } <= at) return
        AppExecutorUtil.getAppScheduledExecutorService().schedule({
            nextLook.set(Long.MAX_VALUE)
            if (!project.isDisposed) refresh()
        }, at - System.currentTimeMillis() + 50, TimeUnit.MILLISECONDS)
    }

    // --- Auto mode ---

    /** Why auto mode was switched off without the user, until they switch it again. On the EDT. */
    private var whyAutoOff: String? = null

    /** How many agents could begin now. Somebody who has interrupted one is about to say something, and it goes on. On the EDT. */
    private fun free(): Int = manager.freeWorkers - manager.sessions.count { it.owner == BOARD_OWNER && it.status == SessionStatus.IDLE && settlesAt(it) != null }

    /** Whether agents may begin with something by themselves. On the EDT. */
    private fun mayBegin(): Boolean =
        // Without the panes nobody knows yet which agents are at work.
        board.enabled && board.auto && manager.isRestored && !manager.projectClosing && free() > 0

    /** The task whose message auto mode sends next, or null if there is none or no agent is free. On the EDT. */
    private fun nextToSend(list: TaskList): ListedTask? {
        if (!mayBegin()) return null
        return toSend(list).filterValues { it <= System.currentTimeMillis() }.keys.minByOrNull { remembered(it)?.messageAt ?: 0 }
    }

    /** The tasks whose messages auto mode sends, and when. On the EDT. */
    private fun toSend(list: TaskList): Map<ListedTask, Long> = list.tasks.mapNotNull { task ->
        // One that is just coming back to its conversation cannot take a message yet.
        if (shown(task) != Shown.SENT || sessionOf(task)?.status?.active == true) null else sendsAt(sessionOf(task))?.let { task to it }
    }.toMap()

    /** Goes on with the tasks that were sent back while auto mode is on and an agent is free. On the thread of the board. */
    private fun sendWaiting() {
        while (true) {
            val list = known?.takeIf { it.problem == null }?.list ?: return
            var wanted = onEdt { nextToSend(list) } ?: return
            try {
                var taken: ListedTask? = null
                // The file may have changed since it was read.
                change { now -> now.also { taken = onEdt { nextToSend(now) } } }
                wanted = taken ?: return
                deliver(wanted)
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: Exception) {
                if (worker.isShutdown) return
                if (e !is BoardProblem) LOG.warn("The board could not send a message", e)
                onEdt { stopAuto("task ${wanted.number} could not go on. ${e.message ?: e.javaClass.simpleName}") }
            }
            onEdt { publish() }
        }
    }

    private fun sentBack(message: String) = "${today()}, sent back: ${BoardPrompts.line(message)}"

    /** Whether [message] is what the agent of an [accepted] task gets, and nothing the user has written about it. */
    private fun isLastStep(message: String, accepted: OnAccept?) = accepted != null && message == BoardPrompts.accepted(accepted, board.onAcceptPrompt)

    /** What the list says about a [message]. */
    private fun noteFor(message: String, accepted: OnAccept?): String =
        if (accepted != null && isLastStep(message, accepted)) BoardPrompts.finishing(accepted, board.onAcceptPrompt) else "sent back: ${BoardPrompts.short(message)}"

    /** The task auto mode starts next, or null if there is none or no agent is free. On the EDT. */
    private fun next(list: TaskList): ListedTask? {
        // What was sent back comes before anything new, and what was approved just now may have to come before the others.
        if (!mayBegin() || toSend(list).isNotEmpty() || comparing != null || uncompared(list).isNotEmpty()) return null
        val order = queue.of(list)
        return order.find { task -> startsByItself(task) && queue.ties(task, list, order).none { it.holds } }
    }

    private fun startsByItself(task: ListedTask) = approvedHere(task) && whyHeld(task) == null

    /** Whether auto mode has something to go on with after a restart of the IDE, once the panes are back. On the EDT. */
    fun hasWork(): Boolean = board.enabled && board.auto && !manager.projectClosing &&
        (manager.hasInterrupted || known?.list?.tasks.orEmpty().any { startsByItself(it) || shown(it) == Shown.SENT })

    /**
     * Why auto mode leaves an approved [task] to the user. Each approval starts one agent: a task that was stopped or put
     * back would begin again at once, and a changed marker in the file could start it over and over.
     */
    private fun whyHeld(task: ListedTask): String? = when {
        remembered(task)?.started == task.fingerprint ->
            "${if (remembered(task)?.stopped == true) "You stopped its agent" else "An agent has begun with it before"}, so it waits until you start it."
        board.isEditing(task.key) -> "You have changed its text but not saved it, so it waits for you."
        else -> null
    }

    /** Starts approved tasks while auto mode is on and an agent is free. On the thread of the board. */
    private fun startByItself() {
        while (true) {
            val list = known?.takeIf { it.problem == null }?.list ?: return
            val wanted = onEdt { next(list) } ?: return
            try {
                var taken: ListedTask? = null
                // The file may have changed since it was read.
                change { now ->
                    val task = onEdt { next(now) } ?: return@change now
                    taken = task
                    now.replace(task, task.copy(state = TaskState.WORKING))
                }
                val task = taken ?: return
                startAgent(task, task)
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: Exception) {
                if (worker.isShutdown) return
                if (e !is BoardProblem) LOG.warn("The board could not start a task by itself", e)
                onEdt { stopAuto("task ${wanted.number} could not be started. ${e.message ?: e.javaClass.simpleName}") }
            }
            onEdt { publish() }
        }
    }

    /** Whatever went wrong would go wrong with every other approved task as well. On the EDT. */
    private fun stopAuto(why: String) {
        if (!board.auto) return
        board.auto = false
        whyAutoOff = "Auto mode is off: $why"
    }

    // --- Which tasks depend on each other. On the EDT. ---

    /** Asks Claude, not on the EDT. Replaced in tests. */
    internal var askClaude: (LinkFinder.Question, ProgressIndicator) -> JsonObject = LinkFinder::ask

    /** Whoever approves one task often approves the next one right after it. */
    internal val compareTimer = Timer(COMPARE_DELAY) { compare() }.apply { isRepeats = false }

    /** Stops Claude; null while it is not asked anything. */
    private var comparing: ProgressIndicator? = null

    /** What the timer runs for, by key and text. */
    private var toCompare = emptyMap<String, String>()

    /** What could not be compared, by key and text, and why. Without an answer the order of the user counts. */
    private var notCompared = emptyMap<String, String>()
    private var whyNotCompared: String? = null

    /** The approved tasks that were not compared with the others yet, as long as that can be done. */
    private fun uncompared(list: TaskList): List<ListedTask> {
        if (!board.enabled || !board.linking || !manager.isRestored || manager.projectClosing) return emptyList()
        val open = open(list)
        return if (open.size < 2) emptyList() else open.filter {
            approvedHere(it) && remembered(it)?.compared != it.fingerprint && notCompared[it.key] != it.fingerprint
        }
    }

    /** What a task can depend on. What is reported is there already, unless it waits in a pull request. */
    private fun open(list: TaskList) = list.tasks.filter { task ->
        task.number != null && shown(task).let { it != null && it != Shown.IDEA && (it != Shown.CHECK || board.onAccept == OnAccept.MERGE) }
    }

    private fun compareSoon() {
        // Once there is an answer, it is looked again.
        if (comparing != null) return
        val now = known?.takeIf { it.problem == null }?.list?.let(::uncompared).orEmpty().associate { it.key to it.fingerprint }
        if (now == toCompare) return
        toCompare = now
        if (now.isEmpty()) compareTimer.stop() else compareTimer.restart()
        publish()
    }

    private fun compare() {
        if (comparing != null || project.isDisposed) return
        toCompare = emptyMap()
        val list = known?.takeIf { it.problem == null }?.list ?: return
        val new = uncompared(list).ifEmpty { return }
        val open = open(list)
        val folder = root ?: return
        val command = memory.claudeCommand.orEmpty()
        val question = LinkFinder.question(folder, command, new, (open - new.toSet()).map { it to shown(it)!! }, list.places.associate { it.name to it.note })
        val texts = open.associate { it.key to it.fingerprint }
        val keys = new.mapTo(mutableSetOf()) { it.key }
        val waiting = open.filter(::approvedHere).mapTo(mutableSetOf()) { it.key }
        val indicator = EmptyProgressIndicator().also { comparing = it }
        publish()
        AppExecutorUtil.getAppExecutorService().execute {
            val found = runCatching { LinkFinder.read(askClaude(question, indicator), keys, waiting, texts.keys) }
            try {
                onEdt { learn(keys, texts, found) }
            } catch (_: ProcessCanceledException) {
                return@execute
            }
            refresh()
        }
    }

    private fun learn(keys: Set<String>, texts: Map<String, String>, found: Result<List<TaskLink>>) {
        comparing = null
        val list = checkNotNull(known).list
        found.onSuccess { links ->
            queue.learn(list, keys, texts, links)
            for (task in list.tasks) if (task.key in keys && remembered(task) != null) remember(task) { compared = texts[task.key] }
            whyNotCompared = null
        }.onFailure { e ->
            if (e is ProcessCanceledException) return@onFailure
            if (e !is BoardProblem) LOG.warn("Claude could not compare the tasks", e)
            notCompared = notCompared + texts.filterKeys { it in keys }
            whyNotCompared = e.message ?: e.javaClass.simpleName
        }
        publish()
    }

    /** What went wrong before may work now. */
    private fun compareAgain() {
        notCompared = emptyMap()
        whyNotCompared = null
    }

    /** Whether Claude looks for tasks that depend on each other. Without that, only the order of the user counts. */
    fun setLinking(on: Boolean) {
        board.linking = on
        compareAgain()
        if (!on) comparing?.cancel()
        publish()
        refresh()
    }

    // --- Changing the list. On the thread of the board. ---

    private fun change(how: (TaskList) -> TaskList) {
        val settings = BoardSettings.read(root ?: throw ProcessCanceledException())
        settings.problem?.let { throw BoardProblem(it) }
        val files = TaskFiles(settings.tasks)
        // Somebody may be writing in it in the editor. The IDE would ask which of the two texts to keep.
        onEdt {
            val documents = FileDocumentManager.getInstance()
            for (path in listOf(files.list, files.archive)) {
                val file = LocalFileSystem.getInstance().findFileByNioFile(path) ?: continue
                documents.getCachedDocument(file)?.takeIf(documents::isDocumentUnsaved)?.let(documents::saveDocument)
            }
        }
        awaitSaved(files)
        val before = files.read()
        val after = how(before)
        if (after.toString() == before.toString() && after.tasks.none { it.state == TaskState.DONE }) return
        files.writeAndArchive(after, today())
        LocalFileSystem.getInstance().refreshNioFiles(listOf(files.list, files.archive), true, false, null)
        val now = files.read()
        val old = before.tasks.map { it.key }
        val new = now.tasks.map { it.key }
        // The page goes on calling a task by the same name when its number or its text changes.
        (old - new.toSet()).singleOrNull()?.let { gone -> (new - old.toSet()).singleOrNull()?.let { names.rename(gone, it) } }
        names.keep(new)
        known = Known(settings, now, files.countArchived(), null)
        drop(Pictures.named(before.toString()) - Pictures.named(now.toString()), files)
    }

    // --- Pictures the user has pasted. On the thread of the board. ---

    /** The address of the pictures. A picture cannot send a token, so whoever knows this may see them. */
    private val pictureKey = UUID.randomUUID().toString()

    /** The file at [place], as in the address of a picture, or null if it is none. */
    fun pictureAt(place: String): Path? =
        if (place.substringBefore('/') == pictureKey) known?.let { Pictures(it.settings.tasks).find(place.substringAfter('/')) } else null

    /** Keeps a picture, given as Base64, and tells [done] its name, or why that did not work. */
    fun addPicture(data: String, done: (name: String?, refusal: String?) -> Unit) = inTurn {
        var name: String? = null
        val refusal = whyNot("keep a picture") {
            val settings = BoardSettings.read(root ?: throw ProcessCanceledException())
            settings.problem?.let { throw BoardProblem(it) }
            name = Pictures(settings.tasks).add(Base64.getDecoder().decode(data))
        }
        onEdt { done(name, refusal) }
    }

    /** The user has thrown [text] away. */
    fun dropPictures(text: String) = inTurn {
        val files = TaskFiles((known ?: return@inTurn).settings.tasks)
        drop(Pictures.named(text) - Pictures.named(files.read().toString()), files)
    }

    /** Deletes the pictures with these [names], unless a text that is kept elsewhere has them as well. */
    private fun drop(names: Set<String>, files: TaskFiles) {
        if (names.isEmpty()) return
        val texts = onEdt { board.drafts.values + memory.boardTasks.mapNotNull { it.message } } + files.readArchive().toString()
        for (name in names - texts.flatMap(Pictures::named).toSet()) Pictures(files.list).delete(name)
    }

    private fun forAgent(text: String) = Pictures(checkNotNull(known).settings.tasks).forAgent(text)

    private fun find(list: TaskList, key: String, seen: String): ListedTask {
        val task = list.tasks.find { it.key == key } ?: throw BoardProblem("This task is no longer in the list.")
        if (task.fingerprint != seen) throw BoardProblem("This task was changed in the list in the meantime. Look at it again.")
        return task
    }

    /** Changes the one task [ask] is about, if it is still shown as one of [expected]. Returns it as it was. */
    private fun changeTask(ask: JsonObject, expected: Set<Shown>, refusal: String, how: (TaskList, ListedTask) -> TaskList): ListedTask {
        val key = names.key(ask.string("key").orEmpty())
        val seen = ask.string("seen").orEmpty()
        lateinit var was: ListedTask
        change { list ->
            was = find(list, key, seen)
            if (onEdt { shown(was) } !in expected) throw BoardProblem(refusal)
            how(list, was)
        }
        return was
    }

    private fun placeIn(list: TaskList, name: String): Place = list.place(name) ?: throw BoardProblem("There is no category called $name any more.")

    /** Does what the page asks for, and tells [done] why not, if it was refused. That comes after the change was published. */
    fun ask(ask: JsonObject, done: (String?) -> Unit) = inTurn {
        val refusal = whyNot(ask.string("do")) { act(ask) }
        onEdt {
            compareSoon()
            publish()
            done(refusal)
            if (board.auto) refresh()
        }
    }

    /** Does something the user has asked for, and returns why that did not work; null if it did. */
    private fun whyNot(what: String?, action: () -> Unit): String? = try {
        action()
        null
    } catch (e: BoardProblem) {
        e.message
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (e: Exception) {
        LOG.warn("The board could not $what", e)
        "That did not work: ${e.message ?: e.javaClass.simpleName}"
    }

    private fun act(ask: JsonObject) {
        fun word(name: String) = ask.string(name).orEmpty()
        when (word("do")) {
            "add" -> add(word("text"), word("place"), ask["approve"]?.asBoolean == true)
            "edit" -> edit(ask, word("text"), word("place"))
            "approve" -> approve(ask)
            "unapprove" -> {
                val task = changeTask(ask, setOf(Shown.READY), "This task is not approved.") { list, task ->
                    list.replace(task, task.copy(state = TaskState.IDEA, approved = null))
                }
                onEdt { remember(task) { approved = null } }
            }
            "remove" -> {
                val task = changeTask(ask, setOf(Shown.IDEA, Shown.READY), "An agent has worked on this task. Put it back first.") { list, task -> list.remove(task) }
                onEdt { forget(task) }
            }
            "start" -> start(ask)
            "accept" -> accept(ask)
            "bringBack" -> bringBack(word("key"), word("seen"))
            "back" -> putBack(ask)
            "move" -> onEdt {
                val list = checkNotNull(known).list
                queue.move(list, find(list, names.key(word("key")), word("seen")), ask.string("before")?.let(names::key))
                ClaudeGridState.saveSoon(project)
            }
            "unlink" -> onEdt {
                queue.unlink(checkNotNull(known).list, names.key(word("key")), names.key(word("other")))
                ClaudeGridState.saveSoon(project)
            }
            "compare" -> onEdt { compareAgain() }
            "reply" -> reply(ask, word("message"))
            "unsend" -> onEdt {
                val key = names.key(word("key"))
                val task = known?.list?.tasks?.find { it.key == key && remembered(it)?.message != null && sessionOf(it)?.delivery?.pending != true }
                    ?: throw BoardProblem("It was sent in the meantime.")
                remember(task) {
                    message = null
                    sending = false
                    accepted = null
                }
            }
            "answer" -> answer(ask)
            "onAccept" -> onEdt {
                val how = OnAccept.entries.find { it.name.equals(word("how"), ignoreCase = true) } ?: throw BoardProblem("The board cannot do that yet.")
                val prompt = ask.string("prompt")?.let { limited(it).trim() } ?: board.onAcceptPrompt
                if (how == OnAccept.OWN && prompt.isEmpty()) throw BoardProblem("Write down first what its agent should do.")
                board.onAcceptPrompt = prompt
                board.onAccept = how
                ClaudeGridState.saveSoon(project)
            }
            "auto" -> onEdt {
                board.auto = ask["on"]?.asBoolean == true
                whyAutoOff = null
                compareAgain()
            }
            "limit" -> onEdt {
                manager.maxParallel = checkNotNull(ask["to"]).asInt
                ClaudeGridState.saveSoon(project)
            }
            "addPlace" -> change { it.addPlace(word("name")) }
            "removePlace" -> change { list ->
                val place = placeIn(list, word("name"))
                if (place.seen != word("seen")) throw BoardProblem("${place.name} was changed in the meantime. Look at it again.")
                list.removePlace(place)
            }
            "notePlace" -> change { list -> list.note(placeIn(list, word("name")), limited(word("note"))) }
            else -> throw BoardProblem("The board cannot do that yet.")
        }
    }

    private fun limited(text: String) = text.also { if (it.length > MAX_TEXT) throw BoardProblem("That is too long. Put the details into a file and name it here.") }

    /** A text of the user as a task holds it. Its first line is the title, so what only stands for a picture is no line of its own there. */
    private fun taskText(text: String): String {
        val lines = TaskList.clean(limited(text)).split('\n')
        val first = lines.indexOfFirst { Pictures.without(it).isNotBlank() }
        if (first < 0 || lines.take(first).any { Pictures.named(it).isNotEmpty() }) throw BoardProblem("Say in a few words what is to be done. They are the title of the task.")
        return (listOf(lines.take(first + 1).filter { it.isNotBlank() }.joinToString(" ") { it.trim() }) + lines.drop(first + 1)).joinToString("\n")
    }

    private fun nextNumber(list: TaskList) = TaskFiles(checkNotNull(known).settings.tasks).nextNumber(list)

    private fun add(text: String, place: String, approve: Boolean) {
        val idea = taskText(text)
        lateinit var added: ListedTask
        change { list ->
            added = ListedTask(placeIn(list, place).name, TaskState.IDEA, idea).let { if (approve) it.approve(nextNumber(list)) else it }
            list.add(added)
        }
        if (approve) onEdt { enqueue(added) }
    }

    private fun edit(ask: JsonObject, text: String, place: String) {
        val wanted = taskText(text)
        lateinit var edited: ListedTask
        var approve = false
        changeTask(ask, setOf(Shown.IDEA, Shown.READY), "An agent has begun with this task, so its text cannot be changed any more.") { list, task ->
            approve = onEdt { approvedHere(task) }
            edited = task.copy(place = placeIn(list, place).name, text = wanted, state = TaskState.IDEA, approved = null)
                .let { if (approve) it.approve(checkNotNull(it.number)) else it }
            list.replace(task, edited)
        }
        if (approve) onEdt { remember(edited) { approved = edited.fingerprint } }
    }

    private fun approve(ask: JsonObject) {
        lateinit var approved: ListedTask
        changeTask(ask, setOf(Shown.IDEA), "This task is approved already.") { list, task ->
            approved = task.approve(task.number ?: nextNumber(list))
            list.replace(task, approved)
        }
        onEdt { enqueue(approved) }
    }

    /** From now on [task] waits for an agent, behind the others, and is compared with them. */
    private fun enqueue(task: ListedTask) {
        remember(task) {
            approved = task.fingerprint
            started = null
            compared = null
        }
        queue.append(checkNotNull(known).list, task.number.toString())
        compareAgain()
    }

    /**
     * Gives an approved task to a new agent, or one that was sent back to the agent that knows it. The limit is there for what
     * starts by itself: the user can go beyond it with `anyway`, which the page sends once it has warned them.
     */
    private fun start(ask: JsonObject) {
        if (ask["anyway"]?.asBoolean != true) onEdt {
            val limit = manager.maxParallel
            if (manager.freeWorkers == 0) {
                throw BoardProblem("${if (limit == 1) "The agent is" else "All $limit agents are"} busy by now. Start it again if you want it anyway.")
            }
        }
        var sentBack = false
        val task = changeTask(ask, setOf(Shown.READY, Shown.SENT), "Only an approved task can be started.") { list, task ->
            sentBack = onEdt { shown(task) == Shown.SENT }
            if (sentBack) list else list.replace(task, task.copy(state = TaskState.WORKING))
        }
        if (sentBack) deliver(task) else startAgent(task, task)
    }

    /** Lets a new agent work on [task], which is noted as such already. If that fails, the list says again what it said [before]. */
    private fun startAgent(task: ListedTask, before: ListedTask, said: String? = null) = orBack(before, task) {
        val now = checkNotNull(known)
        val list = now.list
        val instructions = textFor(now.settings.instructions)
        val report = textFor(now.settings.report)
        val meanwhile = onEdt { list.tasks.filter { it.key != task.key && it.number != null && shown(it) in setOf(Shown.WORKING, Shown.ASK) } }
        val basis = onEdt { queue.links(list).filter { !it.apart && it.task == task.number.toString() }.mapNotNull { link -> list.tasks.find { it.key == link.other && shown(it) == Shown.CHECK } } }
        val open = onEdt {
            list.tasks.filter { it.key != task.key && it.number != null && reached(it) == Shown.STUCK }.map { it to said(it, Shown.STUCK, agentOf(it)).orEmpty() }
        }
        val onAccept = onEdt { board.onAccept }
        val prompt = BoardPrompts.start(task, BoardPrompts.Around(list.place(task.place)?.note.orEmpty(), instructions, report, meanwhile, basis, open, onAccept), said).let(::forAgent)
        onEdt { link(task, manager.createWorker(WorkerSpec(BOARD_OWNER, BoardPrompts.title(task), prompt))) }
    }

    /** What the project has written in [file] for every prompt; empty if there is no such file. */
    private fun textFor(file: Path): String {
        val text = try { Files.readString(file) } catch (_: NoSuchFileException) { "" }
        if (text.length > MAX_TEXT) throw BoardProblem("${file.fileName} is too long to go into every prompt.")
        return text
    }

    private fun link(task: ListedTask, session: ClaudeSession) = remember(task) {
        this.session = session.id
        started = task.fingerprint
        since = System.currentTimeMillis()
        stopped = false
        noted = 0
        message = null
        sending = false
    }

    /** Its session was given the message. That is kept until Claude has confirmed it, and what was reported before is noted already. */
    private fun handOver(task: ListedTask) = remember(task) {
        started = task.fingerprint
        since = System.currentTimeMillis()
        sending = true
    }

    /** If [action] fails, the list says again what it said [before] it was changed to [now]. */
    private fun <T> orBack(before: ListedTask, now: ListedTask, action: () -> T): T = try {
        action()
    } catch (e: Exception) {
        change { list -> list.tasks.find { it.number == now.number }?.let { list.replace(it, before) } ?: list }
        throw e
    }

    private fun putBack(ask: JsonObject) {
        var working = false
        val task = changeTask(ask, setOf(Shown.WORKING, Shown.ASK, Shown.CHECK, Shown.STUCK), "Nobody has begun with this task.") { list, task ->
            working = onEdt { sessionOf(task)?.status?.active == true }
            // Whoever goes on with it has to know that there may be something half done.
            val note = "${today()}, stopped: the user has stopped it before it was done".takeIf { working }
            val message = onEdt { remembered(task)?.takeIf { it.accepted == null }?.message }?.let(::sentBack)
            list.replace(task, task.copy(state = TaskState.READY, notes = task.notes + listOfNotNull(note, message)))
        }
        onEdt {
            letGo(task, evenIfBusy = true)
            remember(task) {
                stopped = working
                session = null
                message = null
                sending = false
                accepted = null
            }
            queue.prepend(checkNotNull(known).list, task.number.toString())
        }
    }

    /**
     * Ends the session of a task that needs it no longer: each open one holds a lot of memory, and it can be opened again.
     * Unless [evenIfBusy], one that is at work stays, because then the user goes on in it by hand.
     */
    private fun letGo(task: ListedTask, evenIfBusy: Boolean) {
        val session = sessionOf(task) ?: return
        if (evenIfBusy || !session.status.active) manager.close(session, focusNext = false, notify = false)
    }

    /**
     * Takes a task to the archive, or first lets its agent do what is left ([BoardManager.onAccept]): then it goes there once that
     * is reported as done ([follow]). With `only` the user wants no more of that.
     */
    private fun accept(ask: JsonObject) {
        val (next, prompt) = onEdt { board.onAccept to board.onAcceptPrompt }
        val message = if (ask["only"]?.asBoolean == true) null else BoardPrompts.accepted(next, prompt)
        var goesOn = false
        val task = changeTask(ask, setOf(Shown.CHECK, Shown.STUCK), "There is nothing to accept yet.") { list, task ->
            // One that is only finished in the file, which may come from a repository, must not start an agent.
            goesOn = message != null && onEdt { begunHere(task) }
            if (goesOn) list else list.replace(task, task.copy(state = TaskState.DONE))
        }
        if (message == null || !goesOn) return onEdt { fileAway(task) }
        onEdt { keep(task, message, next) }
        // Otherwise it waits like one that was sent back.
        if (onEdt { manager.freeWorkers > 0 && (!board.auto || nextToSend(checkNotNull(known).list)?.key == task.key) }) deliver(task) else onEdt { putAway(task) }
    }

    /** Lets go of a [task] that is in the archive by now. Who has worked on it stays known, in case the user brings it back. */
    private fun fileAway(task: ListedTask, close: Boolean = true) {
        if (close) letGo(task, evenIfBusy = false)
        leaveBoard(task)
        if (task.number == null) return
        val report = agentOf(task)?.report
        val last = memory.boardTasks.maxOfOrNull { it.archivedAt } ?: 0
        remember(task) {
            // An approval nobody has begun with is used up as well.
            if (session == null) approved = null
            message = null
            sending = false
            accepted = null
            // The list has it already.
            report?.let { noted = maxOf(noted, it.at) }
            archivedAt = maxOf(System.currentTimeMillis(), last + 1)
        }
        val archived = memory.boardTasks.filter { it.archivedAt > 0 }.sortedByDescending { it.archivedAt }
        // Slides can be large, so only those the user may still miss are kept.
        archived.getOrNull(KEPT_SLIDES)?.session?.let(manager::dropSlides)
        archived.getOrNull(SHOWN_ARCHIVED)?.let { oldest -> memory.boardTasks = memory.boardTasks.filterTo(mutableListOf()) { it !== oldest } }
    }

    // --- The archive. On the thread of the board. ---

    /** Tells [done] what is in the archive (`Archived` in bridge.ts), what was accepted last first, or why it cannot be read. */
    fun archive(done: (tasks: JsonArray?, refusal: String?) -> Unit) = inTurn {
        var tasks: JsonArray? = null
        val refusal = whyNot("read the archive") {
            val files = TaskFiles((known ?: read()).settings.tasks)
            awaitSaved(files)
            val all = files.readArchive().tasks
            tasks = onEdt {
                // The file knows the day and the order within a category, and what was accepted on this computer has a time as well.
                // Tasks without one need a Long, too: a plain 0 would be an Int here, which cannot be compared with the others.
                val newest = all.withIndex().sortedWith(
                    compareByDescending<IndexedValue<ListedTask>> { it.value.acceptedOn.orEmpty() }
                        .thenByDescending { remembered(it.value)?.archivedAt ?: 0L }.thenByDescending { it.index },
                )
                JsonArray().apply { newest.take(SHOWN_ARCHIVED).forEach { add(archived(it.value)) } }
            }
        }
        onEdt { done(tasks, refusal) }
    }

    private fun archived(task: ListedTask) = JsonObject().apply {
        addProperty("key", task.key)
        addProperty("seen", task.fingerprint)
        addProperty("number", task.number)
        addProperty("place", task.place)
        addProperty("text", task.text)
        task.acceptedOn?.let { addProperty("day", it) }
        said(task.notAccepted(), Shown.CHECK, agentOf(task))?.let { addProperty("said", it) }
        addPullRequest(task)
    }

    /**
     * Undoes that a task was accepted: it waits for the user again, with its report and with the agent that knows it, if that was
     * on this computer. What was done after accepting it, such as a merge, stays.
     */
    private fun bringBack(key: String, seen: String) {
        val files = TaskFiles(checkNotNull(known).settings.tasks)
        lateinit var task: ListedTask
        change { list ->
            task = files.readArchive().tasks.find { it.key == key && it.fingerprint == seen } ?: throw BoardProblem("This task is no longer in the archive.")
            if (task.number != null && list.tasks.any { it.number == task.number }) throw BoardProblem("Task ${task.number} is on the board already.")
            list.bringBack(task)
        }
        files.removeArchived(task)
        LocalFileSystem.getInstance().refreshNioFiles(listOf(files.archive), true, false, null)
        if (task.number != null) onEdt { if (remembered(task) != null) remember(task) {} }
        read()
    }

    // --- Going on with a task. On the thread of the board. ---

    /** Keeps a [message] until the agent of [task] has it. With [accepted] the task goes to the archive once that is done. */
    private fun keep(task: ListedTask, message: String, accepted: OnAccept?) {
        val last = memory.boardTasks.maxOfOrNull { it.messageAt } ?: 0
        remember(task) {
            this.message = message
            this.accepted = accepted
            sending = false
            messageAt = maxOf(System.currentTimeMillis(), last + 1)
            pictures = maxOf(pictures, Pictures.last(message))
        }
    }

    /**
     * Sends a task back to the approved ones. No agent hears of it before the user starts it, or auto mode does. One that was
     * accepted no longer is, because it may change once more, unless this only [answers] what its agent has asked about the rest.
     */
    private fun reply(ask: JsonObject, wanted: String, expected: Set<Shown> = setOf(Shown.CHECK, Shown.STUCK), answers: Boolean = false) {
        val message = limited(wanted).trim()
        if (message.isEmpty()) throw BoardProblem("Write what is missing first.")
        lateinit var sent: ListedTask
        changeTask(ask, expected, "Its agent is busy at the moment. Send it back when that is done.") { list, task ->
            // Only what is in the list has a number, and only with that it can be followed.
            sent = task.copy(number = task.number ?: nextNumber(list))
            list.replace(task, sent)
        }
        onEdt {
            keep(sent, message, remembered(sent)?.accepted?.takeIf { answers })
            putAway(sent)
        }
    }

    /**
     * The pane of a [task] whose message has to wait makes room in the grid until its agent goes on ([send]). It stays where auto
     * mode sends the message at once, or it would only flicker.
     */
    private fun putAway(task: ListedTask) {
        if (shown(task) != Shown.SENT || nextToSend(checkNotNull(known).list)?.key == task.key) return
        sessionOf(task)?.let(manager::putAway)
    }

    /** Gives an agent what the user has sent back. The list says so once Claude has confirmed that, see [follow]. */
    private fun deliver(task: ListedTask) {
        val (message, said) = onEdt { remembered(task)?.message to agentOf(task)?.report?.summary }
        if (message == null) return
        val accepted = onEdt { remembered(task)?.accepted }
        // The agent may have forgotten how the project wants its reports by now.
        val report = checkNotNull(known).settings.report.takeIf { Files.isRegularFile(it) }?.let { FileUtil.toSystemIndependentName(root?.relativize(it).toString()) }
        val confirms = confirms(message)
        val now = forAgent(if (accepted != null) BoardPrompts.lastSteps(message, reopened = false) else BoardPrompts.message(message, report))
        val reopened = forAgent(if (accepted != null) BoardPrompts.lastSteps(message, reopened = true) else BoardPrompts.reopened(message, report))
        if (onEdt { send(task, now, reopened, confirms) }) return
        // No session knows the task any more, so a new agent gets the message with it.
        val sent = task.copy(state = TaskState.WORKING, notes = task.notes + "${today()}, ${onEdt { noteFor(message, accepted) }}")
        change { list -> list.tasks.find { it.number == task.number }?.let { list.replace(it, sent) } ?: list }
        startAgent(sent.copy(notes = task.notes + "${today()}, ${if (accepted != null) "accepted" else "sent back"}: $message"), task, said)
    }

    /** Whether Claude confirms [message]. It does for skills, but not for what Claude Code carries out itself. Other commands are not known here. */
    private fun confirms(message: String): Boolean {
        if (!message.startsWith("/")) return true
        val name = message.drop(1).takeWhile { !it.isWhitespace() }
        return root?.let { folder -> Skills.of(folder, Skills.home).any { it.name == name } } == true
    }

    /** Gives [message] to the session that knows the task, or [reopened] after it was closed. False if there is none that can take it. */
    private fun send(task: ListedTask, message: String, reopened: String, confirms: Boolean): Boolean {
        val id = remembered(task)?.session ?: return false
        sessionOf(task)?.let { session ->
            if (manager.sendPrompt(session, message, reopened, confirms)) {
                // Somebody works there again, so it is seen like every other agent that begins.
                manager.bringOut(session)
                return true.also { handOver(task) }
            }
            // Its pane is there, but Claude is not: it was ended there, or the IDE was restarted.
            manager.close(session, focusNext = false, notify = false)
        }
        val closed = manager.closedSessions.find { it.id == id } ?: return false
        if (manager.whyNotReopen(closed) != null) return false
        manager.reopenAsWorker(id, BOARD_OWNER, reopened, confirms) ?: return false
        return true.also { handOver(task) }
    }

    private fun answer(ask: JsonObject) {
        val key = names.key(ask.string("key").orEmpty())
        val answers = (ask["answers"] as? JsonObject)?.entrySet()?.associate { (question, answer) -> question to answer.asString }.orEmpty()
        val list = checkNotNull(known).list
        val forNow = answers.mapValues { forAgent(it.value) }
        val answered = onEdt {
            val task = list.tasks.find { it.key == key }
            (task?.let(::sessionOf)?.let { manager.answer(it, forNow) } == true).also { arrived ->
                val last = answers.values.maxOfOrNull(Pictures::last) ?: 0
                if (arrived && task != null && last > 0) remember(task) { pictures = maxOf(pictures, last) }
            }
        }
        if (answered) return
        // It was set aside, so nobody waits for the answer. It goes out like any other message, and the agent may still be about to stop.
        val message = onEdt { list.tasks.find { it.key == key }?.let(::agentOf)?.asked?.let { BoardPrompts.answers(it, answers) } }
            ?: throw BoardProblem("Its question is back in its pane. Answer it there.")
        reply(ask, message, setOf(Shown.WORKING, Shown.CHECK, Shown.STUCK), answers = true)
    }

    // --- For the page and the panes. On the EDT. ---

    /** The open session of the task the page calls [name]. */
    fun sessionOf(name: String): ClaudeSession? = names.key(name).let { key -> known?.list?.tasks?.find { it.key == key } }?.let(::sessionOf)

    /** What the page calls the task [session] works on. */
    fun taskOf(session: ClaudeSession): String? = memory.boardTasks.filter { it.session == session.id }
        .firstNotNullOfOrNull { remembered -> known?.list?.tasks?.find { it.number?.toString() == remembered.key && it.state in begun } }?.let { names.name(it.key) }

    /** The name in the list of the task the page calls [name]. Only that one is still known after a restart. */
    fun keyOf(name: String): String = names.key(name)

    /** Whether the message of a task has not arrived, and nothing goes on with it without the user. */
    private fun isLost(task: ListedTask) = whyLost(task, agentOf(task)).let { it != null && it != LOST_FOR_NOW }

    /** A task that waits for the user. */
    internal class Waiting(val name: String, val title: String, val state: Shown, val asks: Boolean)

    internal fun waiting(): List<Waiting> = known?.list?.tasks.orEmpty().mapNotNull { task ->
        val shown = shown(task)?.takeIf { it == Shown.ASK || it == Shown.CHECK || it == Shown.STUCK || it == Shown.SENT && isLost(task) } ?: return@mapNotNull null
        Waiting(names.name(task.key), task.title, shown, shown == Shown.STUCK && agentOf(task)?.asked != null)
    }

    /** What the page shows (`BoardState` in bridge.ts), or null if nothing was read yet. */
    fun picture(): JsonObject? {
        val known = known ?: return null
        return JsonObject().apply {
            val order = queue.of(known.list)
            add("tasks", JsonArray().apply {
                known.list.tasks.forEach { task -> shown(task)?.takeIf { it != Shown.READY }?.let { add(picture(task, it)) } }
                order.forEach { task ->
                    add(picture(task, Shown.READY).apply {
                        val ties = queue.ties(task, known.list, order)
                        if (ties.isNotEmpty()) add("links", JsonArray().apply { ties.forEach { add(picture(it)) } })
                    })
                }
            })
            add("places", JsonArray().apply {
                known.list.places.forEach { place ->
                    add(JsonObject().apply {
                        addProperty("name", place.name)
                        addProperty("note", place.note)
                        addProperty("seen", place.seen)
                    })
                }
            })
            add("agents", JsonObject().apply {
                addProperty("active", manager.activeWorkers.size)
                addProperty("limit", manager.maxParallel)
                addProperty("most", ClaudeGridState.MAX_PARALLEL)
            })
            addProperty("pictures", "${GridApiAccess.baseUrl()}${GridHttpHandler.PICTURES}$pictureKey/")
            addProperty("auto", board.auto)
            add("onAccept", JsonObject().apply {
                addProperty("how", board.onAccept.name.lowercase())
                addProperty("prompt", board.onAcceptPrompt)
            })
            whyAutoOff?.let { addProperty("autoOff", it) }
            if (comparing != null || toCompare.isNotEmpty()) addProperty("comparing", true)
            else whyNotCompared?.takeIf { board.linking && order.any { notCompared[it.key] == it.fingerprint } }?.let { addProperty("notCompared", it) }
            addProperty("done", known.done)
            known.problem?.let { addProperty("problem", it) }
        }
    }

    private fun picture(task: ListedTask, shown: Shown) = JsonObject().apply {
        addProperty("key", names.name(task.key))
        addProperty("seen", task.fingerprint)
        addProperty("number", task.number)
        addProperty("place", task.place)
        addProperty("state", shown.name.lowercase())
        addProperty("text", task.text)
        maxOf(Pictures.last(task.text), remembered(task)?.pictures ?: 0).takeIf { it > 0 }?.let { addProperty("pictures", it) }
        addPullRequest(task)
        val agent = agentOf(task)
        val session = agent?.session
        if (session != null) addProperty("pane", true)
        if (task.state in begun) remembered(task)?.let { remembered ->
            remembered.accepted?.let { addProperty("accepted", it.name.lowercase()) }
            val message = remembered.message?.takeIf { session?.delivery?.pending != true } ?: return@let
            add("sent", JsonObject().apply {
                // The page has its own words for what the user has not written.
                if (!isLastStep(message, remembered.accepted)) addProperty("message", message)
                addProperty("at", remembered.messageAt)
                whyLost(task, agent)?.let { addProperty("lost", it) }
            })
        }
        when (shown) {
            Shown.IDEA -> when {
                task.changed && remembered(task)?.approved != null -> "Its text was changed in the list after you had approved it."
                task.state == TaskState.READY || task.changed -> "It is approved in the list, but not by you on this computer."
                else -> null
            }?.let { addProperty("hint", it) }
            Shown.READY -> if (board.auto) whyHeld(task)?.let { addProperty("held", it) }
            Shown.WORKING, Shown.ASK -> {
                remembered(task)?.since?.takeIf { it > 0 }?.let { addProperty("since", it) }
                val questions = session?.question?.get("questions") as? JsonArray
                if (shown == Shown.ASK) {
                    if (questions != null) add("questions", questions) else addProperty("permission", session?.permission ?: if (session?.let(::isHeldUp) == true) HELD_UP else "It waits for you in its pane.")
                    addProperty("answerable", session?.heldQuestion != null)
                    if (session?.let(manager::isSetAsideSoon) == true) addProperty("aside", true)
                }
            }
            Shown.CHECK, Shown.STUCK -> {
                addProperty("said", said(task, shown, agent))
                if (!begunHere(task)) addProperty("elsewhere", true)
                agent?.report?.slides?.let { add("slides", picture(it)) }
                if (shown == Shown.STUCK) (agent?.asked?.get("questions") as? JsonArray)?.let {
                    add("questions", it)
                    addProperty("answerable", true)
                }
            }
            Shown.SENT -> addProperty("said", said(task, reached(task), agent))
        }
    }

    private fun JsonObject.addPullRequest(task: ListedTask) {
        val address = PullRequests.of(task.notes) ?: return
        add("pullRequest", JsonObject().apply {
            addProperty("name", PullRequests.name(address))
            addProperty("url", address)
        })
    }

    private fun picture(tie: BoardQueue.Tie) = JsonObject().apply {
        addProperty("kind", if (tie.link.apart) "apart" else "after")
        addProperty("key", names.name(tie.other.key))
        addProperty("number", tie.other.number)
        addProperty("why", tie.link.why)
        addProperty("holds", tie.holds)
    }

    private fun picture(slides: Slides) = JsonArray().apply {
        fun address(file: String) = "${GridApiAccess.baseUrl()}${GridHttpHandler.SLIDES}${slides.folder}/$file"
        for (slide in slides.slides) add(JsonObject().apply {
            addProperty("title", slide.title)
            slide.text?.let { addProperty("text", it) }
            add("show", JsonArray().apply {
                for (exhibit in slide.show) add(JsonObject().apply {
                    addProperty("kind", exhibit.kind.name.lowercase())
                    addProperty("src", address(exhibit.file))
                    exhibit.before?.let { addProperty("before", address(it)) }
                    exhibit.caption?.let { addProperty("caption", it) }
                })
            })
        })
    }

    private fun said(task: ListedTask, shown: Shown?, agent: Agent?): String? {
        agent?.report?.let { return it.summary }
        if (shown == Shown.STUCK && agent != null) return listOfNotNull(whyStopped(agent), agent.session?.lastMessage).joinToString("\n\n")
        return task.notes.lastOrNull() ?: whyStopped(agent).takeIf { shown == Shown.STUCK }
    }

    override fun dispose() {
        compareTimer.stop()
        comparing?.cancel()
        worker.shutdownNow()
    }

    companion object {
        private val LOG = logger<BoardTasks>()

        /** How long an agent may be idle without a report before it counts as stuck, in milliseconds. */
        private const val NO_REPORT_TIME = 20_000L

        /** How long a shell and claude may take to start, in milliseconds. */
        private const val START_TIME = 15_000L
        private const val HELD_UP = "It has not begun yet. Claude may be asking something in its pane, for example whether this folder can be trusted."
        private const val LOST = "Your message did not reach the agent. Start it, and its conversation is opened again with your message. What stands in the way " +
            "may be in its pane."
        private const val LOST_FOR_NOW = "Your message did not reach the agent. It goes out again as soon as nobody is at work in its pane."
        private const val LOST_COMMAND = "Claude has not confirmed this command. It never does for some that it carries out itself, such as /compact, so look in its pane. " +
            "Then take it back or start it again."
        private const val MAX_REMEMBERED = 1000

        /** How many tasks the page shows of the archive. The others are in its file. */
        private const val SHOWN_ARCHIVED = 100

        /** Of how many tasks in the archive the slides are kept. */
        internal const val KEPT_SLIDES = 10

        /** In milliseconds. */
        private const val COMPARE_DELAY = 2000

        /** Of a task, a message, a note or the project's instructions. */
        private const val MAX_TEXT = 20_000

        private fun today() = LocalDate.now().toString()

        fun getInstance(project: Project): BoardTasks = project.service()
    }
}

/**
 * The page calls a task by one name as long as it is there. In the list, a new idea has a key made of its text, and gets
 * another one when it is approved or changed; on the page it would vanish and come back.
 */
internal class PageKeys {
    private val names = LinkedHashMap<String, String>()

    @Synchronized
    fun name(key: String): String = names.getOrPut(key) { generateSequence(key) { "$it'" }.first { it !in names.values } }

    /** The key in the list. A name that nobody has given is a key. */
    @Synchronized
    fun key(name: String): String = names.entries.find { it.value == name }?.key ?: name

    @Synchronized
    fun rename(from: String, to: String) {
        val name = name(from)
        names.remove(from)
        names[to] = name
    }

    @Synchronized
    fun keep(keys: Collection<String>) {
        names.keys.retainAll(keys.toSet())
    }
}
