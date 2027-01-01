package dev.claudegrid.session

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.intellij.ide.IdeEventQueue
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.messages.Topic
import dev.claudegrid.api.ApiFiles
import dev.claudegrid.api.GridApiAccess
import dev.claudegrid.board.BoardPrompts
import dev.claudegrid.compat.EmbeddedTerminal
import dev.claudegrid.compat.TerminalCompat
import dev.claudegrid.state.ClaudeGridState
import dev.claudegrid.state.LayoutMode
import dev.claudegrid.state.SessionState
import java.awt.KeyboardFocusManager
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

interface ClaudeGridListener {
    /** Sessions were added/removed, or layout/maximize changed: the grid must rebuild its splitters. */
    fun structureChanged() {}

    /** A session's name, busy state, status, report, attention flag, done mark or favorite mark changed. */
    fun sessionUpdated(session: ClaudeSession) {}

    /** The user switched agent control on or off. */
    fun agentControlChanged() {}

    /** The user changed how many agent sessions may be active at once. */
    fun maxParallelChanged() {}

    /** The board was switched on or off, or shown or hidden. */
    fun boardChanged() {}

    /** Move keyboard focus to this session's terminal. */
    fun focusRequested(session: ClaudeSession) {}

    /** The user has gone to this session's pane from somewhere else. */
    fun paneEntered(session: ClaudeSession) {}

    /** The tasks of the board, or what their agents are doing, changed. */
    fun tasksChanged() {}

    /** The user points at a task of the board whose session this is, or at none. */
    fun sessionPointedAt(session: ClaudeSession?) {}

    companion object {
        @JvmField
        @Topic.ProjectLevel
        val TOPIC: Topic<ClaudeGridListener> = Topic.create("Claude Grid", ClaudeGridListener::class.java)
    }
}

/**
 * Owns all Claude sessions of a project. Sessions outlive the grid editor: closing the editor tab only hides them,
 * they are terminated when closed explicitly or when the project closes.
 */
@Service(Service.Level.PROJECT)
class ClaudeSessionManager(private val project: Project) : Disposable {
    private val state get() = ClaudeGridState.getInstance(project).state
    private val _sessions = mutableListOf<ClaudeSession>()
    private var restored = false

    /** Whether the panes of the last time are back. Before that, a session that is missing may only not be there yet. */
    val isRestored: Boolean get() = restored
    var projectClosing = false
        private set

    /** All open sessions in grid order, including minimized ones. */
    val sessions: List<ClaudeSession> get() = _sessions

    /** The sessions tiled in the grid. */
    val visibleSessions: List<ClaudeSession> get() = _sessions.filter { !it.minimized }

    /** The sessions shown as chips in the dock. */
    val minimizedSessions: List<ClaudeSession> get() = _sessions.filter { it.minimized }

    var layout: LayoutMode
        get() = state.layout
        set(value) {
            if (state.layout == value) return
            state.layout = value
            maximizedId = null
            publisher.structureChanged()
        }

    /**
     * Whether Claude in the panes and connected tools may start and control sessions (the grid API). Off until the user
     * switches it on. A pane gets the tools when its claude starts, so open ones need a reload after switching it on;
     * switching it off takes effect at once.
     */
    var agentControl: Boolean
        get() = state.agentControl
        set(value) {
            if (state.agentControl == value) return
            state.agentControl = value
            publisher.agentControlChanged()
        }

    /**
     * How many sessions started for a task, through the grid API or the board, may be active at once. Only the user changes
     * it; a caller of the API still has to ask for parallel work. Takes effect with the next start; lowering it does not stop
     * sessions that are already active.
     */
    var maxParallel: Int
        get() = state.maxParallel.coerceIn(1, ClaudeGridState.MAX_PARALLEL)
        set(value) {
            val limit = value.coerceIn(1, ClaudeGridState.MAX_PARALLEL)
            if (maxParallel == limit) return
            state.maxParallel = limit
            publisher.maxParallelChanged()
        }

    /** The sessions that count for [maxParallel]. */
    val activeWorkers: List<ClaudeSession> get() = _sessions.filter { it.isWorker && it.status.active }

    /** How many more may start. More can be active than allowed: the user can lower the limit, or start a task of the board anyway. */
    val freeWorkers: Int get() = (maxParallel - activeWorkers.size).coerceAtLeast(0)

    var maximizedId: String? = null
        private set

    /** The session whose terminal last had focus (target of Close / Maximize / Minimize). */
    var focusedId: String? = null

    val focusedSession: ClaudeSession? get() = visibleSessions.let { v -> v.find { it.id == focusedId } ?: v.firstOrNull() }

    /** Creates the terminal of a session; replaced by a fake in tests. The last one is [panesSeen]. */
    internal var terminalFactory: (Project, String, String, Map<String, String>, Boolean) -> EmbeddedTerminal = TerminalCompat::create

    /**
     * Whether the user sees the panes, or is about to. Then a terminal waits for its pane, to begin with the right size. Behind
     * the board, or while the tool window is closed, that could take forever, and the agents have to work there as well.
     * The grid knows it; without one there are no panes.
     */
    internal var panesSeen: () -> Boolean = { false }

    /** Whether the pane's claude is alive, i.e. text sent to the terminal does not end up in the shell; replaced in tests. */
    internal var claudeRunning: (ClaudeSession) -> Boolean =
        { !SystemInfo.isUnix || ConversationTracker.claudeProcess(it.id) != null }

    private val publisher get() = project.messageBus.syncPublisher(ClaudeGridListener.TOPIC)

    init {
        project.messageBus.connect(this).subscribe(ProjectCloseListener.TOPIC, object : ProjectCloseListener {
            override fun projectClosing(project: Project) {
                if (project != this@ClaudeSessionManager.project) return
                // Catch a conversation switch the title listener has not seen yet, before the state is saved.
                _sessions.forEach(::syncConversation)
                projectClosing = true
            }
        })
    }

    /** While the persisted sessions are re-created, only some of them are there. */
    private var restoring = false

    /** Agents of the board that were working when the IDE was closed, and go on once they are restored: auto mode is on. */
    val hasInterrupted: Boolean get() = !restored && state.sessions.any(::goesOn)

    /** One that has not confirmed its last message gets that from the board, and has nothing else to do. */
    private fun goesOn(s: SessionState): Boolean = s.atWork && s.outcome == null && s.undelivered == null && s.owner == BOARD_OWNER && state.board && state.boardAuto

