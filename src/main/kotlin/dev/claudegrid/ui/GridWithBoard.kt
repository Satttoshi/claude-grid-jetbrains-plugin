package dev.claudegrid.ui

import com.intellij.ide.ActivityTracker
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.JBColor
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import dev.claudegrid.board.BoardManager
import dev.claudegrid.board.BoardPanel
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSession
import java.awt.Cursor
import java.awt.Graphics
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The panes with the board to their right. The board keeps its width and the panes get the rest; where there is no room for
 * both, one of them is in front. The grid is never moved to another parent for this, only hidden, so the terminals stay.
 */
class GridWithBoard(private val project: Project, private val grid: GridPanel) : JPanel(null), Disposable {
    private val board = BoardManager.getInstance(project)
    private val divider = Divider()
    private var panel: BoardPanel? = null

    /** Only counts while the window is narrow. */
    private var boardInFront = false
    private var narrow = false

    val boardVisible: Boolean get() = panel?.isVisible == true

    init {
        add(grid)
        add(divider)
        project.messageBus.connect(this).subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun boardChanged() {
                arrange()
                // Otherwise its button follows only after a moment.
                ActivityTracker.getInstance().inc()
            }
            override fun focusRequested(session: ClaudeSession) {
                if (narrow && boardInFront) focusPane()
            }
        })
        arrange()
    }

    fun preferredFocusTarget(): JComponent =
        (if (grid.isVisible) grid.preferredFocusTarget() else panel?.focusTarget) ?: grid

    /** See [dev.claudegrid.actions.ToggleBoardAction]. */
    fun toggleBoard(byKey: Boolean) {
        val focused = panel?.hasFocus == true
        when {
            !boardVisible -> showBoard(focus = byKey)
            byKey && !focused -> panel?.focusPage()
            else -> {
                if (narrow) boardInFront = false else board.shown = false
                arrange()
                if (focused) focusPane()
            }
        }
    }

    /** With [focus] off it only takes the focus if it hides the pane that has it. */
    fun showBoard(focus: Boolean) {
        val typing = IdeFocusManager.getInstance(project).focusOwner?.let { SwingUtilities.isDescendingFrom(it, grid) } == true
        boardInFront = true
        board.shown = true
        arrange()
        if (focus || typing && !grid.isVisible) panel?.focusPage()
    }

    /** Back to the pane that had the focus last. If there is no pane: to the editor, or else to the empty grid. */
    private fun focusPane() {
        val target = grid.preferredFocusTarget()
        if (target == null && FileEditorManager.getInstance(project).hasOpenFiles()) {
            return ToolWindowManager.getInstance(project).activateEditorComponent()
        }
        boardInFront = false
        arrange()
        IdeFocusManager.getInstance(project).requestFocus(target ?: grid, true)
    }

    override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        val resized = width != this.width
        super.setBounds(x, y, width, height)
        if (resized) arrange()
    }

    private fun arrange() {
        if (width == 0) return
        val wasNarrow = narrow
        narrow = tooNarrow()
        // Whoever is typing somewhere stays there when the window gets too small for both.
        if (narrow && !wasNarrow && grid.isVisible) boardInFront = boardInFront && !boardVisible || panel?.hasFocus == true

        val showBoard = board.enabled && board.shown && (!narrow || boardInFront)
        if (showBoard && panel == null) {
            panel = BoardPanel(project, ::focusPane).also {
                Disposer.register(this, it)
                add(it)
            }
        }
        panel?.isVisible = showBoard
        divider.isVisible = showBoard && !narrow
        grid.isVisible = !(showBoard && narrow)
        if (!board.enabled) dropBoard()
        revalidate()
        repaint()
    }

    private fun tooNarrow() = width < JBUI.scale(MIN_GRID + DIVIDER + MIN_BOARD)

    private fun dropBoard() {
        val old = panel ?: return
        val focused = old.hasFocus
        panel = null
        remove(old)
        Disposer.dispose(old)
        if (focused) focusPane()
    }

    override fun doLayout() {
        // The zoom of the IDE changes what is narrow without changing the size.
        if (width > 0 && narrow != tooNarrow()) arrange()
        val boardWidth = if (divider.isVisible) boardWidth() else 0
        val gap = if (divider.isVisible) JBUI.scale(DIVIDER) else 0
        grid.setBounds(0, 0, width - boardWidth - gap, height)
        divider.setBounds(width - boardWidth - gap, 0, gap, height)
        if (divider.isVisible) panel?.setBounds(width - boardWidth, 0, boardWidth, height) else panel?.setBounds(0, 0, width, height)
    }

    private fun boardWidth() = JBUI.scale(board.width).coerceIn(JBUI.scale(MIN_BOARD), widest())

    private fun widest() = max(JBUI.scale(MIN_BOARD), width - JBUI.scale(MIN_GRID + DIVIDER))

    override fun dispose() = Unit

    /** A line that can be dragged; the room beside it makes it easier to grab. */
    private inner class Divider : JComponent() {
        init {
            cursor = Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)
            val drag = object : MouseAdapter() {
                private var grabbed = 0

                override fun mousePressed(e: MouseEvent) {
                    grabbed = e.x
                }

                override fun mouseDragged(e: MouseEvent) {
                    val wanted = this@GridWithBoard.width - (x + e.x - grabbed) - width
                    board.width = (wanted.coerceIn(JBUI.scale(MIN_BOARD), widest()) / JBUIScale.scale(1f)).roundToInt()
                    this@GridWithBoard.revalidate()
                }
            }
            addMouseListener(drag)
            addMouseMotionListener(drag)
        }

        override fun paintComponent(g: Graphics) {
            g.color = JBColor.border()
            g.fillRect(width - 1, 0, 1, height)
        }
    }

    companion object {
        /** In unscaled pixels. */
        private const val MIN_GRID = 360
        private const val MIN_BOARD = 320
        private const val DIVIDER = 6

        fun create(project: Project, parent: Disposable): GridWithBoard {
            val host = GridWithBoard(project, GridPanel(project))
            Disposer.register(parent, host)
            Disposer.register(host, host.grid)
            return host
        }
    }
}
