package dev.claudegrid.state

import com.intellij.ide.SaveAndSyncHandler
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

enum class LayoutMode { COLUMNS, ROWS, GRID }

/** What happens once the user accepts a task of the board. */
enum class OnAccept {
    /** It goes to the archive, and that is all. */
    ARCHIVE,

    /** Its agent commits its changes. */
    COMMIT,

    /** Agents work in a worktree of their own and open a pull request, which is merged then. */
    MERGE,

    /** Its agent gets a prompt of the user. */
    OWN,
}

class SessionState : BaseState() {
    var id by string()
    var name by string()
    var workDir by string()
    /** True until the user renames the session; then Claude's title no longer overrides the name. */
    var autoName by property(true)
    /**
     * The conversation the pane was last in, reported by Claude's SessionStart hook (see ConversationTracker).
     * Differs from [id] after `/resume`, Claude's picker or `/clear`. Null in state written before 0.3.1.
     */
    var conversationId by string()
    /**
     * The conversation is unknown (Claude's picker was used and no hook reported the result yet), so resuming shows
     * the picker again. Only read when [conversationId] is null; kept for state written before 0.3.1.
     */
    var pickOnResume by property(false)
    /** Only for open sessions: shown in the dock instead of the grid; restored lazily (not started) after a restart. */
    var minimized by property(false)
    /** The user marked the session as done (resolved); kept when it is closed and reopened. */
    var done by property(false)
    /** The user starred the session; kept when it is closed and reopened. */
    var favorite by property(false)
    /** Only for sessions started or reopened through the grid API: who did it, how, and what they reported. */
    var owner by string()
    var model by string()
    var permissionMode by string()
    var outcome by string()
    var reportSummary by string()
    var reportedAt by property(0L)
    /** What it has shown with that, see [dev.claudegrid.session.Slides.toJson]. */
    var reportSlides by string()
    /** The web address of the pull request with its work. */
    var reportPullRequest by string()
    /** What it has asked while the user was away, as JSON, see [dev.claudegrid.session.ClaudeSession.setAside]. */
    var setAside by string()
    /** The last message it was given, if Claude has not confirmed it, see [dev.claudegrid.session.ClaudeSession.delivery]. */
    var undelivered by string()
    /**
     * Only for open sessions that were started for a task: it is active right now, and its prompt was not accepted yet. If that
     * is what was saved last, the IDE was closed in the middle of it.
     */
    var atWork by property(false)
    var awaitingPrompt by property(false)
    /** Only for recently closed sessions: when it was closed and at which grid position (to reopen it there). */
    var closedAt by property(0L)
    var position by property(-1)
}

class GridState : BaseState() {
    var sessions by list<SessionState>()
    /** Most recent first, capped at [ClaudeGridState.MAX_CLOSED]. */
    var closed by list<SessionState>()
    var layout by enum(LayoutMode.GRID)
    /** Splitter proportions, keyed by "<layout>:<session count>:<splitter path>". */
    var proportions by map<String, Float>()
    var claudeCommand by string("claude")
    /** The user lets Claude in the panes and connected tools use the grid API. */
    var agentControl by property(false)
    /** How many sessions started through the grid API may be active at once, if the caller asks for parallel work. */
    var maxParallel by property(ClaudeGridState.DEFAULT_MAX_PARALLEL)
    /** The user has switched on the board (package board) for this project. */
    var board by property(false)
    var boardShown by property(true)
    /** When it is shown, the board has the whole tool window instead of the place beside the panes. */
    var boardAlone by property(false)
    /** Approved tasks start by themselves. */
    var boardAuto by property(false)
    /** In unscaled pixels. */
    var boardWidth by property(ClaudeGridState.DEFAULT_BOARD_WIDTH)
    /** The key of the task that is open on the board. */
    var boardOpen by string()
    /** What was typed on the board but not sent yet, by the name of the field. */
    var boardDrafts by map<String, String>()
    /** What the board remembers about tasks, the newest last. Only here an approval counts. */
    var boardTasks by list<BoardTaskState>()
    /** The numbers of the approved tasks in the order the user wants, see [dev.claudegrid.board.BoardQueue]. */
    var boardQueue by list<String>()
    /** Which tasks depend on each other, as Claude has found out. */
    var boardLinks by list<BoardLinkState>()
    /** Claude looks for that whenever a task is approved. */
    var boardLinking by property(true)
    /** What happens once the user accepts a task. */
    var boardOnAccept by enum(OnAccept.ARCHIVE)
    /** What the agent gets then with [OnAccept.OWN]. */
    var boardOnAcceptPrompt by string()
    /** The buttons the user has made for finished tasks. */
    var boardButtons by list<BoardButtonState>()
}

