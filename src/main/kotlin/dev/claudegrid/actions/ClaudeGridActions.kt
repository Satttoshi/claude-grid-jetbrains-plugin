package dev.claudegrid.actions

import com.google.gson.GsonBuilder
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.IconLoader
import com.intellij.util.text.DateFormatUtil
import dev.claudegrid.state.SessionState
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.icons.AllIcons
import dev.claudegrid.api.GridApiAccess
import dev.claudegrid.board.BoardManager
import dev.claudegrid.board.BoardPanel
import dev.claudegrid.board.BoardTasks
import dev.claudegrid.board.ReportGuide
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.state.ClaudeGridState
import dev.claudegrid.state.LayoutMode
import dev.claudegrid.ui.ClaudeGridToolWindowFactory
import dev.claudegrid.ui.GridWithBoard
import dev.claudegrid.ui.SessionPane
import com.intellij.util.ui.EmptyIcon
import java.awt.datatransfer.StringSelection
import java.io.IOException
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.swing.SwingUtilities

private val AnActionEvent.manager: ClaudeSessionManager? get() = project?.let { ClaudeSessionManager.getInstance(it) }

abstract class ClaudeGridAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null && isEnabled(e.manager!!)
    }

    open fun isEnabled(manager: ClaudeSessionManager): Boolean = manager.visibleSessions.isNotEmpty()
}

class OpenGridAction : ClaudeGridAction() {
    override fun isEnabled(manager: ClaudeSessionManager) = true
    override fun actionPerformed(e: AnActionEvent) {
        ClaudeGridToolWindowFactory.show(e.project ?: return)
    }
}

class NewSessionAction : ClaudeGridAction() {
    override fun isEnabled(manager: ClaudeSessionManager) = true
    override fun actionPerformed(e: AnActionEvent) {
        createSession(e.project ?: return)
    }

    companion object {
        fun createSession(project: Project) {
            ClaudeGridToolWindowFactory.show(project)
            ClaudeSessionManager.getInstance(project).createSession()
        }
    }
}

/** Takes the button out of the title bar if there is no [room] for it beside the switch. Its shortcut is not affected. */
private fun AnActionEvent.showIf(room: (GridWithBoard) -> Boolean) {
    presentation.isVisible = !isFromActionToolbar || project?.let { ClaudeGridToolWindowFactory.host(it) }?.let(room) != false
}

/** Acts on the pane that has the focus. While the board has it or hides the panes that is none, and nothing must hit a pane by surprise. */
abstract class FocusedPaneAction : ClaudeGridAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        val at = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT)
        val onBoard = at != null && SwingUtilities.getAncestorOfClass(BoardPanel::class.java, at) != null
        if (onBoard || e.project?.let { ClaudeGridToolWindowFactory.host(it) }?.gridVisible == false) e.presentation.isEnabled = false
        e.showIf(GridWithBoard::showsPaneButtons)
    }
}

class CloseSessionAction : FocusedPaneAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val manager = e.manager ?: return
        manager.focusedSession?.let(manager::close)
    }
}

class ReloadSessionAction : FocusedPaneAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ClaudeSessionManager.getInstance(project).focusedSession?.let { reload(project, it) }
    }

    companion object {
        /** Restarts claude with the same conversation (picks up changed config, MCP servers, plugins); asks first while Claude is working. */
        fun reload(project: Project, session: ClaudeSession) {
            if (session.busy) {
                val answer = Messages.showYesNoDialog(
                    project,
                    "Claude is still working in \"${session.name}\". Reloading stops the current turn. Reload anyway?",
                    "Reload Claude Session",
                    "Reload",
                    "Cancel",
                    Messages.getQuestionIcon(),
                )
                if (answer != Messages.YES) return
            }
            ClaudeSessionManager.getInstance(project).reload(session)
        }
    }
}