    /** Re-creates the persisted sessions once, when the grid is first opened (not at IDE startup). */
    fun restoreIfNeeded() {
        if (restored) return
        restored = true
        restoring = true
        try {
            restoreAll()
        } finally {
            restoring = false
        }
        if (_sessions.isNotEmpty()) publisher.structureChanged()
    }

    private fun restoreAll() {
        pruneEmptyClosed()
        sweepSlides()
        for (s in state.sessions.toList()) {
            val id = s.id ?: continue
            val name = s.name ?: nextDefaultName()
            val workDir = s.workDir ?: project.basePath ?: continue
            val conversationId = knownConversation(id, s)
            // Claude's picker would wait for the user and take no prompt.
            val goesOn = goesOn(s) && conversationId != null
            if (goesOn) {
                // What its claude has never got is still in the file, and may be all there is of the task.
                val got = !s.awaitingPrompt && ConversationTracker.hasMessages(id) == true
                if (got || !Files.isRegularFile(ConversationTracker.promptFile(id))) writePrompt(id, BoardPrompts.INTERRUPTED)
            }
            if (s.minimized && !goesOn) {
                // Dormant: started only when the user restores it from the dock.
                add(ClaudeSession(id, name, workDir, conversationId).also { it.minimized = true; it.adopt(s) })
            } else {
                start(id, name, workDir, conversationId, resume = true, newPrompt = goesOn) { it.adopt(s) }
            }
        }
    }

    /** "CLAUDE <n>" with the lowest n not used by another session. */
    fun nextDefaultName(): String {
        val used = _sessions.mapNotNull { DEFAULT_NAME.matchEntire(it.name)?.groupValues?.get(1)?.toIntOrNull() }.toSet()
        return "CLAUDE ${generateSequence(1) { it + 1 }.first { it !in used }}"
    }

    /** @param pickFromClaude run `claude --resume` without an id, i.e. let the user pick a conversation in Claude's own picker. */
    fun createSession(
        name: String = nextDefaultName(),
        workDir: String = project.basePath ?: System.getProperty("user.home"),
        pickFromClaude: Boolean = false,
    ): ClaudeSession {
        restoreIfNeeded()
        val id = UUID.randomUUID().toString()
        val session = start(id, name, workDir, conversationId = if (pickFromClaude) null else id, resume = pickFromClaude)
        showStarted(session)
        return session
    }

    /**
     * Starts a session for a task: it works on [WorkerSpec.prompt] right away and is expected to report back (see
     * [report]). The user keeps the focus they have. The caller has to respect [freeWorkers], unless the user wants to go beyond it.
     */
    fun createWorker(spec: WorkerSpec): ClaudeSession {
        restoreIfNeeded()
        val id = UUID.randomUUID().toString()
        writePrompt(id, spec.prompt)
        val workDir = project.basePath ?: System.getProperty("user.home")
        val session = start(id, spec.title, workDir, conversationId = id, resume = false) {
            it.autoName = false
            it.owner = spec.owner
            it.model = spec.model
            it.permissionMode = spec.permissionMode
        }
        showWorker()
        return session
    }

    /** The launch command and `get_task` read the prompt from this file. */
    private fun writePrompt(id: String, prompt: String) {
        // A leading dash would be read as an option of the claude command.
        Files.writeString(ConversationTracker.promptFile(id), if (prompt.startsWith("-")) " $prompt" else prompt)
    }

    /** Shows a session that was started for a task, without moving the focus. */
    private fun showWorker() {
        // A maximized pane would hide the new one.
        maximizedId = null
        persistSessions()
        publisher.structureChanged()
    }

    // --- Messages for a claude that is running ---

    /** How long Claude may take to confirm a message, in milliseconds. Replaced in tests. */
    internal var confirmTime = CONFIRM_TIME

    /**
     * Gives [text] to an idle session as its next prompt. Returns false if its claude cannot take it right now. True does not mean
     * that Claude has it: until it says so ([prompted]), the message is the [ClaudeSession.delivery] of the session, which keeps
     * its report and counts as working. If nothing comes, its claude is started again with [again]. That happens at once if the
     * last message got lost in the same claude, because it may still be in the input line.
     */
    fun sendPrompt(session: ClaudeSession, text: String, again: String = text, confirms: Boolean = !text.startsWith("/")): Boolean {
        val terminal = session.terminal ?: return false
        if (session !in _sessions || session.status != SessionStatus.IDLE && session.status != SessionStatus.ERROR) return false
        if (session.delivery != null && session.delivery?.way != Delivery.Way.LEFT) return startAgain(session, Delivery(text, again, confirms, Delivery.Way.STARTED))
        if (!session.hasHooks || !claudeRunning(session) || !terminal.sendPrompt(text)) return false
        val delivery = Delivery(text, again, confirms).also { session.delivery = it }
        persistSessions()
        setStatus(session, SessionStatus.WORKING, "waiting for Claude to take the message")
        watch(session, delivery)
        return true
    }

    /** Claude has got [prompt]: the message it was given, or something the user has typed in its pane. */
    internal fun prompted(session: ClaudeSession, prompt: String) {
        val delivery = session.delivery ?: return forgetSetAside(session)
        if (delivery.isIn(prompt)) {
            session.delivery = null
            // What it has said before is about the last prompt.
            session.report = null
            session.setAside = null
        } else {
            delivery.pending = false
        }
        persistSessions()
        ClaudeGridState.saveSoon(project)
        publisher.sessionUpdated(session)
    }

    /** The claude of [session] is there. If it was started with a message, it takes that right away. */
    internal fun claudeStarted(session: ClaudeSession) {
        val delivery = session.delivery?.takeIf { it.way == Delivery.Way.STARTED && session.awaitingPrompt } ?: return
        delivery.pending = true
        watch(session, delivery)
    }

    /** Sees to it that [session] does not wait forever for Claude to confirm [delivery]. */
    private fun watch(session: ClaudeSession, delivery: Delivery) {
        AppExecutorUtil.getAppScheduledExecutorService().schedule({
            onEdt {
                if (session !in _sessions || session.delivery !== delivery || !delivery.pending || projectClosing) return@onEdt
                // It is doing something, perhaps with the message.
                if (session.busy) watch(session, delivery) else notArrived(session, delivery)
            }
        }, confirmTime, TimeUnit.MILLISECONDS)
    }

