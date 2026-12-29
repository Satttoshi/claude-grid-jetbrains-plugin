package dev.claudegrid.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.ColorUtil
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import dev.claudegrid.board.BoardColours
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.event.ItemEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.ButtonGroup
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JRadioButton
import javax.swing.Timer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** What the tool window shows. */
enum class GridView(val label: String, val means: String) {
    PANES("Grid", "Only the panes"),
    BOTH("Both", "The panes with the task board beside them"),
    BOARD("Board", "Only the task board"),
}

/** Puts the [switch] into the title bar, next to the name of the tool window. It is there while the board is off, too: that is where the user finds it. */
class ViewSwitchAction(private val switch: ViewSwitch) : DumbAwareAction(), CustomComponentAction {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun createCustomComponent(presentation: Presentation, place: String): JComponent = switch

    /** The parts of the switch do it themselves. */
    override fun actionPerformed(e: AnActionEvent) = Unit
}

/**
 * The large switch between the panes and the board, in the title bar of the tool window. Its parts are radio buttons, so the
 * arrow keys and screen readers know them; a click does not take the focus from where the user is typing.
 */
class ViewSwitch(private val moves: () -> Boolean, private val choose: (GridView) -> Unit) : JPanel(null) {
    private val parts = GridView.entries.map(::Part)
    private val track = Track()
    private var colours: BoardColours? = null
    private var markColour: Color? = null
    private var view: GridView? = null

    /** Where the mark is: 0 is the first part, 2 the last. */
    private var mark = 0.0
    private var movement: Timer? = null

    /** Only the icons, where the title bar has no room for more. */
    var compact = false
        set(value) {
            if (field == value) return
            field = value
            revalidate()
            repaint()
        }

    /** Without the part for both, where the title bar would cut off the last one. There is no room for both then anyway. */
    var tight = false
        set(value) {
            if (field == value) return
            field = value
            parts[GridView.BOTH.ordinal].isVisible = !value
            revalidate()
            repaint()
        }

    /** How many tasks wait for the user on the board while it is not seen. */
    var waiting = 0
        set(value) {
            if (field == value) return
            field = value
            repaint()
        }

    /** The parts are told what is shown, instead of being asked by the user. */
    private var telling = false

    init {
        isOpaque = false
        val group = ButtonGroup()
        parts.forEach { group.add(it); track.add(it) }
        add(track)
    }

    fun tell(now: GridView, roomForBoth: Boolean) {
        telling = true
        parts[now.ordinal].isSelected = true
        telling = false
        parts[GridView.BOTH.ordinal].apply {
            isEnabled = roomForBoth
            toolTipText = if (roomForBoth) GridView.BOTH.means else "Too narrow for both. Make the tool window wider."
        }
        if (now == view) return
        val slides = view != null && moves() && isShowing
        view = now
        movement?.stop()
        if (slides) slideTo(now.ordinal.toDouble()) else moveTo(now.ordinal.toDouble())
    }

    private fun slideTo(place: Double) {
        val from = mark
        val start = System.nanoTime()
        movement = Timer(FRAME_TIME) {
            val passed = ((System.nanoTime() - start) / 1e6 / MOVE_TIME).coerceAtMost(1.0)
            moveTo(from + (place - from) * (1 - (1 - passed).pow(4)))
            if (passed == 1.0) movement?.stop()
        }.apply {
            initialDelay = 0
            start()
        }
    }

    private fun moveTo(place: Double) {
        mark = place
        track.repaint()
    }

    private fun colours() = colours ?: BoardColours.ofTheme().also { colours = it }
    private fun markColour() = markColour ?: underVeil(colours()).also { markColour = it }

    override fun updateUI() {
        super.updateUI()
        colours = null
        markColour = null
    }

    override fun getPreferredSize() =
        Dimension(JBUI.scale((if (compact) COMPACT_WIDTH else PART_WIDTH) * parts.count { it.isVisible } + 2 * GAP + MARGIN), JBUI.scale(HEIGHT))

    override fun getMinimumSize(): Dimension = preferredSize

    override fun doLayout() {
        val high = min(height, JBUI.scale(HEIGHT))
        track.setBounds(JBUI.scale(MARGIN), (height - high) / 2, width - JBUI.scale(MARGIN), high)
    }

    /** The groove with the mark that slides to the chosen part. */
    private inner class Track : JPanel(null) {
        init {
            isOpaque = false
        }

        private val partWidth get() = (width - 2 * JBUI.scale(GAP)) / parts.count { it.isVisible }.toDouble()

        override fun doLayout() {
            val gap = JBUI.scale(GAP)
            parts.filter { it.isVisible }.forEachIndexed { at, part -> part.setBounds(gap + (at * partWidth).roundToInt(), gap, partWidth.roundToInt(), height - 2 * gap) }
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            GraphicsUtil.setupAAPainting(g2)
            val colours = colours()
            val arc = JBUI.scale(ARC).toDouble()
            val gap = JBUI.scale(GAP).toDouble()
            g2.color = colours.line
            g2.fill(RoundRectangle2D.Double(0.0, 0.0, width.toDouble(), height.toDouble(), arc, arc))
            g2.color = colours.ground
            val line = JBUI.scale(1).toDouble()
            g2.fill(RoundRectangle2D.Double(line, line, width - 2 * line, height - 2 * line, arc - line, arc - line))
            g2.color = markColour()
            g2.fill(RoundRectangle2D.Double(gap + (if (tight) mark / 2 else mark) * partWidth, gap, partWidth, height - 2 * gap, arc - gap, arc - gap))
            g2.dispose()
        }
    }