class ToggleMaximizeAction : FocusedPaneAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val manager = e.manager ?: return
        manager.focusedSession?.let(manager::toggleMaximize)
    }
}

class MinimizeSessionAction : FocusedPaneAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val manager = e.manager ?: return
        manager.focusedSession?.let(manager::minimize)
    }
}

class ToggleDoneAction : FocusedPaneAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.text = if (e.manager?.focusedSession?.done == true) "Mark Claude Session as Not Done" else "Mark Claude Session as Done"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val manager = e.manager ?: return
        manager.focusedSession?.let(manager::toggleDone)
    }
}

class ToggleFavoriteAction : FocusedPaneAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.text =
            if (e.manager?.focusedSession?.favorite == true) "Remove Claude Session from Favorites" else "Add Claude Session to Favorites"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val manager = e.manager ?: return
        manager.focusedSession?.let(manager::toggleFavorite)
    }
}

class FocusNextAction : ClaudeGridAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        e.showIf(GridWithBoard::showsGridButtons)
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.manager?.focusNext(1)
    }
}

class FocusPreviousAction : ClaudeGridAction() {
    override fun update(e: AnActionEvent) {
        super.update(e)
        e.showIf(GridWithBoard::showsGridButtons)
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.manager?.focusNext(-1)
    }
}

abstract class MovePaneAction(private val step: Int) : FocusedPaneAction() {
    override fun isEnabled(manager: ClaudeSessionManager) = manager.visibleSessions.size > 1 && manager.maximizedId == null
    override fun actionPerformed(e: AnActionEvent) {
        val manager = e.manager ?: return
        manager.focusedSession?.let { manager.moveBy(it, step) }
    }
}

class MovePaneForwardAction : MovePaneAction(1)
class MovePaneBackwardAction : MovePaneAction(-1)

abstract class LayoutAction(private val mode: LayoutMode) : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        super.update(e)
        e.showIf(GridWithBoard::showsGridButtons)
    }

    override fun isSelected(e: AnActionEvent): Boolean = e.manager?.layout == mode
    override fun setSelected(e: AnActionEvent, state: Boolean) {
        if (state) e.manager?.layout = mode
    }
}

class LayoutColumnsAction : LayoutAction(LayoutMode.COLUMNS)
class LayoutRowsAction : LayoutAction(LayoutMode.ROWS)
class LayoutGridAction : LayoutAction(LayoutMode.GRID)

class ReopenClosedSessionAction : ClaudeGridAction() {
    override fun isEnabled(manager: ClaudeSessionManager) = manager.closedSessions.isNotEmpty()
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ClaudeGridToolWindowFactory.show(project)
        ClaudeSessionManager.getInstance(project).reopenLast()
    }
}

class ResumeWithClaudePickerAction : ClaudeGridAction() {
    override fun isEnabled(manager: ClaudeSessionManager) = true
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ClaudeGridToolWindowFactory.show(project)
        ClaudeSessionManager.getInstance(project).createSession(pickFromClaude = true)
    }
}

class ClearRecentlyClosedAction : ClaudeGridAction() {
    override fun isEnabled(manager: ClaudeSessionManager) = manager.closedSessions.isNotEmpty()
    override fun actionPerformed(e: AnActionEvent) {
        e.manager?.clearClosed()
    }
}

/** Searchable popup with every closed session, grouped by the day it was closed. */
class ShowAllClosedSessionsAction : ClaudeGridAction() {
    override fun isEnabled(manager: ClaudeSessionManager) = manager.closedSessions.isNotEmpty()
    override fun update(e: AnActionEvent) {
        super.update(e)
        val count = e.manager?.closedSessions?.size ?: 0
        e.presentation.setText(if (count > 0) "All Closed Sessions ($count)…" else "All Closed Sessions…", false)
    }

    override fun actionPerformed(e: AnActionEvent) {
        show(e.project ?: return)
    }

