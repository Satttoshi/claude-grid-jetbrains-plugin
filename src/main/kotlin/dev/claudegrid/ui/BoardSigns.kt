package dev.claudegrid.ui

import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.BadgeIconSupplier
import com.intellij.ui.SystemNotifications
import dev.claudegrid.board.BoardManager
import dev.claudegrid.board.BoardTasks
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSessionManager

/**
 * Tells the user that a task waits for them while they do not see the board: a mark on the icon of the tool window as long as
 * one waits, and a notification when it begins to.
 */
@Service(Service.Level.PROJECT)
class BoardSigns(private val project: Project) : Disposable {
    private val board = BoardManager.getInstance(project)
    private val tasks = BoardTasks.getInstance(project)
    private val icon = BadgeIconSupplier(IconLoader.getIcon("/icons/claudeGrid.svg", BoardSigns::class.java))

    /** What waited at the last look, null before the first one: that is no news. */
    private var before: Map<String, BoardTasks.Shown>? = null
    private val notifications = mutableMapOf<String, Notification>()

    /** Whether it was looked if auto mode has something to go on with. */
    private var resumed = false

    /** Whether the icon has the mark. */
    var marked = false
        private set

    init {
        project.messageBus.connect(this).subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun tasksChanged() = look()
            override fun boardChanged() = look()
        })
        tasks.refresh()
    }

    private fun look() {
        if (!tasks.isLoaded) return
        // Auto mode goes on after a restart of the IDE. Its agents live in the tool window, which may not have been open.
        if (!resumed) {
            resumed = true
            if (!ClaudeSessionManager.getInstance(project).isRestored && tasks.hasWork()) ClaudeGridToolWindowFactory.reveal(project)
        }
        val waiting = if (board.enabled) tasks.waiting() else emptyList()
        mark(waiting.isNotEmpty())
        val now = waiting.associate { it.name to it.state }
        val old = before
        before = now
        // Whoever has seen to it needs no reminder.
        for (name in notifications.keys.filter { now[it] == null || now[it] != old?.get(it) }) notifications.remove(name)?.expire()
        if (old == null || boardIsSeen()) return
        // Usually one thing holds up all messages, so one notification about that is enough.
        val (unsent, others) = waiting.filter { old[it.name] != it.state }.partition { it.unsent }
        (others + unsent.take(1)).forEach(::tell)
    }

    private fun mark(on: Boolean) {
        if (on == marked) return
        val window = ToolWindowManager.getInstance(project).getToolWindow(ClaudeGridToolWindowFactory.ID) ?: return
        // The blue one cannot be seen on the icon of an active tool window.
        window.setIcon(icon.getWarningIcon(on))
        marked = on
    }

    private fun boardIsSeen() =
        ApplicationManager.getApplication().isActive && ClaudeGridToolWindowFactory.host(project)?.let { it.isShowing && it.boardVisible } == true

    private fun tell(task: BoardTasks.Waiting) {
        val what = when {
            task.unsent -> "What you have sent back did not go out"
            task.state == BoardTasks.Shown.ASK -> "An agent has a question"
            task.state == BoardTasks.Shown.CHECK -> "An agent is done"
            else -> "An agent is stuck"
        }
        notifications[task.name] = NotificationGroupManager.getInstance().getNotificationGroup(GROUP)
            // It is shown as HTML, and the text may come from anybody who writes into the list.
            .createNotification(what, StringUtil.escapeXmlEntities(task.title), NotificationType.INFORMATION)
            .addAction(NotificationAction.createSimpleExpiring("Show") {
                ClaudeGridToolWindowFactory.show(project) { ClaudeGridToolWindowFactory.host(project)?.showTask(task.name) }
            })
            .also { it.notify(project) }
        // For somebody who is in another program; the IDE leaves it out while it is in front.
        SystemNotifications.getInstance().notify(GROUP, what, task.title)
    }

    override fun dispose() = Unit

    companion object {
        const val GROUP = "Claude Grid Board"

        fun getInstance(project: Project): BoardSigns = project.service()
    }
}

/** The mark is there before anybody has opened the tool window. */
internal class ShowBoardSigns : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (BoardManager.getInstance(project).enabled) BoardSigns.getInstance(project)
    }
}
