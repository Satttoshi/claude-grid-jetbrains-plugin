package dev.claudegrid.api

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import dev.claudegrid.board.PullRequests
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.ClaudeSessionManager.Companion.toReport
import dev.claudegrid.session.ClaudeSessionManager.NoReopen
import dev.claudegrid.session.BOARD_OWNER
import dev.claudegrid.session.ConversationTracker
import dev.claudegrid.session.EXTERNAL_OWNER
import dev.claudegrid.session.ExhibitKind
import dev.claudegrid.session.Outcome
import dev.claudegrid.session.SessionReport
import dev.claudegrid.session.SessionStatus
import dev.claudegrid.session.SlideFiles
import dev.claudegrid.session.SlideProblem
import dev.claudegrid.session.Slides
import dev.claudegrid.session.WorkerSpec
import dev.claudegrid.state.SessionState
import dev.claudegrid.ui.ClaudeGridToolWindowFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** A tool of the grid's MCP server. [inputSchema] is JSON Schema. */
internal class GridTool(
    val name: String,
    description: String,
    inputSchema: String,
    /** Offered without a tool search; for the one tool an agent must not miss. */
    alwaysLoad: Boolean = false,
    val run: (Caller, JsonObject) -> CompletableFuture<JsonObject>,
) {
    val definition: JsonObject = json {
        addProperty("name", name)
        addProperty("description", description)
        add("inputSchema", JsonParser.parseString(inputSchema))
        if (alwaysLoad) add("_meta", json { addProperty("anthropic/alwaysLoad", true) })
    }
}

/**
 * The tools agents and external controllers use to run sessions in the grid: a *controller* starts worker sessions and
 * watches them, a *worker* reports its result. Workers cannot start sessions themselves. Lives on the EDT.
 */
@Service(Service.Level.PROJECT)
internal class GridApi(private val project: Project) : Disposable {
    val mcp = McpServer(this)
    private val manager get() = ClaudeSessionManager.getInstance(project)

    /**
     * Counts changes of any session and of the parallel limit, so a watcher can ask for what it has not seen. Starts
     * differently in every IDE run.
     */
    private var revision = System.currentTimeMillis()

    private class Waiter(val isDone: () -> Boolean, val answer: (timedOut: Boolean) -> JsonObject) {
        val result = CompletableFuture<JsonObject>()
    }

    private val waiters = mutableListOf<Waiter>()