    companion object {
        private const val MAX_ROWS = 25

        fun show(project: Project) {
            val closed = ClaudeSessionManager.getInstance(project).closedSessions
            if (closed.isEmpty()) return
            val group = DefaultActionGroup()
            for ((day, sessions) in groupClosedByDay(closed)) {
                group.addSeparator(day)
                for (s in sessions) {
                    val id = s.id ?: continue
                    group.add(ResumeClosedAction(id, s, ResumeClosedAction.describe(s, timeOnly = true)))
                }
            }
            JBPopupFactory.getInstance().createActionGroupPopup(
                "Closed Claude Sessions", group, SimpleDataContext.getProjectContext(project),
                JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false, null, MAX_ROWS,
            ).showCenteredInCurrentWindow(project)
        }
    }
}

/**
 * Splits closed sessions (most recent first) into "Today", "Yesterday" and one group per earlier date, keeping the
 * order. Sessions without a close time end up in a last group "Earlier".
 */
fun groupClosedByDay(
    closed: List<SessionState>,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): List<Pair<String, List<SessionState>>> {
    val groups = LinkedHashMap<String, MutableList<SessionState>>()
    val undated = mutableListOf<SessionState>()
    for (s in closed) {
        if (s.closedAt <= 0) {
            undated += s
            continue
        }
        val label = when (Instant.ofEpochMilli(s.closedAt).atZone(zone).toLocalDate()) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> DateFormatUtil.formatDate(s.closedAt)
        }
        groups.getOrPut(label) { mutableListOf() } += s
    }
    if (undated.isNotEmpty()) groups["Earlier"] = undated
    return groups.map { it.key to it.value }
}

/** Dropdown next to "+": minimized sessions, recently closed sessions, Claude's own picker, clear. */
class ResumeSessionGroup : ActionGroup(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
        val manager = e?.manager ?: return AnAction.EMPTY_ARRAY
        val am = ActionManager.getInstance()
        val all = manager.closedSessions
        val closed = all.take(ClaudeGridState.MAX_CLOSED_IN_MENU).mapNotNull { s -> s.id?.let { ResumeClosedAction(it, s) } }
        val minimized = manager.minimizedSessions.map { RestoreMinimizedAction(it) }
        return buildList {
            if (minimized.isNotEmpty()) {
                add(Separator.create("Minimized"))
                addAll(minimized)
            }
            if (closed.isEmpty()) {
                add(Separator.create("No recently closed sessions"))
            } else {
                add(Separator.create("Recently Closed"))
                addAll(closed)
                // The menu only shows the newest ones; the rest is reachable through the searchable popup.
                if (all.size > ClaudeGridState.MAX_CLOSED_IN_MENU) add(am.getAction("ClaudeGrid.ShowAllClosed"))
            }
            add(Separator.create())
            add(am.getAction("ClaudeGrid.ResumeWithPicker"))
            add(am.getAction("ClaudeGrid.ClearRecentlyClosed"))
        }.toTypedArray()
    }
}

private class RestoreMinimizedAction(private val session: ClaudeSession) : DumbAwareAction() {
    init {
        templatePresentation.setText(session.name, false)
        templatePresentation.description = session.workDir
        templatePresentation.icon = SessionPane.markIcon(session.favorite, session.done) ?: AllIcons.General.HideToolWindow
        templatePresentation.putClientProperty(
            ActionUtil.SECONDARY_TEXT,
            when {
                session.isDormant -> "not running"
                session.busy -> "working"
                session.needsAttention -> "finished"
                else -> "running"
            },
        )
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ClaudeGridToolWindowFactory.show(project)
        ClaudeSessionManager.getInstance(project).restore(session)
    }
}

