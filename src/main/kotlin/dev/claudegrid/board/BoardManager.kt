package dev.claudegrid.board

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.state.BoardButtonState
import dev.claudegrid.state.ClaudeGridState
import dev.claudegrid.state.OnAccept

/**
 * A button of the user for finished tasks: it sends a prompt to the agent that has worked on the task. It is never read from
 * the project, so that no repository can bring one.
 */
data class OwnButton(val id: String, val name: String, val prompt: String)

/** The board of a project: whether there is one, and what it has to remember. Kept in the workspace file. */
@Service(Service.Level.PROJECT)
class BoardManager(private val project: Project) {
    private val state get() = ClaudeGridState.getInstance(project).state

    /** Off until the user switches it on. */
    var enabled: Boolean
        get() = state.board
        set(value) {
            if (state.board == value) return
            state.board = value
            changed()
        }

    /** Beside the panes. Where there is no room for both, the tool window decides which of them is in front. */
    var shown: Boolean
        get() = state.boardShown
        set(value) {
            if (state.boardShown == value) return
            state.boardShown = value
            changed()
        }

    /** When it is shown, it has the whole tool window instead of the place beside the panes. */
    var alone: Boolean
        get() = state.boardAlone
        set(value) {
            if (state.boardAlone == value) return
            state.boardAlone = value
            changed()
        }

    /** The user has chosen to see only the board. */
    val hidesPanes: Boolean get() = enabled && shown && alone

    /**
     * Auto mode: approved tasks start by themselves as soon as an agent is free. [BoardTasks] switches it, since something
     * may have to start then.
     */
    var auto: Boolean
        get() = state.boardAuto
        set(value) {
            state.boardAuto = value
        }

    /** Claude looks for tasks that depend on each other. [BoardTasks.setLinking] switches it, since the order may change then. */
    var linking: Boolean
        get() = state.boardLinking
        set(value) {
            state.boardLinking = value
        }

    /**
     * What happens once a task is accepted. Like [buttons] it is only kept here and never read from the project: its agent goes
     * on with it, and may merge or push something.
     */
    var onAccept: OnAccept
        get() = state.boardOnAccept
        set(value) {
            state.boardOnAccept = value
        }

    /** What the agent gets with [OnAccept.OWN]. It is kept while something else is chosen. */
    var onAcceptPrompt: String
        get() = state.boardOnAcceptPrompt.orEmpty()
        set(value) {
            state.boardOnAcceptPrompt = value
        }

    /** The user does not want anything to move. Known once the page has asked the system; until then nothing moves either. */
    var still = true

    /** Opens a web address in the user's browser. Replaced in tests. */
    internal var browse: (String) -> Unit = { BrowserUtil.browse(it) }

    /** In unscaled pixels. */
    var width: Int
        get() = state.boardWidth
        set(value) {
            state.boardWidth = value
        }

    /** The key of the open task. */
    var open: String?
        get() = state.boardOpen
        set(value) {
            state.boardOpen = value
        }

    /** What was typed but not sent yet, by the name of the field. */
    val drafts: Map<String, String> get() = state.boardDrafts

    fun saveDraft(field: String, text: String) {
        state.boardDrafts = HashMap(state.boardDrafts).also { if (text.isEmpty()) it.remove(field) else it[field] = text }
    }

    /** The user has changed the text of the task with this [key], but not saved it yet. */
    fun isEditing(key: String): Boolean = "edit $key" in drafts

    /** Throws away what was typed for the task with this [key]. */
    fun forgetDrafts(key: String) {
        state.boardDrafts = state.boardDrafts.filterKeysTo(HashMap()) { it.split(' ').getOrNull(1) != key }
    }

    var buttons: List<OwnButton>
        get() = state.boardButtons.mapNotNull { OwnButton(it.id ?: return@mapNotNull null, it.name.orEmpty(), it.prompt.orEmpty()) }
        set(value) {
            state.boardButtons = value.mapTo(mutableListOf()) { button ->
                BoardButtonState().apply { id = button.id; name = button.name; prompt = button.prompt }
            }
        }

    private fun Map<String, String>.filterKeysTo(target: HashMap<String, String>, keep: (String) -> Boolean) =
        filterTo(target) { keep(it.key) }

    private fun changed() = project.messageBus.syncPublisher(ClaudeGridListener.TOPIC).boardChanged()

    companion object {
        fun getInstance(project: Project): BoardManager = project.service()
    }
}