    private inner class Part(private val stands: GridView) : JRadioButton(stands.label) {
        init {
            isOpaque = false
            isRequestFocusEnabled = false
            isRolloverEnabled = true
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            toolTipText = stands.means
            addItemListener { if (it.stateChange == ItemEvent.SELECTED && !telling) choose(stands) }
        }

        /** The shortcut is looked up every time, since the user can change it. */
        override fun getToolTipText(): String? {
            var means = super.getToolTipText() ?: return null
            if (stands == GridView.BOARD && waiting > 0) means += if (waiting == 1) ". One task waits for you" else ". $waiting tasks wait for you"
            val key = if (stands == GridView.BOARD) KeymapUtil.getFirstKeyboardShortcutText("ClaudeGrid.ToggleBoard") else ""
            return if (key.isEmpty()) means else "$means ($key)"
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            GraphicsUtil.setupAAPainting(g2)
            val colours = colours()
            val arc = JBUI.scale(ARC - GAP)
            val marked = abs(mark - stands.ordinal) < 0.5
            if (!marked && isEnabled && getModel().isRollover) {
                g2.color = colours.hover
                g2.fillRoundRect(0, 0, width, height, arc, arc)
            }
            g2.color = if (marked) colours.onAccent else if (isEnabled) colours.text else colours.quiet
            if (!isEnabled) g2.composite = AlphaComposite.SrcOver.derive(0.55f)
            g2.font = JBFont.label().asBold()
            val metrics = g2.fontMetrics
            val icon = JBUI.scale(ICON)
            val space = JBUI.scale(7)
            val x = (width - icon - if (compact) 0 else space + metrics.stringWidth(text)) / 2
            drawIcon(g2, x.toDouble(), (height - icon) / 2.0, icon / 16.0)
            if (stands == GridView.BOARD && waiting > 0) drawSign(g2, x + icon.toDouble(), (height - icon) / 2.0, if (getModel().isRollover) colours.hover else colours.ground)
            g2.color = if (marked) colours.onAccent else if (isEnabled) colours.text else colours.quiet
            if (!compact) g2.drawString(text, x + icon + space, (height - metrics.height) / 2 + metrics.ascent)
            if (isFocusOwner) {
                g2.color = if (marked) colours.onAccent else colours.link
                g2.stroke = BasicStroke(JBUIScale.scale(1.5f))
                val inset = JBUI.scale(2)
                g2.drawRoundRect(inset, inset, width - 2 * inset - 1, height - 2 * inset - 1, arc - inset, arc - inset)
            }
            g2.dispose()
        }

        /** The same as on the icon of the tool window, with a rim that keeps it apart from what is [below]. */
        private fun drawSign(g: Graphics2D, x: Double, y: Double, below: Color) {
            for ((colour, size) in listOf(below to SIGN + 3, JBUI.CurrentTheme.IconBadge.WARNING to SIGN)) {
                val across = JBUI.scale(size).toDouble()
                g.color = colour
                g.fill(Ellipse2D.Double(x - across / 2, y - across / 2 + JBUI.scale(1), across, across))
            }
        }

        /** On a field of 16 by 16, in the colour of the text beside it. */
        private fun drawIcon(g: Graphics2D, x: Double, y: Double, unit: Double) {
            fun box(left: Double, top: Double, width: Double, height: Double) =
                g.draw(RoundRectangle2D.Double(x + left * unit, y + top * unit, width * unit, height * unit, 2.5 * unit, 2.5 * unit))
            fun lines(left: Double, right: Double, vararg tops: Double) = tops.forEach {
                g.draw(Path2D.Double().apply { moveTo(x + left * unit, y + it * unit); lineTo(x + right * unit, y + it * unit) })
            }
            g.stroke = BasicStroke((1.5 * unit).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            when (stands) {
                GridView.PANES -> for (left in listOf(1.5, 9.0)) for (top in listOf(1.5, 9.0)) box(left, top, 5.5, 5.5)
                GridView.BOTH -> { box(1.5, 1.5, 5.5, 5.5); box(1.5, 9.0, 5.5, 5.5); box(9.5, 1.5, 5.0, 13.0) }
                GridView.BOARD -> { lines(5.5, 14.5, 3.0, 8.0, 13.0); lines(1.75, 2.0, 3.0, 8.0, 13.0) }
            }
        }
    }

    companion object {
        /** In unscaled pixels. */
        private const val HEIGHT = 30
        private const val PART_WIDTH = 92
        private const val COMPACT_WIDTH = 38

        /** To the title on its left. */
        private const val MARGIN = 8
        private const val GAP = 2
        private const val ARC = 11
        private const val ICON = 16
        private const val SIGN = 7

        /** In milliseconds. */
        private const val MOVE_TIME = 260
        private const val FRAME_TIME = 8

        /** How much white a light theme lays over the title bar of a window that is not in use. */
        const val VEIL = 30 / 255.0

        /** The colour of the mark: that of the main buttons, dark enough to be readable under the veil as well. */
        fun underVeil(colours: BoardColours): Color {
            if (ColorUtil.isDark(colours.panel)) return colours.accent
            return generateSequence(colours.accent) { ColorUtil.mix(it, Color.BLACK, 0.04) }.take(30)
                .firstOrNull { BoardColours.contrast(colours.onAccent, ColorUtil.mix(it, Color.WHITE, VEIL)) >= BoardColours.READABLE } ?: colours.accent
        }
    }
}
