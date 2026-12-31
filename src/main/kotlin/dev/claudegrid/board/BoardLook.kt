package dev.claudegrid.board

import com.google.gson.JsonObject
import com.intellij.ide.RemoteDesktopService
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.intellij.util.ui.UIUtil
import java.awt.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The colours of the board, from those of a theme. Themes are made for the IDE's own components, so they are not enough
 * as they are: in some, fields and panels have the same colour, borders can hardly be seen, or grey text is too pale.
 */
class BoardColours(
    panel: Color, ground: Color, line: Color, text: Color, quiet: Color, accent: Color, onAccent: Color, link: Color,
    good: Color, bad: Color, idea: Color, hover: Color,
) {
    val panel = opaque(panel, Color.BLACK)

    /** Behind fields and the open task; always a little different from the panel. */
    val ground = opaque(ground, this.panel).let { if (contrast(it, this.panel) < 1.05) mix(this.panel, text, 0.045) else it }
    val hover = opaque(hover, this.panel).let { if (contrast(it, this.panel) < 1.05) mix(this.panel, text, 0.08) else it }

    /** Borders are seen on both of them. */
    val line = opaque(line, this.panel).let { if (min(contrast(it, this.panel), contrast(it, this.ground)) < 1.3) mix(this.panel, text, 0.16) else it }
    val accent = opaque(accent, this.panel)
    val onAccent = readable(onAccent, this.accent)

    private val behind = arrayOf(this.panel, this.ground, this.hover)
    val text = readable(text, *behind)
    val quiet = readable(quiet, *behind)
    val link = readable(link, *behind)
    val good = readable(good, *behind)
    val bad = readable(bad, *behind)

    /** Of what the user has not approved yet, so that it is not taken for something that is. */
    val idea = readable(idea, *behind)

    /** With the colours a project has [own] ones for. They have to be readable as well. */
    fun with(own: Map<String, Color>) = if (own.isEmpty()) this else BoardColours(
        own["panel"] ?: panel, own["ground"] ?: ground, own["line"] ?: line, own["text"] ?: text, own["quiet"] ?: quiet,
        own["accent"] ?: accent, own["on-accent"] ?: onAccent, own["link"] ?: link, own["good"] ?: good, own["bad"] ?: bad,
        own["idea"] ?: idea, own["hover"] ?: hover,
    )

    /** By the names the page knows, see `COLOURS` in board/src/bridge.ts. */
    fun byName(): Map<String, Color> = mapOf(
        "ground" to ground, "panel" to panel, "line" to line, "text" to text, "quiet" to quiet, "accent" to accent,
        "on-accent" to onAccent, "link" to link, "good" to good, "bad" to bad, "idea" to idea,
        "hover" to hover,
    )

    companion object {
        /** What WCAG asks for normal text. */
        const val READABLE = 4.5

        fun ofTheme() = BoardColours(
            panel = JBUI.CurrentTheme.ToolWindow.background(),
            ground = EditorColorsManager.getInstance().globalScheme.defaultBackground.takeIf { ColorUtil.isDark(it) == isDark() }
                ?: UIUtil.getTextFieldBackground(),
            line = JBColor.border(),
            text = UIUtil.getLabelForeground(),
            quiet = UIUtil.getContextHelpForeground(),
            accent = JBUI.CurrentTheme.Button.defaultButtonColorStart(),
            onAccent = JBColor.namedColor("Button.default.foreground", JBColor(0xFFFFFF, 0xFFFFFF)),
            link = JBUI.CurrentTheme.Link.Foreground.ENABLED,
            // The themes have no common green: one of them says purple.
            good = JBColor(0x1F7A38, 0x73BD79),
            bad = NamedColorUtil.getErrorForeground(),
            idea = JBColor(0x8F5F00, 0xE5B04B),
            hover = JBUI.CurrentTheme.List.Hover.background(true),
        )

        fun isDark() = ColorUtil.isDark(JBUI.CurrentTheme.ToolWindow.background())

        /** The same colour, moved towards white or black until it can be read on all of [behind]. */
        fun readable(colour: Color, vararg behind: Color): Color {
            val start = opaque(colour, behind.first())
            fun worst(c: Color) = behind.minOf { contrast(c, it) }
            val end = if (worst(Color.WHITE) > worst(Color.BLACK)) Color.WHITE else Color.BLACK
            return (0..20).map { mix(start, end, it / 20.0) }.firstOrNull { worst(it) >= READABLE } ?: end
        }

        /** From 1 (the same) to 21 (black on white), as WCAG defines it. */
        fun contrast(a: Color, b: Color): Double {
            val (dark, light) = luminance(a).let { la -> luminance(b).let { lb -> min(la, lb) to max(la, lb) } }
            return (light + 0.05) / (dark + 0.05)
        }

        private fun luminance(c: Color): Double {
            fun part(value: Int) = (value / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
            return 0.2126 * part(c.red) + 0.7152 * part(c.green) + 0.0722 * part(c.blue)
        }

        private fun mix(from: Color, to: Color, share: Double): Color {
            fun part(a: Int, b: Int) = Math.round(a + (b - a) * share).toInt()
            return Color(part(from.red, to.red), part(from.green, to.green), part(from.blue, to.blue))
        }

        /** Some themes give colours as a shade over what is below. */
        private fun opaque(colour: Color, below: Color): Color = mix(below, colour, colour.alpha / 255.0)
    }
}

/** What the page needs to look like the IDE around it (`Look` in board/src/bridge.ts). */
object BoardLook {
    fun of(colours: BoardColours): JsonObject = JsonObject().apply {
        val font = JBFont.label()
        addProperty("dark", BoardColours.isDark())
        add("colours", JsonObject().apply { colours.byName().forEach { (name, colour) -> addProperty(name, "#" + ColorUtil.toHex(colour)) } })
        addProperty("font", font.family)
        addProperty("mono", EditorColorsManager.getInstance().globalScheme.editorFontName)
        // The browser follows the zoom of the IDE by itself.
        addProperty("size", font.size2D / JBUIScale.scale(1f))
        // Whether the user wants less movement is a setting of the system, which the page knows. Over a remote connection
        // movement only stutters.
        addProperty("still", RemoteDesktopService.isRemoteSession())
    }
}