    private fun notArrived(session: ClaudeSession, delivery: Delivery) {
        val inPane = userIsIn(session)
        LOG.info("Claude has not confirmed a message (${delivery.way}, command: ${!delivery.confirms}, minimized: ${session.minimized}, user in the pane: $inPane)")
        // Whoever is typing there must not lose that. And a command may have been carried out.
        if (delivery.way == Delivery.Way.TYPED && delivery.confirms && !inPane && session.status == SessionStatus.WORKING) {
            try {
                if (startAgain(session, Delivery(delivery.text, delivery.again, delivery.confirms, Delivery.Way.STARTED))) return
            } catch (e: Exception) {
                return LOG.warn("Cannot start claude again for a message", e)
            }
        }
        delivery.pending = false
        session.awaitingPrompt = false
        if (session.status == SessionStatus.WORKING || session.status == SessionStatus.STARTING) {
            setStatus(session, SessionStatus.IDLE, "the last message did not arrive")
        }
        persistSessions()
        publisher.sessionUpdated(session)
    }

    /** Ends the claude of [session] and starts it in the same conversation with [delivery]. Returns false if it would not know that conversation. */
    private fun startAgain(session: ClaudeSession, delivery: Delivery): Boolean {
        if (session.conversationId == null || ConversationTracker.hasMessages(session.id) == false) return false
        writePrompt(session.id, delivery.again)
        replace(session, delivery)
        return true
    }

    /**
     * Whether the questions of the board's agents are answered there. Then Claude's hook waits for [answer], and the pane shows
     * no question meanwhile. Switching it off gives them back to their panes.
     */
    internal var questionsAnsweredOnBoard = false
        set(value) {
            field = value
            if (!value) _sessions.forEach(::giveQuestionBack)
        }

    /** Takes what [session] asks. The hook gets the result: the answer, or null for Claude to ask in the pane. */
    internal fun takeQuestion(session: ClaudeSession, asked: JsonObject): CompletableFuture<JsonObject?> {
        val answer = CompletableFuture<JsonObject?>()
        session.question = asked
        session.userAnswers = false
        if (session.owner != BOARD_OWNER || !questionsAnsweredOnBoard) {
            answer.complete(null)
        } else {
            session.heldQuestion = answer
            watch(session, answer)
            // Claude was interrupted while it waited. No hook tells about that, only its title.
            answer.whenComplete { _, _ ->
                if (answer.isCancelled) onEdt {
                    if (session.heldQuestion !== answer) return@onEdt
                    session.heldQuestion = null
                    setStatus(session, SessionStatus.WORKING)
                    if (!session.busy) settleSoon(session)
                }
            }
        }
        setStatus(session, SessionStatus.NEEDS_INPUT, "question")
        return answer
    }

    /** Answers what [session] asks, by question. Returns false if it is not waiting for that any more. */
    internal fun answer(session: ClaudeSession, answers: Map<String, String>): Boolean {
        val held = session.heldQuestion ?: return false
        val input = session.question?.deepCopy() ?: return false
        input.add("answers", JsonObject().apply { answers.forEach { (question, answer) -> addProperty(question, answer) } })
        session.heldQuestion = null
        setStatus(session, SessionStatus.WORKING)
        return held.complete(JsonObject().apply {
            add("hookSpecificOutput", JsonObject().apply {
                addProperty("hookEventName", "PreToolUse")
                addProperty("permissionDecision", "allow")
                add("updatedInput", input)
            })
        })
    }

    /** Lets Claude ask in the pane, where it can be answered from now on. */
    internal fun giveQuestionBack(session: ClaudeSession) {
        val held = session.heldQuestion ?: return
        session.heldQuestion = null
        held.complete(null)
        publisher.sessionUpdated(session)
    }

    /** The user goes to the pane to answer there, however long that takes. */
    internal fun answerInPane(session: ClaudeSession) {
        if (session.status != SessionStatus.NEEDS_INPUT) return
        session.userAnswers = true
        session.heldRequests.toList().forEach { release(session, it) }
        giveQuestionBack(session)
        publisher.sessionUpdated(session)
    }

    // --- Nobody answers ---

    private val autoMode: Boolean get() = state.board && state.boardAuto

    /** How long auto mode waits for the user before it goes on without them, in milliseconds. Replaced in tests. */
    internal var awayTime = AWAY_TIME

    /** Whether the user is at work in the pane right now. The focus alone says little: it stays there when they leave. Replaced in tests. */
    internal var userIsIn: (ClaudeSession) -> Boolean = { session ->
        val focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
        focused != null && IdeEventQueue.getInstance().idleTime < awayTime &&
            session.terminal?.component?.let { SwingUtilities.isDescendingFrom(focused, it) } == true
    }

    /** Whether the task of [session] is set aside if nobody answers what it asks now. */
    internal fun isSetAsideSoon(session: ClaudeSession): Boolean =
        autoMode && !session.userAnswers && (session.heldQuestion != null || session.heldRequests.isNotEmpty())

    /**
     * The pane of [session] asks the user whether [tool] may be used; a question that is asked there counts as well. Claude shows
     * that at once and takes whatever comes first, the user's decision or the result of this. So auto mode can say no if nobody
     * is there. A later result does no harm: Claude ignores it.
     */
    internal fun takeRequest(session: ClaudeSession, tool: String?, input: JsonObject?): CompletableFuture<JsonObject?> {
        val answer = CompletableFuture<JsonObject?>()
        if (session.owner != BOARD_OWNER || !autoMode || session.userAnswers) return answer.also { it.complete(null) }
        val request = HeldRequest(tool, input, answer)
        session.heldRequests += request
        watch(session, answer)
        answer.whenComplete { _, _ -> if (answer.isCancelled) onEdt { session.heldRequests -= request } }
        publisher.sessionUpdated(session)
        return answer
    }

    /** Claude has used [tool], so the user has allowed it. Claude does not end the hook that still waits for that. */
    internal fun requestGranted(session: ClaudeSession, tool: String?, input: JsonObject?) {
        // Once a question is answered, its input has the answers as well.
        session.heldRequests.filter { it.tool == tool && (it.input == input || it.input?.get("questions")?.equals(input?.get("questions")) == true) }
            .forEach { release(session, it) }
    }

    private fun release(session: ClaudeSession, request: HeldRequest) {
        session.heldRequests -= request
        request.answer.complete(null)
    }