private class ResumeClosedAction(
    private val id: String,
    s: SessionState,
    secondaryText: String = describe(s),
) : DumbAwareAction() {
    init {
        templatePresentation.setText(s.name ?: "Claude", false)
        templatePresentation.description = s.workDir
        // An empty icon keeps the names aligned with those of the sessions marked as favorite or done.
        templatePresentation.icon = SessionPane.markIcon(s.favorite, s.done) ?: EmptyIcon.ICON_16
        templatePresentation.putClientProperty(ActionUtil.SECONDARY_TEXT, secondaryText)
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ClaudeGridToolWindowFactory.show(project)
        ClaudeSessionManager.getInstance(project).reopen(id)
    }

    companion object {
        /** "idle-game · 5 minutes ago", or "idle-game · 14:05" where the day is shown elsewhere. */
        fun describe(s: SessionState, timeOnly: Boolean = false): String {
            val folder = s.workDir?.let { java.io.File(it).name }.orEmpty()
            val time = when {
                s.closedAt <= 0 -> ""
                timeOnly -> DateFormatUtil.formatTime(s.closedAt)
                else -> DateFormatUtil.formatPrettyDateTime(s.closedAt)
            }
            return listOf(folder, time).filter { it.isNotEmpty() }.joinToString(" · ")
        }
    }
}

/** Used by the empty grid's recent-session list. */
fun describeClosedSession(s: SessionState): String = ResumeClosedAction.describe(s)

/** Switches the grid API on or off for this project; the toolbar button shows which it is. */
class ToggleAgentControlAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabled = e.project != null
        e.showIf(GridWithBoard::showsAgentButton)
        // The button has no room for its state in words.
        val board = e.project?.let { BoardManager.getInstance(it).enabled } == true
        e.presentation.description = (if (isSelected(e)) ON else OFF) + if (board) BOARD else ""
        // A menu shows a check mark, but only without an icon: it draws a box around the icon of a selected item, which
        // covers the start of the text.
        e.presentation.icon = when {
            !e.isFromActionToolbar -> null
            isSelected(e) -> ACTIVE_ICON
            else -> INACTIVE_ICON
        }
    }

    override fun isSelected(e: AnActionEvent): Boolean = e.manager?.agentControl == true
    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val manager = e.manager ?: return
        manager.agentControl = state
        if (state && manager.sessions.any { !it.isDormant }) {
            NotificationGroupManager.getInstance().getNotificationGroup("Claude Grid")
                .createNotification(
                    "Agents can control the grid now",
                    "New sessions can start and follow other sessions. Reload a session that is already open to give it the tools.",
                    NotificationType.INFORMATION,
                )
                .notify(e.project)
        }
    }

    companion object {
        /** Green, so it is visible at a glance that agents can start sessions. */
        internal val ACTIVE_ICON = IconLoader.getIcon("/icons/agentControlActive.svg", ToggleAgentControlAction::class.java)
        internal val INACTIVE_ICON = IconLoader.getIcon("/icons/agentControl.svg", ToggleAgentControlAction::class.java)
        private const val ON = "On: Claude and connected tools can start sessions in this project and follow their status"
        private const val OFF = "Off: only you can start sessions in this project"
        private const val BOARD = ". The task board works either way"
    }
}

/**
 * How many sessions agents may have active at once, if they ask for parallel work. Part of agent control, so it is
 * greyed out while that is off; the user's own sessions are never limited, which the menu says as well.
 */
class ParallelLimitGroup : ActionGroup(), DumbAware {
    private val children: Array<AnAction> =
        arrayOf<AnAction>(Separator.create("Sessions You Open Yourself Do Not Count")) +
            (1..ClaudeGridState.MAX_PARALLEL).map(::ParallelLimitAction)

    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        val board = e.project?.let { BoardManager.getInstance(it).enabled } == true
        e.presentation.isEnabled = board || e.manager?.agentControl == true
    }

    override fun getChildren(e: AnActionEvent?): Array<AnAction> = children
}

private class ParallelLimitAction(private val limit: Int) :
    DumbAwareToggleAction(if (limit == 1) "1 (One at a Time)" else "$limit") {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun isSelected(e: AnActionEvent): Boolean = e.manager?.maxParallel == limit
    override fun setSelected(e: AnActionEvent, state: Boolean) {
        if (state) e.manager?.maxParallel = limit
    }
}

