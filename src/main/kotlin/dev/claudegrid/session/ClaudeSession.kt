package dev.claudegrid.session

import com.google.gson.JsonObject
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import dev.claudegrid.compat.EmbeddedTerminal
import java.util.concurrent.CompletableFuture

/** A hook of Claude that waits together with the user: its pane asks whether [tool] may be used with [input]. */
internal class HeldRequest(val tool: String?, val input: JsonObject?, val answer: CompletableFuture<JsonObject?>)

/**
 * One Claude Code session: a shell in [workDir] running `claude`.
 * [id] identifies the pane (stable for its whole life, exported as `CLAUDE_GRID_SESSION`). [conversationId] is the
 * Claude conversation it shows; a new pane starts one with `--session-id <id>`, but it changes when the user resumes
 * another conversation inside the pane or runs `/clear` (tracked via [ConversationTracker]).
 *
 * A session restored as minimized after an IDE restart is *dormant*: it has no [terminal] until it is first restored,
 * so no process runs for a conversation nobody is looking at.
 */
class ClaudeSession(
    val id: String,
    name: String,
    val workDir: String,
    conversationId: String?,
) : Disposable {
    /** Null while unknown (started via Claude's picker and not reported yet): resuming then shows the picker again. */
    var conversationId: String? = conversationId
        internal set

    var name: String = name
        internal set

    /** Follow the conversation title Claude Code reports, until the user picks a name. */
    var autoName: Boolean = true
        internal set

    /**
     * The title of the conversation this pane left (via `/clear` or `/resume`). Claude may keep reporting it for a
     * moment after the switch; it is ignored until Claude reports a different title.
     */
    internal var outdatedTitle: String? = null

    /** Hidden from the grid and shown as a chip in the dock; the process (if started) keeps running. */
    var minimized: Boolean = false
        internal set

    /** Claude is working (its title glyph is a spinner frame rather than the idle "✳"). */
    var busy: Boolean = false
        internal set

    /**
     * Started as a new conversation in this pane object and Claude has not been seen working since: tells an unused
     * pane from a used one while its claude has not reported a transcript yet.
     */
    internal var pristine: Boolean = false

    /** Claude finished while the session was minimized; cleared when it is restored. */
    var needsAttention: Boolean = false
        internal set

    /** Marked by the user as resolved; purely a visual marker (a check in the pane header and on the dock chip). */
    var done: Boolean = false
        internal set

    /** Starred by the user to stand out among the other sessions; purely a visual marker, like [done]. */
    var favorite: Boolean = false
        internal set

    /** Who created or last reopened this session for a task (a pane id, [EXTERNAL_OWNER] or [BOARD_OWNER]); null if only the user did. */
    var owner: String? = null
        internal set

    /** Started or reopened to work on one task and report back. */
    val isWorker: Boolean get() = owner != null

    /** Launch options of a worker, kept so a reload or restart starts it the same way. */
    internal var model: String? = null
    internal var permissionMode: String? = null

    /** Started or resumed with a prompt that Claude has not accepted yet: an idle title does not mean it is finished. */
    internal var awaitingPrompt: Boolean = false

    /** The message it was given last, until Claude has confirmed it. */
    internal var delivery: Delivery? = null

    /** Its claude has called a hook, so it can confirm a message as well. */
    internal var hasHooks: Boolean = false

    /** Claude ended its turn but background tasks will wake it up again. */
    internal var inBackground: Boolean = false

    var status: SessionStatus = SessionStatus.DORMANT
        private set

    /** Epoch millis of the last [status] change. */
    var statusSince: Long = System.currentTimeMillis()
        private set

    /** What the status is about: the tool that waits for permission, the API error, ... */
    var statusDetail: String? = null
        private set

    /** What Claude's question tool was called with, while it waits for the answer. */
    var question: JsonObject? = null
        internal set

    /** What Claude wants to be allowed to do, in one sentence, while it waits for that. */
    var permission: String? = null
        internal set

    /** Claude's hook, which waits for the answer to [question]. Meanwhile the pane shows no question. */
    internal var heldQuestion: CompletableFuture<JsonObject?>? = null

    /** What the pane asks the user while auto mode is on. Claude's hooks wait as well, see [ClaudeSessionManager.takeRequest]. */
    internal val heldRequests = mutableListOf<HeldRequest>()

    /** The user has gone to the pane to answer there, so nobody else decides about it. */
    internal var userAnswers: Boolean = false

    /** Epoch millis of when the user was last seen answering. */
    internal var attendedAt: Long = 0

    /** What Claude has asked while the user was away. It was told to go on without an answer, or to report that it cannot. */
    var setAside: JsonObject? = null
        internal set

    /** Claude's final message of the last finished turn. */
    var lastMessage: String? = null
        internal set

    /** The worker's own verdict on its task; null until it reported. */
    var report: SessionReport? = null
        internal set

    internal fun updateStatus(status: SessionStatus, detail: String?): Boolean {
        if (status == this.status && detail == statusDetail) return false
        if (status != this.status) statusSince = System.currentTimeMillis()
        if (status != SessionStatus.NEEDS_INPUT) {
            question = null
            permission = null
            userAnswers = false
        }
        this.status = status
        statusDetail = detail
        return true
    }

    var terminal: EmbeddedTerminal? = null
        private set

    val isDormant: Boolean get() = terminal == null

    /** The terminal of a started session; visible sessions are always started. */
    val requireTerminal: EmbeddedTerminal get() = checkNotNull(terminal) { "Session $id has not been started" }

    internal fun attach(terminal: EmbeddedTerminal) {
        check(this.terminal == null) { "Session $id already started" }
        this.terminal = terminal
        Disposer.register(this, terminal)
    }

    override fun dispose() {
        heldQuestion?.complete(null)
        heldRequests.toList().forEach { it.answer.complete(null) }
    }
}
