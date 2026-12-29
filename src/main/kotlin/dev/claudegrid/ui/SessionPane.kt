package dev.claudegrid.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.InplaceButton
import com.intellij.openapi.ui.popup.IconButton
import com.intellij.ui.IconManager
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.icons.RowIcon
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.claudegrid.actions.ReloadSessionAction
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel

/** Header (name, favorite, done, reload, minimize, maximize, close) + the session's embedded terminal. Created once per session and re-parented on layout changes. */
class SessionPane(private val project: Project, val session: ClaudeSession) : JPanel(BorderLayout()) {
    private val manager get() = ClaudeSessionManager.getInstance(project)
    private val nameLabel = JBLabel(session.name).apply {
        toolTipText = "Double-click to rename (empty name = follow Claude's conversation title); drag to move the pane"
        border = JBUI.Borders.emptyLeft(6)
    }
    private val favoriteButton = InplaceButton(IconButton(FAVORITE_TOOLTIP, NOT_FAVORITE_ICON)) { manager.toggleFavorite(session) }
    private val doneButton = InplaceButton(IconButton(DONE_TOOLTIP, AllIcons.Actions.Checked)) { manager.toggleDone(session) }
    private val maximizeButton = InplaceButton(
        IconButton("Maximize / Restore", AllIcons.General.ExpandComponent, AllIcons.General.ExpandComponentHover)
    ) { manager.toggleMaximize(session) }