    init {
        project.messageBus.connect(this).subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun structureChanged() = changed()
            override fun sessionUpdated(session: ClaudeSession) = changed()
            override fun maxParallelChanged() = changed()
            override fun agentControlChanged() {
                if (!manager.agentControl) stopWaiting()
            }
        })
    }

    private fun changed() {
        revision++
        val done = waiters.filter { it.isDone() }
        waiters.removeAll(done)
        done.forEach { it.result.complete(it.answer(false)) }
    }

    private fun stopWaiting() {
        val all = waiters.toList()
        waiters.clear()
        all.forEach { it.result.complete(it.answer(true)) }
    }

    private fun waitUntil(arguments: JsonObject, isDone: () -> Boolean, answer: (Boolean) -> JsonObject): CompletableFuture<JsonObject> {
        if (isDone()) return CompletableFuture.completedFuture(answer(false))
        val seconds = arguments.get("timeoutSeconds")?.let { value ->
            value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: throw ToolException("timeoutSeconds must be a number")
        } ?: DEFAULT_WAIT_SECONDS
        val waiter = Waiter(isDone, answer).also { waiters += it }
        AppExecutorUtil.getAppScheduledExecutorService().schedule({
            ApplicationManager.getApplication().invokeLater({
                if (waiters.remove(waiter)) waiter.result.complete(answer(true))
            }, ModalityState.any(), project.disposed)
        }, seconds.coerceIn(0, MAX_WAIT_SECONDS), TimeUnit.SECONDS)
        return waiter.result
    }

    // --- Who may do what ---

    private fun session(caller: Caller): ClaudeSession? = (caller as? Caller.Pane)?.let { pane -> manager.sessions.find { it.id == pane.id } }

    private fun isWorker(caller: Caller) = session(caller)?.isWorker == true

    fun toolsFor(caller: Caller): List<GridTool> = if (isWorker(caller)) workerTools else controllerTools

    fun instructionsFor(caller: Caller): String = when {
        isWorker(caller) -> WORKER_INSTRUCTIONS
        manager.agentControl -> CONTROLLER_INSTRUCTIONS
        else -> SWITCHED_OFF
    }

    /** Refuses controllers while the user has agent control switched off; a running worker may still report. */
    fun checkAllowed(caller: Caller) {
        if (!manager.agentControl && !isWorker(caller)) throw ToolException(SWITCHED_OFF)
    }

    /** A pane controls only the sessions it started; the external controller those of every caller, never the user's own or the board's. */
    private fun controlled(caller: Caller, arguments: JsonObject): ClaudeSession {
        val id = required(arguments, "id")
        val session = manager.sessions.find { it.id == id } ?: throw ToolException(
            if (manager.closedSessions.any { it.id == id }) "This session is closed; $REOPEN_SESSION opens it again" else "No open session has the id $id"
        )
        val allowed = when (caller) {
            is Caller.Pane -> session.owner == caller.id
            Caller.External -> session.isWorker && session.owner != BOARD_OWNER
        }
        if (!allowed) throw ToolException("\"${session.name}\" was not started by you, so you can only read its status")
        return session
    }

    // --- Tools ---

    private val controllerTools = listOf(
        GridTool(
            CREATE_SESSION,
            "Open a new Claude Code session in the user's grid (their IDE) and give it a task. It starts working at once, in " +
                "the project's root directory. Refused while another session started this way is active, because they share the " +
                "working copy, unless you set parallel. Returns the session; pass its id to $WAIT_FOR_SESSIONS to get the result.",
            """{"type":"object","properties":{
                "title":{"type":"string","description":"Short name shown on the session's pane"},
                "prompt":{"type":"string","description":"The complete task. The session knows nothing about this conversation, so include all context, the acceptance criteria and how to verify the result."},
                "model":{"type":"string","description":"Model alias or id, e.g. sonnet. Default: the user's default."},
                "permissionMode":{"type":"string","enum":["default","acceptEdits","plan","auto"],"description":"How the session asks for permissions. Default: the user's default."},
                "parallel":{"type":"boolean","description":"$PARALLEL_ARGUMENT"}
                },"required":["title","prompt"]}""",
        ) { caller, arguments -> createSession(caller, arguments) },
        GridTool(
            LIST_SESSIONS,
            "List all sessions in the grid with their status. $PARALLEL_HELP $STATUS_HELP",
            """{"type":"object","properties":{}}""",
        ) { _, _ -> CompletableFuture.completedFuture(overview(false)) },
        GridTool(
            GET_SESSION,
            "Get one session including its report and Claude's last message. Also finds recently closed sessions. $STATUS_HELP",
            """{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}""",
        ) { _, arguments -> CompletableFuture.completedFuture(describe(required(arguments, "id"))) },
        GridTool(
            LIST_CLOSED_SESSIONS,
            "Find closed sessions of this project, most recent first, including those the user started. Returns how many match " +
                "(total) and for each its id, name, when it was closed (statusSince) and the start of its report, if it has one; " +
                "$GET_SESSION returns the whole report. Continue one with $REOPEN_SESSION.",
            """{"type":"object","properties":{
                "query":{"type":"string","description":"Only sessions whose name or report contains all of these words"},
                "limit":{"type":"integer","minimum":1,"maximum":$MAX_CLOSED_LIMIT,"description":"Default $DEFAULT_CLOSED_LIMIT"}
                }}""",
        ) { _, arguments -> CompletableFuture.completedFuture(listClosed(arguments)) },
        GridTool(
            WAIT_FOR_SESSIONS,
            "Wait until at least one of the given sessions is settled: finished, needs input, failed or was closed. Returns all " +
                "given sessions with their reports and last messages, and timedOut=true if none settled in time. Prefer this to " +
                "polling. $STATUS_HELP",
            """{"type":"object","properties":{
                "ids":{"type":"array","items":{"type":"string"},"minItems":1},
                "returnOnNeedsInput":{"type":"boolean","description":"Default true. Set it to false to go on waiting after you told the user that a session needs their input."},
                "timeoutSeconds":{"type":"integer","minimum":0,"maximum":$MAX_WAIT_SECONDS,"description":"Default $DEFAULT_WAIT_SECONDS"}
                },"required":["ids"]}""",
        ) { _, arguments -> waitForSessions(arguments) },
        GridTool(
            WATCH_SESSIONS,
            "For dashboards: wait until any session or the parallel limit changed since the given revision, then return the same as " +
                "$LIST_SESSIONS. Call it in a loop with the revision of the previous answer.",
            """{"type":"object","properties":{
                "since":{"type":"integer","description":"The revision of the previous answer; leave it out to get the current state at once"},
                "timeoutSeconds":{"type":"integer","minimum":0,"maximum":$MAX_WAIT_SECONDS,"description":"Default $DEFAULT_WAIT_SECONDS"}
                }}""",
        ) { _, arguments ->
            val since = arguments.get("since")?.let { value ->
                value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong ?: throw ToolException("since must be a number")
            }
            waitUntil(arguments, { since != revision }, ::overview)
        },
        GridTool(
            SEND_MESSAGE,
            "Send a follow-up prompt to a session you started. Only works while it is idle or stopped with an error; it then " +
                "has to report again. The answer comes before Claude has confirmed the message, so look at messageState once the " +
                "session has settled ($WAIT_FOR_SESSIONS).",
            """{"type":"object","properties":{"id":{"type":"string"},"message":{"type":"string"}},"required":["id","message"]}""",
        ) { caller, arguments -> CompletableFuture.completedFuture(sendMessage(caller, arguments)) },
        GridTool(
            REOPEN_SESSION,
            "Reopen a closed session, also one the user started, and give it a new prompt. It resumes its old conversation, so it " +
                "still knows what it did, and starts working at once. From then on it counts as started by you: it reports to you " +
                "and you can message and close it. Use it to continue earlier work; for an unrelated task use $CREATE_SESSION. " +
                "Refused while another session started by an agent is active, unless you set parallel. Returns the session; pass " +
                "its id to $WAIT_FOR_SESSIONS to get the result.",
            """{"type":"object","properties":{
                "id":{"type":"string","description":"The id of the closed session, see $LIST_CLOSED_SESSIONS"},
                "prompt":{"type":"string","description":"What to do now. The session remembers its own conversation but knows nothing about this one or what changed since it was closed, so include that context, the acceptance criteria and how to verify the result."},
                "parallel":{"type":"boolean","description":"$PARALLEL_ARGUMENT"}
                },"required":["id","prompt"]}""",
        ) { caller, arguments -> CompletableFuture.completedFuture(reopenSession(caller, arguments)) },
        GridTool(
            CLOSE_SESSION,
            "Close a session you started, even if it is still working. $REOPEN_SESSION or the user can open it again.",
            """{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}""",
        ) { caller, arguments ->
            val session = controlled(caller, arguments)
            manager.close(session, focusNext = false)
            CompletableFuture.completedFuture(describeOrClosed(session.id))
        },
    )

    private val workerTools = listOf(
        GridTool(
            REPORT_RESULT,
            "Report the result of your task to whoever started this session. Call it exactly once, as your last action.",
            """{"type":"object","properties":{
                "outcome":{"type":"string","enum":["done","blocked","failed"],"description":"done: finished and verified. blocked: you need a decision, access or information. failed: you tried and it does not work."},
                "summary":{"type":"string","description":"What you changed and how you verified it, or what is missing. The reader has not seen your work."},
                "pullRequest":{"type":"string","description":"The web address of the pull request with your work, if there is one. The task on the task board links to it."},
                "slides":{"type":"array","maxItems":${SlideFiles.MAX_SLIDES},"description":"Only for a task of the task board: a presentation of the result, one thing per slide, that the user goes through before accepting it.","items":{"type":"object","properties":{
                    "title":{"type":"string","description":"What this slide shows, as a short statement"},
                    "text":{"type":"string","description":"At most a few short sentences. Bold, `code` and web links are shown as such, other Markdown is not."},
                    "show":{"type":"array","maxItems":${SlideFiles.MAX_EXHIBITS},"description":"Files to look at or listen to. They are copied, so they may be temporary.","items":{"type":"object","properties":{
                        "file":{"type":"string","description":"Absolute path. $SLIDE_FILES"},
                        "before":{"type":"string","description":"The same as it was before your change. The user can then compare both; pictures best have the same size and view."},
                        "caption":{"type":"string","description":"One line: what to look at or listen for"}
                        },"required":["file"]}}
                    },"required":["title"]}}
                },"required":["outcome","summary"]}""",
            alwaysLoad = true,
        ) { caller, arguments ->
            val outcome = required(arguments, "outcome").let { value ->
                Outcome.entries.find { it.name.lowercase() == value } ?: throw ToolException("outcome must be done, blocked or failed")
            }
            val summary = required(arguments, "summary")
            val session = session(caller) ?: throw ToolException("This session is gone")
            val pullRequest = arguments.string("pullRequest")?.trim()?.ifEmpty { null }
            if (pullRequest != null && !PullRequests.isAddress(pullRequest)) {
                throw ToolException("Nothing was reported yet. pullRequest must be the whole web address of the pull request, starting with https://. Leave it out if there is none")
            }
            val slides = arguments.get("slides")?.takeUnless { it.isJsonNull || it.isJsonArray && it.asJsonArray.isEmpty }
            if (slides == null) {
                manager.report(session, outcome, summary, pullRequest = pullRequest)
                return@GridTool CompletableFuture.completedFuture(json { addProperty("reported", true) })
            }
            if (session.owner != BOARD_OWNER) {
                throw ToolException("Only a task of the task board can have slides. Report again without them and say in the summary what they show")
            }
            takeSlides(session, slides).thenApply {
                manager.report(session, outcome, summary, it, pullRequest)
                json { addProperty("reported", true) }
            }
        },
        GridTool(
            GET_TASK,
            "Get the task this session was started for.",
            """{"type":"object","properties":{}}""",
        ) { caller, _ ->
            val file = ConversationTracker.promptFile(session(caller)?.id ?: throw ToolException("This session is gone"))
            if (!Files.isRegularFile(file)) throw ToolException("The task is no longer known")
            CompletableFuture.completedFuture(json { addProperty("task", Files.readString(file)) })
        },
    )

    /** Copies the files of the slides, away from the EDT. Goes on there. */
    private fun takeSlides(session: ClaudeSession, wanted: JsonElement): CompletableFuture<Slides> {
        val taken = CompletableFuture<Slides>()
        ApplicationManager.getApplication().executeOnPooledThread {
            val slides = runCatching { SlideFiles.take(wanted, Path.of(session.workDir), SlideFiles.placeOf(project)) }
            ApplicationManager.getApplication().invokeLater({
                slides.fold(taken::complete) { failure ->
                    taken.completeExceptionally(when (failure) {
                        is SlideProblem -> ToolException("Nothing was reported yet. Put this right and report again:\n${failure.message}")
                        is IOException -> ToolException("Nothing was reported yet, because a file could not be copied: ${failure.message ?: failure.javaClass.simpleName}")
                        else -> failure
                    })
                }
            }, ModalityState.any(), project.disposed)
        }
        return taken
    }

    private fun createSession(caller: Caller, arguments: JsonObject): CompletableFuture<JsonObject> {
        val title = required(arguments, "title").replace(Regex("\\s+"), " ").trim().take(MAX_TITLE)
        val prompt = prompt(arguments)
        val model = arguments.string("model")
        if (model != null && !MODEL.matches(model)) throw ToolException("Not a model name: $model")
        val permissionMode = arguments.string("permissionMode")
        if (permissionMode != null && permissionMode !in PERMISSION_MODES) {
            throw ToolException("permissionMode must be one of ${PERMISSION_MODES.joinToString()}")
        }
        checkFree(arguments)
        ClaudeGridToolWindowFactory.reveal(project)
        return CompletableFuture.completedFuture(describe(manager.createWorker(WorkerSpec(owner(caller), title, prompt, model, permissionMode)), true))
    }

    private fun reopenSession(caller: Caller, arguments: JsonObject): JsonObject {
        val id = required(arguments, "id")
        val prompt = prompt(arguments)
        manager.restoreIfNeeded()
        manager.sessions.find { it.id == id }?.let { throw ToolException("\"${it.name}\" is not closed (${it.status.id})") }
        val closed = manager.closedSessions.find { it.id == id } ?: throw ToolException("No closed session has the id $id")
        when (manager.whyNotReopen(closed)) {
            NoReopen.UNKNOWN -> throw ToolException("It is not known which conversation \"${closed.name}\" was in, so only the user can reopen it")
            NoReopen.OPEN -> manager.openedInstead(closed)!!.let {
                throw ToolException("The conversation of \"${closed.name}\" is open in another session, \"${it.name}\" (${it.id})")
            }
            NoReopen.GONE -> throw ToolException("Claude has no conversation of \"${closed.name}\" to resume (it deletes old ones); use $CREATE_SESSION with the full context")
            null -> Unit
        }
        checkFree(arguments)
        ClaudeGridToolWindowFactory.reveal(project)
        return describe(manager.reopenAsWorker(id, owner(caller), prompt) ?: throw ToolException("\"${closed.name}\" cannot be reopened"), true)
    }

    private fun owner(caller: Caller) = (caller as? Caller.Pane)?.id ?: EXTERNAL_OWNER

    private fun prompt(arguments: JsonObject): String = required(arguments, "prompt").also {
        if (it.toByteArray().size > MAX_PROMPT_BYTES) throw ToolException("The prompt is too long; put the details into a file and refer to it")
    }

    /** Refuses to start a session next to an active one unless the caller asks for that, and beyond the user's limit. */
    private fun checkFree(arguments: JsonObject) {
        val parallel = boolean(arguments, "parallel") ?: false
        // Restored sessions count as well, so they have to be there first.
        manager.restoreIfNeeded()
        if (!parallel) manager.activeWorkers.firstOrNull()?.let {
            throw ToolException(
                "\"${it.name}\" (${it.id}) is still active (${it.status.id}). Only one task runs at a time: wait for it with " +
                    "$WAIT_FOR_SESSIONS, or close it."
            )
        }
        checkLimit()
    }

    /** Refuses to get one more session working than the user allows. */
    private fun checkLimit() {
        if (manager.freeWorkers > 0) return
        throw ToolException(
            "The user allows agents at most ${manager.maxParallel} active at once, and these are: " +
                manager.activeWorkers.joinToString { "\"${it.name}\" (${it.id}, ${it.status.id})" } +
                ". Wait for one with $WAIT_FOR_SESSIONS, or close one of yours."
        )
    }

    private fun sendMessage(caller: Caller, arguments: JsonObject): JsonObject {
        val session = controlled(caller, arguments)
        // An active session cannot take a message anyway, which is the better answer.
        if (!session.status.active) checkLimit()
        if (!manager.sendPrompt(session, required(arguments, "message"))) {
            val idle = session.status == SessionStatus.IDLE || session.status == SessionStatus.ERROR
            throw ToolException("\"${session.name}\" cannot take a message now (${session.status.id}); " +
                if (idle) "$CLOSE_SESSION and then $REOPEN_SESSION with the message as its prompt may work" else "it has to be idle")
        }
        // Its claude may have been started again for that, which makes it another object.
        return describe(session.id)
    }

    private fun waitForSessions(arguments: JsonObject): CompletableFuture<JsonObject> {
        val ids = arguments.get("ids")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.map { id -> id.takeIf { it.isJsonPrimitive }?.asString ?: throw ToolException("ids must be strings") }
        if (ids.isNullOrEmpty()) throw ToolException("ids is required")
        val returnOnNeedsInput = boolean(arguments, "returnOnNeedsInput") ?: true
        manager.restoreIfNeeded()
        ids.forEach(::describe) // fails for unknown ids
        fun isSettled(id: String): Boolean {
            // No longer among the open sessions: closed.
            val status = manager.sessions.find { it.id == id }?.status ?: return true
            return status.settled && (returnOnNeedsInput || status != SessionStatus.NEEDS_INPUT)
        }
        return waitUntil(
            arguments,
            isDone = { ids.any(::isSettled) },
            answer = { timedOut ->
                json {
                    addProperty("timedOut", timedOut)
                    add("sessions", JsonArray().apply { ids.forEach { add(describeOrClosed(it)) } })
                }
            },
        )
    }

    // --- What callers see ---

    private fun overview(timedOut: Boolean): JsonObject {
        manager.restoreIfNeeded()
        return json {
            addProperty("revision", revision)
            addProperty("timedOut", timedOut)
            add("parallel", json {
                addProperty("limit", manager.maxParallel)
                addProperty("active", manager.activeWorkers.size)
                addProperty("free", manager.freeWorkers)
            })
            add("sessions", JsonArray().apply { manager.sessions.forEach { add(describe(it, false)) } })
        }
    }

    private fun listClosed(arguments: JsonObject): JsonObject {
        val words = arguments.string("query").orEmpty().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val limit = arguments.get("limit")?.let { value ->
            value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: throw ToolException("limit must be a number")
        } ?: DEFAULT_CLOSED_LIMIT
        manager.restoreIfNeeded()
        val found = manager.closedSessions.filter { s ->
            words.all { s.name.orEmpty().contains(it, ignoreCase = true) || s.reportSummary.orEmpty().contains(it, ignoreCase = true) }
        }
        return json {
            addProperty("total", found.size)
            add("sessions", JsonArray().apply {
                found.take(limit.coerceIn(1, MAX_CLOSED_LIMIT)).forEach { add(describeClosed(it, MAX_LISTED_SUMMARY)) }
            })
        }
    }

    private fun describe(id: String): JsonObject {
        manager.restoreIfNeeded()
        manager.sessions.find { it.id == id }?.let { return describe(it, true) }
        return describeClosed(manager.closedSessions.find { it.id == id } ?: throw ToolException("No session has the id $id"))
    }

    /** For a session that was known before: closing one that was never used leaves no trace of it. */
    private fun describeOrClosed(id: String): JsonObject = try {
        describe(id)
    } catch (_: ToolException) {
        json {
            addProperty("id", id)
            addProperty("status", "closed")
            addProperty("settled", true)
        }
    }

    private fun describe(session: ClaudeSession, full: Boolean) = json {
        addProperty("id", session.id)
        addProperty("name", session.name)
        addProperty("status", session.status.id)
        session.statusDetail?.let { addProperty("statusDetail", it) }
        addProperty("statusSince", Instant.ofEpochMilli(session.statusSince).toString())
        addProperty("settled", session.status.settled)
        addProperty("startedBy", session.owner ?: "user")
        addProperty("minimized", session.minimized)
        addProperty("markedDone", session.done)
        val delivery = session.delivery
        if (delivery != null) addProperty("messageState", if (delivery.pending) "sending" else NOT_DELIVERED)
        if (full && delivery?.pending == false) addProperty("undeliveredMessage", delivery.text.take(MAX_MESSAGE))
        // As long as a message is on its way, nobody should take the report on the last one for the answer.
        session.report?.takeIf { delivery?.pending != true }?.let { add("report", describe(it)) }
        if (full) session.lastMessage?.let { addProperty("lastMessage", it.take(MAX_MESSAGE)) }
    }

    private fun describeClosed(session: SessionState, maxSummary: Int = Int.MAX_VALUE) = json {
        addProperty("id", session.id)
        addProperty("name", session.name)
        addProperty("status", "closed")
        addProperty("statusSince", Instant.ofEpochMilli(session.closedAt).toString())
        addProperty("settled", true)
        addProperty("startedBy", session.owner ?: "user")
        addProperty("markedDone", session.done)
        session.undelivered?.let {
            addProperty("messageState", NOT_DELIVERED)
            addProperty("undeliveredMessage", it.take(minOf(maxSummary, MAX_MESSAGE)))
        }
        session.toReport()?.let { add("report", describe(it, maxSummary)) }
    }

    private fun describe(report: SessionReport, maxSummary: Int = Int.MAX_VALUE) = json {
        addProperty("outcome", report.outcome.name.lowercase())
        addProperty("summary", if (report.summary.length > maxSummary) report.summary.take(maxSummary) + "…" else report.summary)
        report.pullRequest?.let { addProperty("pullRequest", it) }
        addProperty("at", Instant.ofEpochMilli(report.at).toString())
    }

    private fun required(arguments: JsonObject, name: String): String =
        arguments.string(name)?.takeIf { it.isNotBlank() } ?: throw ToolException("$name is required")

    private fun boolean(arguments: JsonObject, name: String): Boolean? = arguments.get(name)?.let { value ->
        value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: throw ToolException("$name must be a boolean")
    }

    override fun dispose() = Unit

    companion object {
        const val CREATE_SESSION = "create_session"
        const val LIST_SESSIONS = "list_sessions"
        const val GET_SESSION = "get_session"
        const val LIST_CLOSED_SESSIONS = "list_closed_sessions"
        const val REOPEN_SESSION = "reopen_session"
        const val WAIT_FOR_SESSIONS = "wait_for_sessions"
        const val WATCH_SESSIONS = "watch_sessions"
        const val SEND_MESSAGE = "send_message"
        const val CLOSE_SESSION = "close_session"
        const val REPORT_RESULT = "report_result"
        const val GET_TASK = "get_task"

        val HARMLESS_TOOLS = listOf(LIST_SESSIONS, GET_SESSION, LIST_CLOSED_SESSIONS, WAIT_FOR_SESSIONS, WATCH_SESSIONS, REPORT_RESULT, GET_TASK)

        const val MAX_WAIT_SECONDS = 4 * 60 * 60L
        const val DEFAULT_WAIT_SECONDS = 30 * 60L
        private const val MAX_TITLE = 80
        private const val MAX_MESSAGE = 4000
        private const val NOT_DELIVERED = "not_delivered"
        private const val DEFAULT_CLOSED_LIMIT = 20
        private const val MAX_CLOSED_LIMIT = 100

        /** Up to [MAX_CLOSED_LIMIT] reports go into one answer, so each is only shown in part. */
        private const val MAX_LISTED_SUMMARY = 300

        /** Linux limits a single argument to 128 KB. */
        private const val MAX_PROMPT_BYTES = 100_000
        private val MODEL = Regex("[A-Za-z0-9][A-Za-z0-9._:/\\[\\]-]*")

        /** Not bypassPermissions: an agent must not be able to start one with more rights than the user would give it. */
        private val PERMISSION_MODES = listOf("default", "acceptEdits", "plan", "auto")

        private const val PARALLEL_ARGUMENT = "Default false. Set it to true to start the session next to active ones, up to the " +
            "limit the user set. Only for independent tasks that change different files: all sessions edit the same working copy."

        private const val PARALLEL_HELP = "parallel tells how many sessions started by agents or tools may be active at once " +
            "(limit; the user can change it at any time), how many are (active) and how many more could start (free)."

        private val SLIDE_FILES = ExhibitKind.entries.joinToString("; ") { "a ${it.name.lowercase()}: ${it.endings.joinToString()}" }
            .replaceFirstChar(Char::uppercase)

        private const val STATUS_HELP = "Status: starting (for more than a minute: probably waiting at a trust or login dialog), " +
            "working, needs_input (the user has to answer in the pane), idle (turn finished; see report), error (API error, see " +
            "statusDetail), exited (claude quit), dormant (not started since the IDE restarted), closed. messageState is there " +
            "until Claude has confirmed the last message or prompt it was given later: sending, or $NOT_DELIVERED. Then the report " +
            "is still the one from before; send the message again."

        private const val CONTROLLER_INSTRUCTIONS = "Claude Grid shows several Claude Code sessions side by side in the user's " +
            "JetBrains IDE. With these tools you can hand tasks to new sessions there, e.g. to work through a task list, and follow " +
            "their status. One task at a time: $CREATE_SESSION, then $WAIT_FOR_SESSIONS with its id. When it settles, read its " +
            "report: outcome done, blocked or failed, with a summary. A session that is idle without a report stopped early; read " +
            "its lastMessage. Check the result yourself (diff, tests) before you mark a task as done, then start the next one. If a " +
            "session needs_input, only the user can answer in its pane: tell them, then call $WAIT_FOR_SESSIONS again with " +
            "returnOnNeedsInput=false. Use $SEND_MESSAGE for " +
            "corrections. To continue the work of a closed session, find it with $LIST_CLOSED_SESSIONS and pass its id and a new " +
            "prompt to $REOPEN_SESSION. Independent tasks that change different files can run side by side: pass parallel=true to " +
            "$CREATE_SESSION, up to the limit the user set (see parallel in $LIST_SESSIONS). $WAIT_FOR_SESSIONS returns when the " +
            "first one settles; call it again with the ids that are left. The diff then contains the work of all of them. If the " +
            "user keeps a task list in a file, you maintain that file, not the sessions."

        private const val SWITCHED_OFF = "Agent control is switched off in Claude Grid. Only the user can switch it on, with the " +
            "\"Let Agents Control the Grid\" button in the toolbar of the Claude Grid tool window."

        private const val WORKER_INSTRUCTIONS = "This session was started through Claude Grid to work on one task; whoever " +
            "started it waits for the result. When the task is finished, or you cannot go on without help, call $REPORT_RESULT " +
            "exactly once as your last action. Report done only for work you verified. Do not edit the task list the task came from. " +
            "Other sessions may be working in the same directory: do not revert, stage or commit changes you did not make."

        val SessionStatus.id: String get() = name.lowercase()

        fun getInstance(project: Project): GridApi = project.service()
    }
}