/** What the board knows about a task on this computer only, so that nothing in the project's files can stand for it. */
class BoardTaskState : BaseState() {
    /** The number of the task in the list. */
    var key by string()
    /** The fingerprint of the text the user has approved. */
    var approved by string()
    /**
     * The session that works or has worked on it, with the fingerprint of the text it was given. That one stays when the task
     * is put back: auto mode starts each approval only once.
     */
    var session by string()
    var started by string()
    /** The user has stopped that session while it was at work. */
    var stopped by property(false)
    /** When it was started or sent back the last time. */
    var since by property(0L)
    /** When the report was made that is noted in the list. */
    var noted by property(0L)
    /** What the user has sent back and no agent has for sure. One gets it once they start the task, or from auto mode, the oldest first. */
    var message by string()
    var messageAt by property(0L)
    /** The message was given to the session. It is kept until Claude has confirmed that. */
    var sending by property(false)
    /** The user has accepted it, and this is what its agent does before it goes to the archive. */
    var accepted by enum<OnAccept>()
    /** The fingerprint of the text that Claude has compared with the other tasks since it was approved. */
    var compared by string()
    /** The highest number of a picture in what the user has written to its agents, so that the next one gets another. */
    var pictures by property(0)
    /** When it went to the archive, or 0 while it is on the board. The rest is kept, so that the user can bring it back. */
    var archivedAt by property(0L)
}

/**
 * [task] should wait for [other], or if they are [apart], only not be worked on at the same time. Both are numbers. It counts
 * as long as both texts are the ones that were compared.
 */
class BoardLinkState : BaseState() {
    var task by string()
    var taskText by string()
    var other by string()
    var otherText by string()
    var apart by property(false)
    var why by string()
    /** The user does not want it. It is kept, so that it is not found again. */
    var removed by property(false)
}

/** A button of the board that sends [prompt] to the agent of a finished task. */
class BoardButtonState : BaseState() {
    var id by string()
    var name by string()
    var prompt by string()
}

/** Per-project, stored in the workspace file (not shared via VCS). */
@Service(Service.Level.PROJECT)
@State(name = "ClaudeGrid", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ClaudeGridState : SimplePersistentStateComponent<GridState>(GridState()) {
    companion object {
        /** Entries are tiny (a few ids and strings), so the history is kept generously. */
        const val MAX_CLOSED = 1000

        /** The resume dropdown lists only the newest ones; "All Closed Sessions" shows the rest. */
        const val MAX_CLOSED_IN_MENU = 20

        const val DEFAULT_MAX_PARALLEL = 3

        const val DEFAULT_BOARD_WIDTH = 400

        /** The highest limit the menu offers for parallel agent sessions. */
        const val MAX_PARALLEL = 8

        fun getInstance(project: Project): ClaudeGridState = project.service()

        /**
         * The IDE saves by itself only when the user pauses or goes elsewhere. What agents do while nobody is there has to
         * survive a crash as well.
         */
        fun saveSoon(project: Project) = SaveAndSyncHandler.getInstance().scheduleProjectSave(project)
    }
}
