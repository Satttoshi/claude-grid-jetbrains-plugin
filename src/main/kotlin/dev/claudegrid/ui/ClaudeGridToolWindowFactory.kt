package dev.claudegrid.ui

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.openapi.wm.impl.content.ToolWindowContentUi
import com.intellij.ui.content.ContentFactory
import dev.claudegrid.board.BoardManager

/** Hosts the grid in a sidebar tool window. The toolbar actions live in the tool window's title bar. */
class ClaudeGridToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val content = ContentFactory.getInstance().createContent(null, null, false).apply { isCloseable = false }
        val host = GridWithBoard.create(project, content)
        content.component = host
        content.setPreferredFocusedComponent { host.preferredFocusTarget() }
        toolWindow.contentManager.addContent(content)
        val group = ActionManager.getInstance().getAction("ClaudeGrid.Toolbar") as ActionGroup
        keepTitleBar(toolWindow, BoardManager.getInstance(project).enabled)
        toolWindow.setTitleActions(listOf(group))
        (toolWindow as? ToolWindowEx)?.setTabActions(ViewSwitchAction(project, host.switch))
        toolWindow.setAdditionalGearActions(ActionManager.getInstance().getAction("ClaudeGrid.AgentMenu") as ActionGroup)
    }

    companion object {
        const val ID = "Claude Grid"

        /** Shows the tool window (restoring sessions on first show), or focuses it if already visible. */
        fun show(project: Project, then: Runnable? = null) {
            ToolWindowManager.getInstance(project).getToolWindow(ID)?.activate(then, true)
        }

        /** The IDE empties the title bar while the user works elsewhere. With the switch for the board in it, it has to stay. */
        fun keepTitleBar(toolWindow: ToolWindow, keep: Boolean) {
            toolWindow.component.putClientProperty(ToolWindowContentUi.DONT_HIDE_TOOLBAR_IN_HEADER, keep)
        }

        /** What the tool window shows, or null if it has not been opened yet. */
        fun host(project: Project): GridWithBoard? =
            ToolWindowManager.getInstance(project).getToolWindow(ID)?.contentManagerIfCreated?.contents
                ?.firstNotNullOfOrNull { it.component as? GridWithBoard }

        /** Shows the tool window without taking the focus from what the user is doing. */
        fun reveal(project: Project) {
            ToolWindowManager.getInstance(project).getToolWindow(ID)?.show()
        }
    }
}
