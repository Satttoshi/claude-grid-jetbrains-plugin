package dev.claudegrid.ui

import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.ui.JBColor
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.GraphicsUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import dev.claudegrid.board.BoardColours
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.event.ItemEvent
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.ButtonGroup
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

/**
 * The large switch between the panes and the board, only there while the board is switched on. Its parts are radio buttons,
 * so the arrow keys and screen readers know them; a click does not take the focus from where the user is typing.
 */
class ViewSwitch(private val moves: () -> Boolean, private val choose: (GridView) -> Unit) : JPanel(null) {
    private val parts = GridView.entries.map(::Part)
    private val track = Track()
    private var colours: BoardColours? = null
    private var view: GridView? = null

    /** Where the mark is: 0 is the first part, 2 the last. */
    private var mark = 0.0
    private var movement: Timer? = null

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

    override fun updateUI() {
        super.updateUI()
        colours = null
    }

    override fun getPreferredSize() = Dimension(JBUI.scale(PART_WIDTH * 3 + 2 * GAP), JBUI.scale(HEIGHT + 2 * MARGIN))

    override fun doLayout() {
        val wide = min(preferredSize.width, width - JBUI.scale(2 * MARGIN))
        track.setBounds((width - wide) / 2, JBUI.scale(MARGIN), wide, JBUI.scale(HEIGHT))
    }

    override fun paintComponent(g: Graphics) {
        g.color = JBColor.border()
        g.fillRect(0, height - 1, width, 1)
    }

    /** The groove with the mark that slides to the chosen part. */
    private inner class Track : JPanel(null) {
        init {
            isOpaque = false
        }

        private val partWidth get() = (width - 2 * JBUI.scale(GAP)) / parts.size.toDouble()

        override fun doLayout() {
            val gap = JBUI.scale(GAP)
            parts.forEachIndexed { at, part -> part.setBounds(gap + (at * partWidth).roundToInt(), gap, partWidth.roundToInt(), height - 2 * gap) }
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
            g2.color = colours.accent
            g2.fill(RoundRectangle2D.Double(gap + mark * partWidth, gap, partWidth, height - 2 * gap, arc - gap, arc - gap))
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
            val means = super.getToolTipText() ?: return null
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
            g2.font = JBFont.label().biggerOn(1f).asBold()
            val metrics = g2.fontMetrics
            val icon = JBUI.scale(ICON)
            val space = JBUI.scale(8)
            // In a very narrow window the name is what counts.
            val withIcon = icon + space + metrics.stringWidth(text) + JBUI.scale(12) <= width
            var x = (width - metrics.stringWidth(text) - if (withIcon) icon + space else 0) / 2
            if (withIcon) {
                drawIcon(g2, x.toDouble(), (height - icon) / 2.0, icon / 16.0)
                x += icon + space
            }
            g2.drawString(text, x, (height - metrics.height) / 2 + metrics.ascent)
            if (isFocusOwner) {
                g2.color = if (marked) colours.onAccent else colours.link
                g2.stroke = BasicStroke(JBUIScale.scale(1.5f))
                val inset = JBUI.scale(3)
                g2.drawRoundRect(inset, inset, width - 2 * inset - 1, height - 2 * inset - 1, arc - inset, arc - inset)
            }
            g2.dispose()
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

    private companion object {
        /** In unscaled pixels. */
        const val HEIGHT = 36
        const val PART_WIDTH = 116
        const val MARGIN = 8
        const val GAP = 3
        const val ARC = 12
        const val ICON = 16

        /** In milliseconds. */
        const val MOVE_TIME = 260
        const val FRAME_TIME = 8
    }
}
