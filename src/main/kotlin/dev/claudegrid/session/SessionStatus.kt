package dev.claudegrid.session

/**
 * What a session's `claude` is doing, for callers of the grid API (see `dev.claudegrid.api`). Learned from Claude's
 * hooks, with the terminal title as a fallback. [settled] means that nothing happens until somebody acts on it.
 */
enum class SessionStatus(val settled: Boolean) {
    /** Minimized across an IDE restart and not started since. */
    DORMANT(true),

    /** The shell or claude is starting; stays here if claude shows its trust or login dialog. */
    STARTING(false),
    WORKING(false),

    /** Claude shows a permission prompt or a question in its pane. */
    NEEDS_INPUT(true),
    IDLE(true),

    /** The turn ended with an API error, e.g. a rate limit. */
    ERROR(true),

    /** Claude quit; only the shell is left in the pane. */
    EXITED(true);

    /** Counts for the limit the user has set: it works, or goes on as soon as it is answered. */
    val active: Boolean get() = this == STARTING || this == WORKING || this == NEEDS_INPUT
}

enum class Outcome { DONE, BLOCKED, FAILED }

/**
 * What a worker session said about its task when it finished. [pullRequest] is the web address of the one with its work, if
 * there is one. Only agents of the board have [slides].
 */
class SessionReport(val outcome: Outcome, val summary: String, val at: Long, val slides: Slides? = null, val pullRequest: String? = null)

/** A session to be started for a task. [owner] is the pane id of the caller, or [EXTERNAL_OWNER], or [BOARD_OWNER]. */
class WorkerSpec(
    val owner: String,
    val title: String,
    val prompt: String,
    val model: String? = null,
    val permissionMode: String? = null,
)

/** Owner of the sessions created by a tool outside the grid. */
const val EXTERNAL_OWNER = "external"

/** Owner of the sessions that work on a task of the board. No caller of the grid API may touch them. */
const val BOARD_OWNER = "board"
