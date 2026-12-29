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
 * The panes and the board to their right, or only one of them; the [ViewSwitch] above them chooses. The board keeps its
 * width and the panes get the rest; where there is no room for both, one of them is in front. The grid is never moved to
 * another parent for this, only hidden, so the terminals stay.
 */
class GridWithBoard(private val project: Project, private val grid: GridPanel) : JPanel(null), Disposable {
    private val board = BoardManager.getInstance(project)
    private val divider = Divider()
    private val switch = ViewSwitch(this, { !board.still }, ::show)
    private var panel: BoardPanel? = null

    /** Only counts while the window is narrow. */
    private var boardInFront = false
    private var narrow = false

    val boardVisible: Boolean get() = panel?.isVisible == true
    val gridVisible: Boolean get() = grid.isVisible
    val view: GridView get() = if (!boardVisible) GridView.PANES else if (gridVisible) GridView.BOTH else GridView.BOARD

    init {
        add(switch)
        add(grid)
        add(divider)
        project.messageBus.connect(this).subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun boardChanged() {
                arrange()
                // Otherwise the buttons for the panes follow only after a moment.
                ActivityTracker.getInstance().inc()
            }
            override fun focusRequested(session: ClaudeSession) {
                if (!gridVisible) focusPane()
            }
        })
        arrange()
    }

    fun preferredFocusTarget(): JComponent =
        (if (grid.isVisible) grid.preferredFocusTarget() else panel?.focusTarget) ?: grid

    /** Like the shortcuts of the IDE's tool windows: show the board, go to it, or hide it and go back to the pane. */
    fun toggleBoard() {
        when {
            !boardVisible -> showBoard(focus = true)
            panel?.hasFocus != true -> panel?.focusPage()
            else -> show(GridView.PANES)
        }
    }

    fun show(view: GridView) {
        if (view != GridView.PANES) {
            // Where only one of them fits, the choice between them says nothing about a wider window.
            if (!narrow) board.alone = view == GridView.BOARD
            return showBoard(focus = false)
        }
        val focused = panel?.hasFocus == true
        if (!narrow) board.shown = false
        showGrid()
        if (focused) focusPane()
    }

    private fun showGrid() {
        boardInFront = false
        if (board.alone) board.shown = false
        arrange()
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
        showGrid()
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
        if (narrow && !wasNarrow) boardInFront = board.alone || boardInFront && !boardVisible || panel?.hasFocus == true

        val showBoard = board.enabled && board.shown && (!narrow || boardInFront)
        if (showBoard && panel == null) {
            panel = BoardPanel(project, ::focusPane).also {
                Disposer.register(this, it)
                add(it)
            }
        }
        panel?.isVisible = showBoard
        grid.isVisible = !(showBoard && (narrow || board.alone))
        divider.isVisible = showBoard && gridVisible
        if (!board.enabled) dropBoard()
        switch.isVisible = board.enabled
        switch.tell(view, roomForBoth = !narrow)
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
        val top = if (switch.isVisible) switch.preferredSize.height else 0
        val below = height - top
        switch.setBounds(0, 0, width, top)
        grid.setBounds(0, top, width - boardWidth - gap, below)
        divider.setBounds(width - boardWidth - gap, top, gap, below)
        if (divider.isVisible) panel?.setBounds(width - boardWidth, top, boardWidth, below) else panel?.setBounds(0, top, width, below)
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
