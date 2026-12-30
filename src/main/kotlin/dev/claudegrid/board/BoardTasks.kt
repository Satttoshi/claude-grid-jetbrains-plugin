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
import com.intellij.openapi.progress.ProcessCanceledException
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
import dev.claudegrid.session.ClaudeSessionManager.Companion.toReport
import dev.claudegrid.session.Outcome
import dev.claudegrid.session.SessionReport
import dev.claudegrid.session.SessionStatus
import dev.claudegrid.session.Slides
import dev.claudegrid.session.WorkerSpec
import dev.claudegrid.state.BoardTaskState
import dev.claudegrid.state.ClaudeGridState
import java.awt.Color
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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

    private class Known(val settings: BoardSettings, val list: TaskList, val done: Int, val problem: String?)

    /** How a task is shown, by the names of the page. SENT: the user has sent it back, and that waits for a free agent. */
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

    /** Reads the list again, notes what the agents have done since, and gives free agents what was sent back or, in auto mode, what is next. */
    fun refresh() {
        // One that waits already will see everything there is.
        if (refreshing.compareAndSet(false, true)) inTurn {
            refreshing.set(false)
            read()
            follow()
            sendWaiting()
            startByItself()
        }
    }

    private fun sessionsChanged() {
        publish()
        if (memory.boardTasks.isNotEmpty()) refresh()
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

    /** [task] needs a number. */
    private fun remember(task: ListedTask, change: BoardTaskState.() -> Unit) {
        val key = checkNotNull(task.number).toString()
        val now = memory.boardTasks.find { it.key == key }?.copy() ?: BoardTaskState().also { it.key = key }
        now.change()
        memory.boardTasks = (memory.boardTasks.filter { it.key != key } + now).takeLast(MAX_REMEMBERED).toMutableList()
        ClaudeGridState.saveSoon(project)
    }

    /** Only a list that is not equal to the old one is saved, so nothing may be changed inside of it. */
    private fun BoardTaskState.copy() = BoardTaskState().also { it.copyFrom(this) }

    private fun forget(task: ListedTask) {
        memory.boardTasks = memory.boardTasks.filterTo(mutableListOf()) { it.key != task.number?.toString() }
        board.forgetDrafts(task.key)
    }

    /** An approval in the file alone does not count: a repository must not be able to start an agent. */
    private fun approvedHere(task: ListedTask) = task.state == TaskState.READY && remembered(task)?.approved == task.fingerprint

    // --- Agents ---

    /** What is known about the last session of a task, open or closed. */
    private class Agent(val session: ClaudeSession?, val report: SessionReport?, val exists: Boolean)

    private fun agentOf(task: ListedTask): Agent? {
        val id = remembered(task)?.session ?: return null
        // Another caller may have reopened it for something else.
        manager.sessions.find { it.id == id }?.let { return if (it.owner == BOARD_OWNER) Agent(it, it.report, true) else null }
        val closed = manager.closedSessions.find { it.id == id }
        return Agent(null, closed?.toReport(), closed != null)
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
        session.status == SessionStatus.IDLE && session.report == null -> session.statusSince + NO_REPORT_TIME
        session.status == SessionStatus.STARTING && session.awaitingPrompt -> session.statusSince + startTime
        else -> null
    }?.takeIf { it > System.currentTimeMillis() }

    /**
     * Claude asks something before it begins, for example whether this folder can be trusted. No hook tells about that; it
     * only takes too long.
     */
    private fun isHeldUp(session: ClaudeSession) =
        session.status == SessionStatus.STARTING && session.awaitingPrompt && settlesAt(session) == null

    private fun shown(task: ListedTask): Shown? = reached(task).let { if (isReported(it) && isWaiting(task)) Shown.SENT else it }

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
        class News(val key: String, val state: TaskState, val note: String?, val reported: Long)

        val list = known?.takeIf { it.problem == null }?.list ?: return
        val news = onEdt {
            // An agent that ends together with the IDE has not come to anything.
            if (!manager.isRestored || manager.projectClosing) return@onEdt emptyList()
            list.tasks.mapNotNull { task ->
                val remembered = remembered(task)?.takeIf { it.session != null || it.message != null } ?: return@mapNotNull null
                if (task.state == TaskState.DONE) return@mapNotNull null
                if (task.state !in begun) {
                    // Somebody has decided it in the file. The session stays, but it is no longer about this task.
                    if (remembered.started == task.fingerprint) remember(task) { session = null }
                    // Whoever goes on with it reads there what was to be sent.
                    return@mapNotNull remembered.message?.let { News(task.key, task.state, "sent back: ${BoardPrompts.line(it)}", remembered.noted) }
                }
                val agent = agentOf(task) ?: return@mapNotNull null
                agent.session?.let(::settlesAt)?.let(::lookAgain)
                val state = verdict(agent) ?: return@mapNotNull null
                val report = agent.report?.takeIf { state != TaskState.WORKING && it.at > remembered.noted }
                val stopped = state == TaskState.STUCK && task.state == TaskState.WORKING && agent.report == null
                // Usually a limit or the connection, so the next one would not get any further.
                if (stopped && agent.session?.status == SessionStatus.ERROR) {
                    val why = "an error stopped the agent of task ${task.number} (${agent.session.statusDetail})."
                    stopAuto(why)
                    hold(why)
                }
                val note = when {
                    report != null -> "${report.outcome.name.lowercase()}: ${BoardPrompts.short(report.summary)}"
                    stopped -> "stopped: ${whyStopped(agent)}"
                    else -> null
                }
                if (state == task.state && note == null) null else News(task.key, state, note, report?.at ?: remembered.noted)
            }
        }
        if (news.isEmpty()) return
        change { now ->
            news.fold(now) { changed, new ->
                val task = changed.tasks.find { it.key == new.key && (it.state in begun) == (new.state in begun) } ?: return@fold changed
                changed.replace(task, task.copy(state = new.state, notes = task.notes + listOfNotNull(new.note?.let { "${today()}, $it" })))
            }
        }
        onEdt {
            for (new in news) known?.list?.tasks?.find { it.key == new.key }?.let { task ->
                remember(task) {
                    noted = new.reported
                    if (new.state !in begun) message = null
                }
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

    // --- What was sent back while no agent was free ---

    /** Whether something the user has sent back goes out by itself, as soon as an agent is free. */
    private fun isWaiting(task: ListedTask) = remembered(task)?.let { it.message != null && it.messageHeld == null } == true

    /** How many agents could begin now. Somebody who has interrupted one is about to say something, and it goes on. On the EDT. */
    private fun free(): Int = manager.freeWorkers - manager.sessions.count { it.owner == BOARD_OWNER && it.status == SessionStatus.IDLE && settlesAt(it) != null }

    /** Whether agents may begin with something that nobody asks for right now. On the EDT. */
    private fun mayBegin(): Boolean =
        // Without the panes nobody knows yet which agents are at work.
        board.enabled && manager.isRestored && !manager.projectClosing && free() > 0

    /** The task whose message goes out next, or null if there is none or no agent is free. On the EDT. */
    private fun nextToSend(list: TaskList): ListedTask? {
        if (!mayBegin()) return null
        // One that is just coming back to its conversation cannot take a message yet.
        return list.tasks.filter { shown(it) == Shown.SENT && sessionOf(it)?.status?.active != true }.minByOrNull { remembered(it)?.messageAt ?: 0 }
    }

    /** Sends what waits for a free agent, with or without auto mode. On the thread of the board. */
    private fun sendWaiting() {
        while (true) {
            val list = known?.takeIf { it.problem == null }?.list ?: return
            var wanted = onEdt { nextToSend(list) } ?: return
            try {
                var taken: Pair<ListedTask, String>? = null
                // The file may have changed since it was read.
                change { now ->
                    val (task, message) = onEdt { nextToSend(now)?.let { it to remembered(it)?.message.orEmpty() } } ?: return@change now
                    wanted = task
                    val sent = task.copy(state = TaskState.WORKING, notes = task.notes + sentBack(BoardPrompts.short(message)))
                    taken = sent to message
                    now.replace(task, sent)
                }
                val (sent, message) = taken ?: return
                deliver(wanted, sent, message)
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: Exception) {
                if (worker.isShutdown) return
                if (e !is BoardProblem) LOG.warn("The board could not send a message", e)
                onEdt { remember(wanted) { messageHeld = e.message ?: e.javaClass.simpleName } }
            }
            onEdt { publish() }
        }
    }

    /** Lets everything that waits for a free agent wait for the user instead, or go out by itself again if there is no reason. On the EDT. */
    private fun hold(why: String?) {
        memory.boardTasks = memory.boardTasks.mapTo(mutableListOf()) { task -> if (task.message == null) task else task.copy().apply { messageHeld = why } }
        ClaudeGridState.saveSoon(project)
    }

    private fun sentBack(message: String) = "${today()}, sent back: ${BoardPrompts.line(message)}"

    // --- Auto mode ---

    /** Why auto mode was switched off without the user, until they switch it again. On the EDT. */
    private var whyAutoOff: String? = null

    /** The task auto mode starts next, or null if there is none or no agent is free. On the EDT. */
    private fun next(list: TaskList): ListedTask? {
        // What was sent back comes before anything new.
        if (!board.auto || !mayBegin() || nextToSend(list) != null) return null
        return list.tasks.find(::startsByItself)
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
        remembered(task)?.started == task.fingerprint -> "An agent has begun with it before, so it waits until you start it."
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
    }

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
        val refusal = try {
            act(ask)
            null
        } catch (e: BoardProblem) {
            e.message
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: Exception) {
            LOG.warn("The board could not ${ask.string("do")}", e)
            "That did not work: ${e.message ?: e.javaClass.simpleName}"
        }
        onEdt {
            publish()
            done(refusal)
            if (board.auto || memory.boardTasks.any { it.message != null }) refresh()
        }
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
            "accept" -> {
                val task = changeTask(ask, setOf(Shown.CHECK, Shown.STUCK), "There is nothing to accept yet.") { list, task ->
                    list.replace(task, task.copy(state = TaskState.DONE))
                }
                onEdt {
                    letGo(task, evenIfBusy = false)
                    remembered(task)?.session?.let(manager::dropSlides)
                    forget(task)
                }
            }
            "back" -> putBack(ask)
            "reply" -> reply(ask, word("message"))
            "unsend" -> onEdt {
                val key = names.key(word("key"))
                val task = known?.list?.tasks?.find { it.key == key && remembered(it)?.message != null } ?: throw BoardProblem("It was sent in the meantime.")
                remember(task) { message = null }
            }
            "answer" -> answer(ask)
            "auto" -> onEdt {
                board.auto = ask["on"]?.asBoolean == true
                whyAutoOff = null
                // Whoever switches it on wants everything to go on.
                if (board.auto) hold(null)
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

    private fun nextNumber(list: TaskList) = TaskFiles(checkNotNull(known).settings.tasks).nextNumber(list)

    private fun add(text: String, place: String, approve: Boolean) {
        val idea = TaskList.clean(limited(text))
        lateinit var added: ListedTask
        change { list ->
            added = ListedTask(placeIn(list, place).name, TaskState.IDEA, idea).let { if (approve) it.approve(nextNumber(list)) else it }
            list.add(added)
        }
        if (approve) onEdt { remember(added) { approved = added.fingerprint } }
    }

    private fun edit(ask: JsonObject, text: String, place: String) {
        val wanted = TaskList.clean(limited(text))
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
        onEdt {
            remember(approved) {
                this.approved = approved.fingerprint
                started = null
            }
        }
    }

    private fun start(ask: JsonObject) {
        onEdt {
            val limit = manager.maxParallel
            if (manager.freeWorkers == 0) {
                throw BoardProblem(if (limit == 1) "The agent is busy. Start it when it is done." else "All $limit agents are busy. Start it when one of them is done.")
            }
        }
        val task = changeTask(ask, setOf(Shown.READY), "Only an approved task can be started.") { list, task ->
            list.replace(task, task.copy(state = TaskState.WORKING))
        }
        startAgent(task, task)
    }

    /** Lets a new agent work on [task], which is noted as such already. If that fails, the list says again what it said [before]. */
    private fun startAgent(task: ListedTask, before: ListedTask, said: String? = null) = orBack(before, task) {
        val now = checkNotNull(known)
        val list = now.list
        val instructions = textFor(now.settings.instructions)
        val report = textFor(now.settings.report)
        val meanwhile = onEdt { list.tasks.filter { it.key != task.key && it.number != null && shown(it) in setOf(Shown.WORKING, Shown.ASK) } }
        val prompt = BoardPrompts.start(task, BoardPrompts.Around(list.place(task.place)?.note.orEmpty(), instructions, report, meanwhile), said)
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
        noted = 0
        message = null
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
            val message = onEdt { remembered(task)?.message }?.let(::sentBack)
            list.replace(task, task.copy(state = TaskState.READY, notes = task.notes + listOfNotNull(note, message)))
        }
        onEdt {
            letGo(task, evenIfBusy = true)
            remember(task) {
                session = null
                message = null
            }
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

    private fun reply(ask: JsonObject, wanted: String) {
        val message = limited(wanted).trim()
        if (message.isEmpty()) throw BoardProblem("Write what is missing first.")
        // What was sent back before goes first.
        val waits = onEdt { manager.freeWorkers == 0 || known?.list?.tasks.orEmpty().any { shown(it) == Shown.SENT } }
        lateinit var sent: ListedTask
        val before = changeTask(ask, setOf(Shown.CHECK, Shown.STUCK), "Its agent is busy at the moment. Send it when that is done.") { list, task ->
            // Only what is in the list has a number, and only with that it can be followed.
            val numbered = task.copy(number = task.number ?: nextNumber(list))
            sent = if (waits) numbered else numbered.copy(state = TaskState.WORKING, notes = task.notes + sentBack(BoardPrompts.short(message)))
            list.replace(task, sent)
        }
        if (!waits) return deliver(before, sent, message)
        onEdt {
            val last = memory.boardTasks.maxOfOrNull { it.messageAt } ?: 0
            remember(sent) {
                this.message = message
                messageAt = maxOf(System.currentTimeMillis(), last + 1)
                messageHeld = null
            }
        }
    }

    /** Gives [message] to an agent. The list says so already: [sent] is what the task was made of [before]. */
    private fun deliver(before: ListedTask, sent: ListedTask, message: String) {
        val said = onEdt { agentOf(before)?.report?.summary }
        // The agent may have forgotten how the project wants its reports by now.
        val report = checkNotNull(known).settings.report.takeIf { Files.isRegularFile(it) }?.let { FileUtil.toSystemIndependentName(root?.relativize(it).toString()) }
        val taken = orBack(before, sent) { onEdt { send(sent, message, report) } }
        if (!taken) startAgent(sent.copy(notes = sent.notes.dropLast(1) + "${today()}, sent back: $message"), before, said)
    }

    /** Gives [message] to the session that knows the task, also after it was closed. False if there is none that can take it. */
    private fun send(task: ListedTask, message: String, report: String?): Boolean {
        val id = remembered(task)?.session ?: return false
        sessionOf(task)?.let { session ->
            if (manager.sendPrompt(session, BoardPrompts.message(message, report))) return true.also { link(task, session) }
            // Its pane is there, but Claude is not: it was ended there, or the IDE was restarted.
            manager.close(session, focusNext = false, notify = false)
        }
        val closed = manager.closedSessions.find { it.id == id } ?: return false
        if (manager.whyNotReopen(closed) != null) return false
        link(task, manager.reopenAsWorker(id, BOARD_OWNER, BoardPrompts.reopened(message, report)) ?: return false)
        return true
    }

    private fun answer(ask: JsonObject) {
        val key = names.key(ask.string("key").orEmpty())
        val answers = (ask["answers"] as? JsonObject)?.entrySet()?.associate { (question, answer) -> question to answer.asString }.orEmpty()
        val list = checkNotNull(known).list
        val answered = onEdt { list.tasks.find { it.key == key }?.let(::sessionOf)?.let { manager.answer(it, answers) } }
        if (answered != true) throw BoardProblem("Its question is back in its pane. Answer it there.")
    }

    // --- For the page and the panes. On the EDT. ---

    /** The open session of the task the page calls [name]. */
    fun sessionOf(name: String): ClaudeSession? = names.key(name).let { key -> known?.list?.tasks?.find { it.key == key } }?.let(::sessionOf)

    /** What the page calls the task [session] works on. */
    fun taskOf(session: ClaudeSession): String? = memory.boardTasks.filter { it.session == session.id }
        .firstNotNullOfOrNull { remembered -> known?.list?.tasks?.find { it.number?.toString() == remembered.key && it.state in begun } }?.let { names.name(it.key) }

    /** The name in the list of the task the page calls [name]. Only that one is still known after a restart. */
    fun keyOf(name: String): String = names.key(name)

    /** A task that waits for the user. [unsent]: what they have sent back did not go out. */
    internal class Waiting(val name: String, val title: String, val state: Shown, val unsent: Boolean)

    internal fun waiting(): List<Waiting> = known?.list?.tasks.orEmpty().mapNotNull { task ->
        val shown = shown(task)?.takeIf { it == Shown.ASK || it == Shown.CHECK || it == Shown.STUCK } ?: return@mapNotNull null
        Waiting(names.name(task.key), task.title, shown, remembered(task)?.message != null && isReported(shown))
    }

    /** What the page shows (`BoardState` in bridge.ts), or null if nothing was read yet. */
    fun picture(): JsonObject? {
        val known = known ?: return null
        return JsonObject().apply {
            add("tasks", JsonArray().apply { known.list.tasks.forEach { task -> shown(task)?.let { add(picture(task, it)) } } })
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
            })
            addProperty("auto", board.auto)
            whyAutoOff?.let { addProperty("autoOff", it) }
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
        val agent = agentOf(task)
        val session = agent?.session
        if (session != null) addProperty("pane", true)
        if (task.state in begun) remembered(task)?.let { remembered ->
            val message = remembered.message ?: return@let
            add("sent", JsonObject().apply {
                addProperty("message", message)
                remembered.messageHeld?.let { addProperty("held", it) }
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
                }
            }
            Shown.CHECK, Shown.STUCK -> {
                addProperty("said", said(task, shown, agent))
                agent?.report?.slides?.let { add("slides", picture(it)) }
            }
            Shown.SENT -> addProperty("said", said(task, reached(task), agent))
        }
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
        worker.shutdownNow()
    }

    companion object {
        private val LOG = logger<BoardTasks>()

        /** How long an agent may be idle without a report before it counts as stuck, in milliseconds. */
        private const val NO_REPORT_TIME = 20_000L

        /** How long a shell and claude may take to start, in milliseconds. */
        private const val START_TIME = 15_000L
        private const val HELD_UP = "It has not begun yet. Claude may be asking something in its pane, for example whether this folder can be trusted."
        private const val MAX_REMEMBERED = 1000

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