    /** The user is writing an answer to [session], so there is no hurry. */
    internal fun attend(session: ClaudeSession) {
        session.attendedAt = System.currentTimeMillis()
    }

    /** Sees to it that nothing waits forever for [answer]: in auto mode the task is set aside, otherwise its pane goes on asking. */
    private fun watch(session: ClaudeSession, answer: CompletableFuture<JsonObject?>, since: Long = System.currentTimeMillis()) {
        val now = System.currentTimeMillis()
        val end = since + TimeUnit.SECONDS.toMillis(QUESTION_SECONDS)
        val due = (maxOf(since, session.attendedAt) + awayTime).let { if (it > now) it else now + awayTime }
        AppExecutorUtil.getAppScheduledExecutorService().schedule({
            onEdt {
                if (answer.isDone) return@onEdt
                if (userIsIn(session)) attend(session)
                val time = System.currentTimeMillis()
                when {
                    autoMode && time >= maxOf(since, session.attendedAt) + awayTime -> setAside(session, answer)
                    time < end -> watch(session, answer, since)
                    session.heldQuestion === answer -> giveQuestionBack(session)
                    else -> session.heldRequests.find { it.answer === answer }?.let { release(session, it) }
                }
            }
        }, minOf(due, end) - now, TimeUnit.MILLISECONDS)
    }

    /**
     * Nobody is there to answer, and other tasks could go on: Claude is told so. It decides by itself what is easy to undo, or
     * reports that it is blocked, which makes room for the next task. The user can still answer its question then.
     */
    private fun setAside(session: ClaudeSession, answer: CompletableFuture<JsonObject?>) {
        val request = session.heldRequests.find { it.answer === answer }
        if (request != null) session.heldRequests -= request else session.heldQuestion = null
        if (session.status == SessionStatus.NEEDS_INPUT) {
            val question = session.question
            if (question != null) session.setAside = question
            if (session.heldRequests.isEmpty()) {
                setStatus(session, SessionStatus.WORKING)
                // It may have been interrupted long ago. No hook tells about that.
                if (!session.busy) settleSoon(session)
            }
        }
        val asks = request == null || request.input?.has("questions") == true
        val why = if (asks) BoardPrompts.AWAY_QUESTION else BoardPrompts.AWAY_PERMISSION
        answer.complete(JsonObject().apply {
            add("hookSpecificOutput", JsonObject().apply {
                if (request == null) {
                    addProperty("hookEventName", "PreToolUse")
                    addProperty("permissionDecision", "deny")
                    addProperty("permissionDecisionReason", why)
                } else {
                    addProperty("hookEventName", "PermissionRequest")
                    add("decision", JsonObject().apply {
                        addProperty("behavior", "deny")
                        addProperty("message", why)
                    })
                }
            })
        })
    }

    /** What [session] has asked while the user was away is answered or no longer of interest. */
    internal fun forgetSetAside(session: ClaudeSession) {
        if (session.setAside == null) return
        session.setAside = null
        persistSessions()
        publisher.sessionUpdated(session)
    }

    private fun onEdt(action: () -> Unit) = ApplicationManager.getApplication().invokeLater(action, ModalityState.any(), project.disposed)

    /** Records what a worker says about its task; the session counts as finished once its turn ends. */
    fun report(session: ClaudeSession, outcome: Outcome, summary: String, slides: Slides? = null, pullRequest: String? = null) {
        if (session !in _sessions) return
        session.report = SessionReport(outcome, summary, System.currentTimeMillis(), slides, pullRequest)
        // It has found a way without the answer, unless that is on its way.
        if (outcome == Outcome.DONE && session.delivery == null) session.setAside = null
        persistSessions()
        publisher.sessionUpdated(session)
        if (slides != null) sweepSlides()
    }

    /** Nobody will look at the slides of this session any more; it may be open or closed. Its report stays. */
    fun dropSlides(id: String) {
        _sessions.find { it.id == id }?.let { session ->
            session.report = session.report?.let { SessionReport(it.outcome, it.summary, it.at, pullRequest = it.pullRequest) }
            persistSessions()
        }
        // A copy, because changes inside of an entry are not saved.
        state.closed = state.closed.mapTo(mutableListOf()) { closed ->
            if (closed.id == id) SessionState().also { it.copyFrom(closed); it.reportSlides = null } else closed
        }
    }