/** Takes the access of external tools away; only there while one is connected. */
class DisconnectExternalToolAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project?.let { GridApiAccess.getInstance(it).isExternalConnected } == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        GridApiAccess.getInstance(e.project ?: return).disconnectExternal()
    }
}

/** Gives a tool outside the grid (a pipeline, a dashboard) access to the grid API of this project. */
class ConnectExternalToolAction : ClaudeGridAction() {
    override fun isEnabled(manager: ClaudeSessionManager) = true
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val answer = Messages.showOkCancelDialog(
            project,
            "Programs with the access token can start Claude sessions in this project, send them prompts and read their status.\n\n" +
                "This also switches on \"Let Agents Control the Grid\". The MCP configuration, including the token, is copied to the " +
                "clipboard. Do not commit it.",
            "Connect External Tool", "Allow and Copy", Messages.getCancelButton(), Messages.getQuestionIcon(),
        )
        if (answer != Messages.OK) return
        ClaudeSessionManager.getInstance(project).agentControl = true
        val access = GridApiAccess.getInstance(project)
        val config = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(access.connectExternal())
        CopyPasteManager.getInstance().setContents(StringSelection(config))
        NotificationGroupManager.getInstance().getNotificationGroup("Claude Grid")
            .createNotification(
                "MCP configuration copied",
                "The current URL and token are also in ${access.externalFile}. \"Disconnect External Tool\" takes the access away.",
                NotificationType.INFORMATION,
            )
            .notify(project)
    }
}

/** Switches the board on or off for this project. The switch in the title bar switches it on as well; this is how to be rid of its marks and notifications. */
class EnableBoardAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabled = e.project != null
    }

    override fun isSelected(e: AnActionEvent): Boolean = e.project?.let { BoardManager.getInstance(it).enabled } == true
    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val project = e.project ?: return
        BoardManager.getInstance(project).enabled = state
        if (state) ClaudeGridToolWindowFactory.host(project)?.showBoard(focus = false)
    }
}

/** Whether Claude looks for approved tasks that depend on each other. */
class LinkTasksAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabled = e.project?.let { BoardManager.getInstance(it).enabled } == true
    }

    override fun isSelected(e: AnActionEvent): Boolean = e.project?.let { BoardManager.getInstance(it).linking } == true
    override fun setSelected(e: AnActionEvent, state: Boolean) {
        BoardTasks.getInstance(e.project ?: return).setLinking(state)
    }
}

/** Opens what this project wants the reports of its agents to be like. The first time there is a text to start from. */
class EditReportGuideAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project?.let { BoardManager.getInstance(it).enabled } == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val root = Path.of(project.basePath ?: return)
        ApplicationManager.getApplication().executeOnPooledThread {
            val file = try {
                val path = ReportGuide.fileIn(root)
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
            } catch (e: IOException) {
                return@executeOnPooledThread NotificationGroupManager.getInstance().getNotificationGroup("Claude Grid Board")
                    .createNotification("The file could not be made", e.message ?: e.javaClass.simpleName, NotificationType.ERROR).notify(project)
            }
            ApplicationManager.getApplication().invokeLater({ file?.let { OpenFileDescriptor(project, it).navigate(true) } }, project.disposed)
        }
    }
}

/** Only a shortcut; for the mouse there is the switch in the title bar. See [dev.claudegrid.ui.GridWithBoard.toggleBoard]. */
class ToggleBoardAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val host = ClaudeGridToolWindowFactory.host(project)
        if (host != null && host.isShowing) {
            host.toggleBoard()
        } else {
            ClaudeGridToolWindowFactory.show(project) { ClaudeGridToolWindowFactory.host(project)?.showBoard(focus = true) }
        }
    }
}
