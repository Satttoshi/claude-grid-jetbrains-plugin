package dev.claudegrid.board

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.state.ClaudeGridState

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

    private fun changed() = project.messageBus.syncPublisher(ClaudeGridListener.TOPIC).boardChanged()

    companion object {
        fun getInstance(project: Project): BoardManager = project.service()
    }
}
