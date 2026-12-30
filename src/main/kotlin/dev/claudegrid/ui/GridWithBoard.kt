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
import dev.claudegrid.board.BoardTasks
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.SessionStatus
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
 * The panes and the board to their right, or only one of them; the [ViewSwitch] in the title bar chooses. The board keeps its
 * width and the panes get the rest; where there is no room for both, one of them is in front. The grid is never moved to
 * another parent for this, only hidden, so the terminals stay.
 */
class GridWithBoard(private val project: Project, private val grid: GridPanel) : JPanel(null), Disposable {
    private val board = BoardManager.getInstance(project)
    private val manager = ClaudeSessionManager.getInstance(project)
    private val divider = Divider()
    private var panel: BoardPanel? = null

    /** Came out of the dock because the user looked at its task. It goes back when they look at another one. */
    private var peeked: ClaudeSession? = null

    /** Only counts while the window is narrow. */
    private var boardInFront = false
    private var narrow = false

    /** The board shows slides, which get the whole tool window. When they are closed, the panes are back. */
    private var presenting = false

    /** Stands in the title bar of the tool window. */
    val switch = ViewSwitch({ !board.still }, ::show)

    val boardVisible: Boolean get() = panel?.isVisible == true
    val gridVisible: Boolean get() = grid.isVisible

    /** Whether the title bar has the buttons that every pane has as well. Where it is short of room, the switch comes first. */
    val showsPaneButtons: Boolean get() = titleHasRoom(MIN_PANE_BUTTONS)

    /** The same for the buttons that arrange the panes and go from one to the next. */
    val showsGridButtons: Boolean get() = titleHasRoom(MIN_GRID_BUTTONS)

    /** The same for the button of the agent control, which is in the menu beside it as well. */
    val showsAgentButton: Boolean get() = width >= JBUI.scale(MIN_AGENT_BUTTON)
    private var buttonsShown = Triple(true, true, true)

    val view: GridView get() = if (!boardVisible) GridView.PANES else if (gridVisible) GridView.BOTH else GridView.BOARD

    init {
        add(grid)
        add(divider)
        project.messageBus.connect(this).subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun boardChanged() {
                arrange()
                // Otherwise the buttons for the panes follow only after a moment.
                ActivityTracker.getInstance().inc()
            }
            override fun tasksChanged() = countWaiting()
            override fun focusRequested(session: ClaudeSession) {
                if (!gridVisible) focusPane()
            }
            override fun paneEntered(session: ClaudeSession) {
                if (peeked === session) peeked = null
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
        presenting = false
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
        presenting = false
        boardInFront = false
        if (board.alone) board.shown = false
        arrange()
    }

    /** Switches the board on if it is off. With [focus] off it only takes the focus if it hides the pane that has it. */
    fun showBoard(focus: Boolean) {
        val typing = IdeFocusManager.getInstance(project).focusOwner?.let { SwingUtilities.isDescendingFrom(it, grid) } == true
        boardInFront = true
        board.shown = true
        // Last, so that it comes up at once the way it was asked for.
        board.enabled = true
        arrange()
        if (focus || typing && !grid.isVisible) panel?.focusPage()
    }

    /** Shows the board with the task that the page calls [name], and goes there. */
    fun showTask(name: String) {
        showBoard(focus = false)
        panel?.choose(name)
        panel?.focusPage()
    }

    /**
     * Brings the pane of a task to the front. Without [focus] the user stays on the board, so one that hides the panes goes on
     * doing that.
     */
    private fun showPane(session: ClaudeSession, focus: Boolean) {
        if (focus) {
            peeked = null
            // Whoever goes there wants to see the question.
            manager.giveQuestionBack(session)
            return manager.restore(session)
        }
        if (!gridVisible) return
        val before = peeked?.takeIf { it !== session }
        if (before != null) {
            peeked = null
            if (before.status.settled && before.status != SessionStatus.NEEDS_INPUT) manager.minimize(before, focusNext = false)
        }
        val hidden = session.minimized
        manager.bringOut(session)
        if (hidden && !session.minimized) peeked = session
    }

    private fun present(on: Boolean) {
        if (presenting == on) return
        presenting = on
        arrange()
        ActivityTracker.getInstance().inc()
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
        if (narrow && !wasNarrow) boardInFront = board.alone || presenting || boardInFront && !boardVisible || panel?.hasFocus == true

        val showBoard = board.enabled && board.shown && (!narrow || boardInFront)
        if (showBoard && panel == null) {
            panel = BoardPanel(project, ::focusPane, ::showPane, ::present).also {
                Disposer.register(this, it)
                add(it)
            }
        }
        panel?.isVisible = showBoard
        grid.isVisible = !(showBoard && (narrow || board.alone || presenting))
        divider.isVisible = showBoard && gridVisible
        if (board.enabled) {
            BoardTasks.getInstance(project)
            BoardSigns.getInstance(project)
        } else {
            dropBoard()
        }
        switch.tell(view, roomForBoth = !narrow)
        switch.compact = width < JBUI.scale(MIN_NAMES)
        switch.tight = width < JBUI.scale(MIN_THREE_PARTS)
        countWaiting()
        val buttons = Triple(showsPaneButtons, showsGridButtons, showsAgentButton)
        if (buttons != buttonsShown) ActivityTracker.getInstance().inc()
        buttonsShown = buttons
        revalidate()
        repaint()
    }

    private fun countWaiting() {
        switch.waiting = if (board.enabled && !boardVisible) BoardTasks.getInstance(project).waiting().size else 0
    }

    /** The buttons for panes would only be in the way while the board hides the panes. */
    private fun titleHasRoom(least: Int) = gridVisible && width >= JBUI.scale(least)

    private fun tooNarrow() = width < JBUI.scale(MIN_GRID + DIVIDER + MIN_BOARD)

    private fun dropBoard() {
        val old = panel ?: return
        val focused = old.hasFocus
        panel = null
        presenting = false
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

        /** What the title bar needs for the names in the switch, for all its parts, and for the kinds of buttons beside it. */
        private const val MIN_NAMES = 780
        private const val MIN_THREE_PARTS = 400
        private const val MIN_PANE_BUTTONS = 640
        private const val MIN_GRID_BUTTONS = 530
        private const val MIN_AGENT_BUTTON = 350

        fun create(project: Project, parent: Disposable): GridWithBoard {
            val host = GridWithBoard(project, GridPanel(project))
            Disposer.register(parent, host)
            Disposer.register(host, host.grid)
            return host
        }
    }
}