    /** Deletes the files of slides that no report refers to any more: they were replaced, accepted, or their session is forgotten. */
    private fun sweepSlides() {
        val all = _sessions.mapNotNull { it.report?.slides } + (state.sessions + state.closed).mapNotNull { Slides.of(it.reportSlides) }
        val inUse = all.mapTo(HashSet()) { it.folder }
        val place = SlideFiles.placeOf(project)
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                SlideFiles.sweep(place, inUse)
            } catch (e: Exception) {
                LOG.info("Cannot delete old slides", e)
            }
        }
    }

    /** Applies what Claude's hooks (or its title) say about the session. */
    internal fun setStatus(session: ClaudeSession, status: SessionStatus, detail: String? = null) {
        if (session !in _sessions || !session.updateStatus(status, detail)) return
        // Something else has ended there, and the message was not a part of it. Or nobody is there any more who could take it.
        if (!status.active) session.delivery?.takeIf { it.way == Delivery.Way.TYPED || status == SessionStatus.EXITED }?.pending = false
        // Whoever was at work has to be known even if the IDE crashes.
        if (session.isWorker && !restoring && !projectClosing) {
            persistSessions()
            ClaudeGridState.saveSoon(project)
        }
        publisher.sessionUpdated(session)
        if (status == SessionStatus.IDLE) putAwayFinishedWorker(session)
    }

    /** A worker that is done makes room for the next one; it waits in the dock for a review. Stays if the user is in it. */
    private fun putAwayFinishedWorker(session: ClaudeSession) {
        if (!session.isWorker || session.report?.outcome != Outcome.DONE || session.minimized || focusedId == session.id) return
        minimize(session, focusNext = false)
        session.needsAttention = true
        publisher.sessionUpdated(session)
    }

    /** Recently closed sessions, most recent first. */
    val closedSessions: List<SessionState> get() = state.closed

    /** Reopens a recently closed session at its old grid position and resumes its conversation. */
    fun reopen(id: String): ClaudeSession? {
        restoreIfNeeded()
        _sessions.find { it.id == id }?.let { restore(it); return it }
        val session = resumeClosed(id) ?: return null
        showStarted(session)
        return session
    }

    /**
     * Reopens a closed session for [owner], whoever started it: it resumes its conversation, works on [prompt] right away
     * and reports to [owner] from now on. The user keeps the focus they have. There must be nothing in the way, see
     * [whyNotReopen]. What it has reported before is kept until Claude has the prompt; [confirms] tells whether it says so.
     */
    fun reopenAsWorker(id: String, owner: String, prompt: String, confirms: Boolean = !prompt.startsWith("/")): ClaudeSession? {
        restoreIfNeeded()
        if (state.closed.none { it.id == id }) return null
        writePrompt(id, prompt)
        val session = resumeClosed(id, newPrompt = true) {
            it.owner = owner
            it.delivery = Delivery(prompt, confirms = confirms, way = Delivery.Way.STARTED)
        } ?: return null
        showWorker()
        return session
    }

    /** Why a closed session cannot go on with a new prompt. */
    internal enum class NoReopen {
        /** Only Claude's picker could find its conversation. That would wait for the user, and it takes no prompt. */
        UNKNOWN,

        /** Its conversation is open in another pane, and two claudes must not write the same one. */
        OPEN,

        /** Claude has no conversation of it any more, so it would start from scratch and not know what the prompt is about. */
        GONE,
    }

    /** The open session that is in the conversation of a closed one. */
    internal fun openedInstead(closed: SessionState): ClaudeSession? =
        closed.id?.let { knownConversation(it, closed) }?.let { conversation -> _sessions.find { it.conversationId == conversation } }

    internal fun whyNotReopen(closed: SessionState): NoReopen? {
        val conversation = closed.id?.let { knownConversation(it, closed) }
        return when {
            conversation == null -> NoReopen.UNKNOWN
            openedInstead(closed) != null -> NoReopen.OPEN
            ConversationTracker.hasMessages(closed.id!!) == false -> NoReopen.GONE
            else -> null
        }
    }

    private fun resumeClosed(id: String, newPrompt: Boolean = false, configure: (ClaudeSession) -> Unit = {}): ClaudeSession? {
        val closed = state.closed.find { it.id == id } ?: return null
        val workDir = closed.workDir ?: project.basePath ?: return null
        state.closed = state.closed.filterTo(mutableListOf()) { it.id != id }
        return start(
            id, closed.name ?: nextDefaultName(), workDir, knownConversation(id, closed), resume = true,
            index = closed.position.takeIf { it >= 0 } ?: _sessions.size, newPrompt = newPrompt,
        ) {
            it.adopt(closed)
            configure(it)
        }
    }

    fun reopenLast(): ClaudeSession? = state.closed.firstOrNull()?.id?.let(::reopen)

    /** Forgets the list only; Claude's own conversation files are never touched. */
    fun clearClosed() {
        state.closed.forEach { s -> s.id?.let(ConversationTracker::forget) }
        state.closed = mutableListOf()
        publisher.structureChanged()
    }

    private fun showStarted(session: ClaudeSession) {
        maximizedId = null
        focusedId = session.id
        persistSessions()
        publisher.structureChanged()
        publisher.focusRequested(session)
    }

    /**
     * The conversation a persisted pane was last in: what its hook reported (the latest truth), else what was saved,
     * else the pane id for state written before 0.3.1 (null if it was started via Claude's picker).
     */
    private fun knownConversation(id: String, s: SessionState): String? =
        ConversationTracker.conversationId(id)
            ?: s.conversationId?.takeIf(ConversationTracker::isValidId)
            ?: id.takeIf { !s.pickOnResume && ConversationTracker.isValidId(it) }

    private fun start(
        id: String, name: String, workDir: String, conversationId: String?, resume: Boolean, index: Int = _sessions.size,
        newPrompt: Boolean = !resume, configure: (ClaudeSession) -> Unit = {},
    ): ClaudeSession {
        val session = add(ClaudeSession(id, name, workDir, conversationId).also(configure), index)
        launch(session, resume, newPrompt)
        return session
    }

    private fun add(session: ClaudeSession, index: Int = _sessions.size): ClaudeSession {
        Disposer.register(this, session)
        _sessions.add(index.coerceIn(0, _sessions.size), session)
        return session
    }

    /**
     * Starts the shell and `claude` for [session]: resumes its conversation if [resume], else starts it new;
     * shows Claude's picker if the conversation is unknown. [newPrompt] tells that the session's prompt file, if it has
     * one, is not part of the conversation yet, so Claude gets it when it resumes as well.
     */
    private fun launch(session: ClaudeSession, resume: Boolean, newPrompt: Boolean = !resume) {
        val env = mapOf(
            ConversationTracker.PANE_ENV to session.id,
            ConversationTracker.DIR_ENV to ConversationTracker.dir.toString(),
        ) + GridApiAccess.getInstance(project).paneEnv(session.id)
        val terminal = try {
            terminalFactory(project, session.workDir, session.name, env, panesSeen())
        } catch (e: Throwable) {
            session.delivery?.pending = false
            throw e
        }
        session.attach(terminal)
        val conversation = session.conversationId
        session.pristine = !resume && conversation != null
        val prompt = ConversationTracker.promptFile(session.id).takeIf { Files.isRegularFile(it) }
        session.awaitingPrompt = newPrompt && prompt != null
        setStatus(session, SessionStatus.STARTING)
        // The command is typed into the user's shell, so it has to be spelled for that shell (e.g. no `||` in PowerShell 5.1).
        // The terminal reports its shell a moment later; the command is queued until the shell has started anyway.
        terminal.withShellPath { shellPath ->
            val shell = ShellSyntax.of(shellPath)
            val cmd = (state.claudeCommand?.takeIf { it.isNotBlank() } ?: "claude") +
                options(session, shell)
            val promptArgument = prompt?.let { " " + (shell.contentOf(it.toString()) ?: shell.quote(ApiFiles.FETCH_TASK_PROMPT)) }.orEmpty()
            terminal.executeCommand(
                when {
                    conversation == null -> "$cmd --resume"
                    // --resume fails if the conversation was never written (no prompt sent yet); then start fresh with the
                    // same id. The prompt was never accepted either, so it goes with the fresh start.
                    resume -> shell.orElse(
                        "$cmd --resume $conversation" + if (newPrompt) promptArgument else "",
                        "$cmd --session-id $conversation$promptArgument",
                    )
                    else -> "$cmd --session-id $conversation$promptArgument"
                }
            )
        }
        terminal.onApplicationTitleChanged { title ->
            if (session !in _sessions) return@onApplicationTitleChanged
            // Claude retitles the terminal on start, /resume and /clear: a good moment to look for a conversation switch.
            syncConversation(session)
            updateActivity(session, titleGlyph(title))
            if (session.autoName) followTitle(session, title)
        }
        terminal.onTerminated {
            // The shell exited (e.g. `exit`): drop the pane. Ignore terminations caused by the project closing.
            if (!projectClosing && !project.isDisposed && session in _sessions) close(session)
        }
    }

    private fun options(session: ClaudeSession, shell: ShellSyntax): String = buildString {
        // --mcp-config takes any number of values, so another option has to follow it.
        // A worker needs its tools to report, even if agent control was switched off since it was started.
        ApiFiles.mcpConfig?.takeIf { agentControl || session.isWorker }?.let { append(" --mcp-config ").append(shell.quote(it.toString())) }
        append(" --settings ").append(shell.quote(ConversationTracker.settingsFile.toString()))
        session.model?.let { append(" --model ").append(shell.quote(it)) }
        session.permissionMode?.let { append(" --permission-mode ").append(shell.quote(it)) }
    }

    /** Adopts the conversation the pane's SessionStart hook reported, if it differs from the known one. */
    private fun syncConversation(session: ClaudeSession) {
        if (session.isDormant) return
        val reported = ConversationTracker.conversationId(session.id) ?: return
        if (reported == session.conversationId) return
        val switched = session.conversationId != null
        session.conversationId = reported
        if (switched && session.autoName) {
            // The old title belongs to the old conversation: fall back to a default name until Claude titles the new one.
            session.outdatedTitle = session.name
            applyName(session, nextDefaultName())
        }
        persistSessions()
    }

    /** Names an auto-named session after Claude's conversation title; Claude's generic "Claude Code" title is skipped. */
    private fun followTitle(session: ClaudeSession, terminalTitle: String?) {
        val topic = conversationTitle(terminalTitle) ?: return
        if (topic == session.outdatedTitle) return
        session.outdatedTitle = null
        applyName(session, topic)
    }

    /** Tracks whether Claude is working; finishing while minimized flags the dock chip. */
    private fun updateActivity(session: ClaudeSession, glyph: String?) {
        val busy = glyph != null && glyph != IDLE_GLYPH
        if (glyph == IDLE_GLYPH && session.status == SessionStatus.STARTING && !session.awaitingPrompt) {
            setStatus(session, SessionStatus.IDLE)
        }
        if (busy == session.busy) return
        if (session.busy && !busy && session.minimized) session.needsAttention = true
        session.busy = busy
        if (busy) session.pristine = false
        publisher.sessionUpdated(session)
        when {
            busy && session.status != SessionStatus.NEEDS_INPUT -> setStatus(session, SessionStatus.WORKING)
            // No hook tells about an interrupted turn (Esc); a regular end is reported before this check runs.
            !busy && session.status == SessionStatus.WORKING -> settleSoon(session)
        }
    }

    private fun settleSoon(session: ClaudeSession) {
        AppExecutorUtil.getAppScheduledExecutorService()
            .schedule({ onEdt { settleInterrupted(session) } }, INTERRUPT_CHECK_SECONDS, TimeUnit.SECONDS)
    }

    internal fun settleInterrupted(session: ClaudeSession) {
        // As long as a message is on its way, something else sees to it that this ends.
        if (session.status == SessionStatus.WORKING && !session.busy && !session.inBackground && session.delivery?.pending != true) {
            setStatus(session, SessionStatus.IDLE, "turn ended without a result, probably interrupted")
        }
    }

    /** Hides the session from the grid; its process keeps running and it waits in the dock. */
    fun minimize(session: ClaudeSession, focusNext: Boolean = true) {
        if (session.minimized || session !in _sessions) return
        session.minimized = true
        session.needsAttention = false
        if (maximizedId == session.id) maximizedId = null
        if (focusedId == session.id) focusedId = visibleSessions.firstOrNull()?.id
        persistSessions()
        publisher.structureChanged()
        if (focusNext) focusedSession?.let { publisher.focusRequested(it) }
    }

    /**
     * Nobody is at work in [session] and the user has dealt with what it came to, so it waits in the dock and asks for no
     * attention. They keep the focus they have.
     */
    fun putAway(session: ClaudeSession) {
        minimize(session, focusNext = false)
        if (!session.needsAttention) return
        // It was in the dock before.
        session.needsAttention = false
        publisher.sessionUpdated(session)
    }

    /** Brings a minimized session back to its grid slot; a dormant one (after a restart) resumes its conversation now. */
    fun restore(session: ClaudeSession) {
        if (session !in _sessions) return
        if (!session.minimized) {
            focusedId = session.id
            if (maximizedId != null && maximizedId != session.id) {
                maximizedId = null
                publisher.structureChanged()
            }
            publisher.focusRequested(session)
            return
        }
        session.minimized = false
        session.needsAttention = false
        if (session.isDormant) launch(session, resume = true)
        showStarted(session)
    }

    /** Shows a session that is in the dock or behind a maximized one. The user keeps the focus they have. */
    fun bringOut(session: ClaudeSession) {
        if (session !in _sessions || session.isDormant) return
        val covered = maximizedId != null && maximizedId != session.id
        if (!session.minimized && !covered) return
        session.minimized = false
        session.needsAttention = false
        maximizedId = null
        persistSessions()
        publisher.structureChanged()
    }

    /**
     * Restarts the session's `claude` process with the same conversation id, so changed settings, MCP servers etc.
     * take effect. The session is replaced by a fresh object in the same slot (the old one, its terminal and its
     * callbacks are disposed); name, maximize and minimize state are kept. A minimized session becomes dormant
     * and resumes when restored.
     *
     * The old claude is first asked to quit (SIGINT, which Claude Code handles as a clean exit with status 0, so the
     * `||` fallback of the launch command does not run) and given [GRACEFUL_STOP_SECONDS] to do so. Killing it right
     * away skips its shutdown, e.g. Remote Control would stay bound to the dead process and the new one could not
     * reconnect.
     */
    fun reload(session: ClaudeSession) {
        if (session !in _sessions || !reloading.add(session.id)) return
        val claude = if (session.isDormant) null else ConversationTracker.claudeProcess(session.id)
        if (claude == null || !SystemInfo.isUnix) {
            reloading.remove(session.id)
            replace(session)
            return
        }
        interrupt(claude)
        claude.onExit().completeOnTimeout(claude, GRACEFUL_STOP_SECONDS, TimeUnit.SECONDS).thenRun {
            ApplicationManager.getApplication().invokeLater({
                reloading.remove(session.id)
                if (session in _sessions) replace(session)
            }, project.disposed)
        }
    }

    /** Sends SIGINT via the system `kill` (the platform's signal helper is internal API); the reload's timeout covers a failure. */
    private fun interrupt(process: ProcessHandle) {
        try {
            ProcessBuilder("kill", "-INT", process.pid().toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (e: Exception) {
            LOG.debug("Cannot send SIGINT to claude (pid ${process.pid()})", e)
        }
    }

    /** Session ids whose old claude is shutting down for a reload; a second reload meanwhile is ignored. */
    private val reloading = mutableSetOf<String>()

    /** With a [delivery], claude starts with that, also if the session was minimized, and the user keeps the focus they have. */
    private fun replace(session: ClaudeSession, delivery: Delivery? = null) {
        val position = _sessions.indexOf(session)
        if (position < 0) return
        syncConversation(session)
        val fresh = ClaudeSession(session.id, session.name, session.workDir, session.conversationId).also {
            it.adopt(session.toState())
            it.minimized = session.minimized && delivery == null
            it.lastMessage = session.lastMessage
            if (delivery != null) it.delivery = delivery
        }
        // Kill the old process first so the old and the new claude never write the same conversation at once.
        _sessions.removeAt(position)
        Disposer.dispose(session)
        add(fresh, position)
        if (delivery != null) {
            try {
                launch(fresh, resume = true, newPrompt = true)
            } catch (e: Exception) {
                // Only the dock can show one without a terminal.
                fresh.minimized = true
                throw e
            } finally {
                showWorker()
            }
            return
        }
        if (!fresh.minimized) launch(fresh, resume = true)
        persistSessions()
        publisher.structureChanged()
        if (!fresh.minimized) {
            focusedId = fresh.id
            publisher.focusRequested(fresh)
        }
    }

    /**
     * Terminates the session and parks it in "Recently closed" so it can be resumed later. A session with nothing to
     * come back to (see [worthKeeping]) is dropped instead, so merely opened panes do not pile up in the history.
     */
    fun close(session: ClaudeSession, focusNext: Boolean = true, notify: Boolean = true) {
        val position = _sessions.indexOf(session)
        if (position < 0) return
        syncConversation(session)
        _sessions.removeAt(position)
        if (maximizedId == session.id) maximizedId = null
        if (focusedId == session.id) focusedId = visibleSessions.firstOrNull()?.id
        persistSessions()
        val keep = worthKeeping(session)
        if (keep) park(session, position) else ConversationTracker.forget(session.id)
        Disposer.dispose(session)
        GridApiAccess.getInstance(project).revokePane(session.id)
        publisher.structureChanged()
        if (focusNext) focusedSession?.let { publisher.focusRequested(it) }
        if (keep && notify) notifyClosed(session)
    }

    /**
     * Whether a closed session belongs in the history: the user named or marked it, Claude is working in it, or its
     * conversation has messages. Without a report from its claude (closed right after opening, or the hook cannot
     * run), only a pane that was started new and never worked in counts as empty.
     */
    private fun worthKeeping(session: ClaudeSession): Boolean = when {
        !session.autoName || session.done || session.favorite || session.busy -> true
        // Started via Claude's picker and no conversation was picked: reopening would only show the picker again.
        session.conversationId == null -> false
        else -> ConversationTracker.hasMessages(session.id) ?: !session.pristine
    }

    private fun park(session: ClaudeSession, position: Int) {
        val entry = session.toState().apply {
            closedAt = System.currentTimeMillis()
            this.position = position
        }
        val all = listOf(entry) + state.closed.filter { it.id != session.id }
        all.drop(ClaudeGridState.MAX_CLOSED).forEach { s -> s.id?.let(ConversationTracker::forget) }
        state.closed = all.take(ClaudeGridState.MAX_CLOSED).toMutableList()
    }

    /**
     * Drops closed sessions that were parked while empty ones were still kept (up to 0.5.1): never named by Claude
     * or the user, unmarked, and without messages or a conversation to resume. Entries whose transcript is unknown
     * stay, and so does every named one, even if Claude has deleted its transcript since.
     */
    internal fun pruneEmptyClosed() {
        val empty = state.closed.filter { s ->
            val id = s.id ?: return@filter false
            s.autoName && !s.done && !s.favorite && DEFAULT_NAME.matches(s.name.orEmpty()) &&
                (knownConversation(id, s) == null || ConversationTracker.hasMessages(id) == false)
        }.mapNotNullTo(mutableSetOf()) { it.id }
        if (empty.isEmpty()) return
        empty.forEach(ConversationTracker::forget)
        state.closed = state.closed.filterTo(mutableListOf()) { it.id !in empty }
    }

    private fun notifyClosed(session: ClaudeSession) {
        NotificationGroupManager.getInstance().getNotificationGroup("Claude Grid")
            .createNotification("Closed \"${session.name}\"", NotificationType.INFORMATION)
            .addAction(NotificationAction.createSimpleExpiring("Reopen") { reopen(session.id) })
            .notify(project)
    }

    /** A user-chosen name pins the session's name; a blank one switches back to Claude's conversation title. */
    fun rename(session: ClaudeSession, name: String) {
        if (name.isBlank()) {
            session.autoName = true
            persistSessions()
            return
        }
        session.autoName = false
        applyName(session, name)
    }

    private fun applyName(session: ClaudeSession, name: String) {
        if (name == session.name) return
        session.name = name
        persistSessions()
        publisher.sessionUpdated(session)
    }

    /** Marks the session as resolved (or not); only the user changes this, Claude's activity never does. */
    fun setDone(session: ClaudeSession, done: Boolean) {
        if (session !in _sessions || session.done == done) return
        session.done = done
        persistSessions()
        publisher.sessionUpdated(session)
    }

    fun toggleDone(session: ClaudeSession) = setDone(session, !session.done)

    /** Stars the session (or not) so it stands out; like the done mark, only the user changes this. */
    fun setFavorite(session: ClaudeSession, favorite: Boolean) {
        if (session !in _sessions || session.favorite == favorite) return
        session.favorite = favorite
        persistSessions()
        publisher.sessionUpdated(session)
    }

    fun toggleFavorite(session: ClaudeSession) = setFavorite(session, !session.favorite)

    fun toggleMaximize(session: ClaudeSession) {
        maximizedId = if (maximizedId == session.id) null else session.id
        publisher.structureChanged()
        publisher.focusRequested(session)
    }

    /**
     * Moves [session] into [target]'s grid slot; the sessions in between shift by one. Minimized sessions keep
     * their place in the list, so they still come back to their old slot when restored.
     */
    fun move(session: ClaudeSession, target: ClaudeSession) {
        if (session === target || session !in _sessions || target !in _sessions) return
        val from = _sessions.indexOf(session)
        val to = _sessions.indexOf(target)
        _sessions.removeAt(from)
        // After the removal, target's index dropped by one if it came after session; inserting there places
        // session behind target (moving forward) or in front of it (moving backward).
        _sessions.add(if (to > from) _sessions.indexOf(target) + 1 else _sessions.indexOf(target), session)
        focusedId = session.id
        persistSessions()
        publisher.structureChanged()
        publisher.focusRequested(session)
    }

    /** Moves [session] one visible slot forward (+1) or backward (-1), wrapping around. */
    fun moveBy(session: ClaudeSession, step: Int) {
        val visible = visibleSessions
        val index = visible.indexOf(session)
        if (index < 0 || visible.size < 2) return
        move(session, visible[Math.floorMod(index + step, visible.size)])
    }

    /** Cycles through the visible panes only; minimized sessions are never restored by this. */
    fun focusNext(step: Int) {
        val visible = visibleSessions
        if (visible.isEmpty()) return
        val index = visible.indexOfFirst { it.id == focusedId }.coerceAtLeast(0)
        val next = visible[Math.floorMod(index + step, visible.size)]
        focusedId = next.id
        if (maximizedId != null && maximizedId != next.id) {
            maximizedId = next.id
            publisher.structureChanged()
        }
        publisher.focusRequested(next)
    }

    fun proportion(key: String): Float? = state.proportions[key]

    fun saveProportion(key: String, value: Float) {
        state.proportions = HashMap(state.proportions).also { it[key] = value }
    }

    private fun persistSessions() {
        // From here on every claude is ended, and that is not what the next start should find.
        if (projectClosing) return
        state.sessions = _sessions.mapTo(mutableListOf()) { it.toState() }
    }

    private fun ClaudeSession.toState() = SessionState().also {
        it.id = id
        it.name = name
        it.workDir = workDir
        it.autoName = autoName
        it.conversationId = conversationId
        it.pickOnResume = conversationId == null
        it.minimized = minimized
        it.done = done
        it.favorite = favorite
        it.owner = owner
        it.model = model
        it.permissionMode = permissionMode
        it.outcome = report?.outcome?.name
        it.reportSummary = report?.summary
        it.reportedAt = report?.at ?: 0L
        it.reportSlides = report?.slides?.toJson()
        it.reportPullRequest = report?.pullRequest
        it.setAside = setAside?.toString()
        it.undelivered = delivery?.text
        it.atWork = isWorker && status.active
        it.awaitingPrompt = isWorker && awaitingPrompt
    }

    /** Takes over what was saved about a session, apart from its identity and whether it is minimized. */
    private fun ClaudeSession.adopt(s: SessionState) {
        autoName = s.autoName
        done = s.done
        favorite = s.favorite
        owner = s.owner
        model = s.model
        permissionMode = s.permissionMode
        report = s.toReport()
        setAside = s.toQuestion()
        delivery = s.undelivered?.let { Delivery(it, way = Delivery.Way.LEFT) }
    }

    override fun dispose() {
        // Children (sessions -> terminals) are disposed by Disposer; persisted state is kept for the next start.
        _sessions.clear()
    }

    companion object {
        private val LOG = logger<ClaudeSessionManager>()
        private val DEFAULT_NAME = Regex("CLAUDE (\\d+)")
        private val CLAUDE_TITLE = Regex("^([^\\p{L}\\p{N}\\s])\\s+(.+)$")
        private const val IDLE_GLYPH = "\u2733" // ✳

        /** How long a reload waits for the old claude to shut down cleanly before killing it. */
        private const val GRACEFUL_STOP_SECONDS = 5L

        /** How long after Claude's title went idle a turn without a Stop hook counts as interrupted. */
        private const val INTERRUPT_CHECK_SECONDS = 3L

        /** In milliseconds. Claude confirms a message within a second, but the IDE or a very long conversation can be slow. */
        private const val CONFIRM_TIME = 15_000L

        /** How long a question waits on the board before it goes back to its pane. Claude Code ends a hook after ten minutes. */
        internal const val QUESTION_SECONDS = 9 * 60L

        /** In milliseconds. The page of the board says how long it is. */
        private const val AWAY_TIME = 2 * 60_000L

        /** What a saved session has asked while the user was away, or null. */
        internal fun SessionState.toQuestion(): JsonObject? = try {
            setAside?.let { JsonParser.parseString(it) as? JsonObject }
        } catch (_: JsonParseException) {
            null
        }

        /** What a saved worker session reported, or null. */
        internal fun SessionState.toReport(): SessionReport? {
            val outcome = Outcome.entries.find { it.name == outcome } ?: return null
            return SessionReport(outcome, reportSummary.orEmpty(), reportedAt, Slides.of(reportSlides), reportPullRequest)
        }

        /**
         * Claude Code sets the terminal title to "<status glyph> <conversation title>", e.g. "✳ Fix login bug"
         * (the glyph animates while it works). Its generic start title is "✳ Claude Code". Shell titles have no glyph.
         */
        fun conversationTitle(terminalTitle: String?): String? {
            val topic = CLAUDE_TITLE.matchEntire(terminalTitle?.trim() ?: return null)?.groupValues?.get(2)?.trim()
            return topic?.takeIf { it.isNotEmpty() && it != "Claude Code" }
        }

        /** The leading status glyph of Claude Code's title ("✳" when idle, a spinner frame while working), or null for a shell title. */
        fun titleGlyph(terminalTitle: String?): String? =
            CLAUDE_TITLE.matchEntire(terminalTitle?.trim() ?: return null)?.groupValues?.get(1)

        fun getInstance(project: Project): ClaudeSessionManager = project.service()
    }
}