    var focusedPane: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            updateBorder()
            updateNameStyle()
        }

    /** Highlighted while another pane is dragged over this one. */
    var dropHighlight: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            updateBorder()
        }

    /** Lights up while the user points at its task on the board. */
    var pointedAt: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            updateHeader()
            updateBorder()
        }

    private val header = JPanel(BorderLayout())

    /** Where a drag starts to reorder panes; [GridPanel] installs the drag listener on these. */
    val dragHandles: List<JComponent> get() = listOf(header, nameLabel)

    var maximized: Boolean = false
        set(value) {
            field = value
            maximizeButton.setIcons(
                if (value) AllIcons.General.CollapseComponent else AllIcons.General.ExpandComponent,
                null,
                if (value) AllIcons.General.CollapseComponentHover else AllIcons.General.ExpandComponentHover,
            )
        }

    init {
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(4), 0)).apply {
            isOpaque = false
            add(favoriteButton)
            add(doneButton)
            add(InplaceButton(IconButton("Reload Session (restart claude with the same conversation, e.g. after config or MCP changes)", AllIcons.Actions.Restart)) {
                ReloadSessionAction.reload(project, session)
            })
            add(InplaceButton(IconButton("Minimize (keeps running)", AllIcons.General.HideToolWindow)) {
                manager.minimize(session)
            })
            add(maximizeButton)
            add(InplaceButton(IconButton("Close Session", AllIcons.Actions.Close, AllIcons.Actions.CloseHovered)) {
                manager.close(session)
            })
        }
        header.apply {
            border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(JBColor.border()), JBUI.Borders.empty(3, 0))
            add(nameLabel, BorderLayout.CENTER)
            add(buttons, BorderLayout.EAST)
        }
        val headerMouse = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && e.source === nameLabel) rename() else focusTerminal()
            }
        }
        header.addMouseListener(headerMouse)
        nameLabel.addMouseListener(headerMouse)

        add(header, BorderLayout.NORTH)
        add(session.requireTerminal.component, BorderLayout.CENTER)
        focusedPane = false
        updateBorder()
        updateNameStyle()
        refresh()
    }

    /**
     * The name reads as a heading: a bit larger than the terminal text and always in the normal label color;
     * the focused pane's name is bold.
     */
    private fun updateNameStyle() {
        nameLabel.foreground = UIUtil.getLabelForeground()
        nameLabel.font = JBFont.label().biggerOn(NAME_FONT_BOOST).let { if (focusedPane) it.asBold() else it }
    }

    fun refresh() {
        nameLabel.text = session.name
        nameLabel.icon = markIcon(session.favorite, session.done)
        favoriteButton.setIcons(if (session.favorite) FAVORITE_ICON else NOT_FAVORITE_ICON, null, null)
        favoriteButton.toolTipText = if (session.favorite) NOT_FAVORITE_TOOLTIP else FAVORITE_TOOLTIP
        favoriteButton.repaint()
        updateHeader()
        updateBorder()
        doneButton.setIcons(if (session.done) DONE_ICON else AllIcons.Actions.Checked, null, null)
        doneButton.toolTipText = if (session.done) NOT_DONE_TOOLTIP else DONE_TOOLTIP
        doneButton.repaint()
    }

    /** A favorite has to be found at a glance among many panes: tinted header and a border in the star's color. */
    private fun updateHeader() {
        header.background = when {
            pointedAt -> POINTED_HEADER_COLOR
            session.favorite -> FAVORITE_HEADER_COLOR
            else -> null
        }
    }

    /** The terminal component may have been moved elsewhere (e.g. the pane was rebuilt); make sure it's ours. */
    fun ensureTerminalAttached() {
        val c = session.requireTerminal.component
        if (c.parent !== this) add(c, BorderLayout.CENTER)
    }

    fun focusTerminal() {
        manager.focusedId = session.id
        session.requireTerminal.preferredFocusableComponent.requestFocusInWindow()
    }

    private fun rename() = promptRename(project, session)

    private fun updateBorder() {
        val color = when {
            dropHighlight -> JBUI.CurrentTheme.DragAndDrop.BORDER_COLOR
            pointedAt -> JBUI.CurrentTheme.Focus.focusColor()
            focusedPane -> JBUI.CurrentTheme.Focus.focusColor()
            session.favorite -> FAVORITE_BORDER_COLOR
            else -> JBColor.border()
        }
        border = JBUI.Borders.customLine(color, if (focusedPane || pointedAt || dropHighlight || session.favorite) 2 else 1)
    }

    companion object {
        /** The mark of a session the user resolved; also used by the dock. */
        val DONE_ICON = AllIcons.General.InspectionsOK
        /** The star of a session the user marked as favorite; also used by the dock. */
        val FAVORITE_ICON = AllIcons.Nodes.Favorite
        /** A neutral outline like the other header buttons; the platform's empty star is yellow as well. */
        private val NOT_FAVORITE_ICON = IconLoader.getIcon("/icons/starOutline.svg", SessionPane::class.java)
        /** Header background of a favorite pane. */
        private val FAVORITE_HEADER_COLOR = JBColor.namedColor("ClaudeGrid.favoriteHeaderBackground", JBColor(0xFFE9A8, 0x5C4813))
        /** Header background of the pane whose task the user points at on the board. */
        val POINTED_HEADER_COLOR = JBColor.namedColor("ClaudeGrid.pointedHeaderBackground", JBColor(0xD4E2FF, 0x2E436E))
        /** Border of a favorite pane (unless it has the focus border) and of its dock chip. */
        val FAVORITE_BORDER_COLOR = JBColor.namedColor("ClaudeGrid.favoriteBorderColor", JBColor(0xE8A317, 0xE0A82E))
        private val FAVORITE_AND_DONE_ICON by lazy { iconRow(FAVORITE_ICON, DONE_ICON) }
        /** Points added to the label font for the session name. */
        private const val NAME_FONT_BOOST = 3f
        private const val DONE_TOOLTIP = "Mark as Done"
        private const val NOT_DONE_TOOLTIP = "Mark as Not Done"
        const val FAVORITE_TOOLTIP = "Add to Favorites"
        const val NOT_FAVORITE_TOOLTIP = "Remove from Favorites"

        /** The star and/or check of a session, or null if it has neither mark. */
        fun markIcon(favorite: Boolean, done: Boolean): Icon? = when {
            favorite && done -> FAVORITE_AND_DONE_ICON
            favorite -> FAVORITE_ICON
            done -> DONE_ICON
            else -> null
        }

        /** Two icons side by side, centered vertically (a label or menu item takes only one icon). */
        fun iconRow(first: Icon, second: Icon): Icon =
            IconManager.getInstance().createRowIcon(2, RowIcon.Alignment.CENTER).apply {
                setIcon(first, 0)
                setIcon(second, 1)
            }

        fun promptRename(project: Project, session: ClaudeSession) {
            val newName = Messages.showInputDialog(project, "Session name:", "Rename Claude Session", null, session.name, null)
            if (newName != null) ClaudeSessionManager.getInstance(project).rename(session, newName.trim())
        }
    }
}
