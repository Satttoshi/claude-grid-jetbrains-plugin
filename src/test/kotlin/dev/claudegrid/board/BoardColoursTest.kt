package dev.claudegrid.board

import com.intellij.ui.ColorUtil
import dev.claudegrid.board.BoardColours.Companion.READABLE
import dev.claudegrid.board.BoardColours.Companion.contrast
import dev.claudegrid.ui.ViewSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color

/** Whatever the theme says, the board has to be readable. The colours are those of the themes in 2026.2. */
class BoardColoursTest {
    private val themes = mapOf(
        "Darcula" to "3c3f41 2b2b2b 323232 bbbbbb 8c8c8c 365880 bbbbbb 589df6 73bd79 ff6464 464a4d",
        "IntelliJ" to "f2f2f2 ffffff d1d1d1 000000 808080 528cc7 ffffff 2470b3 1f7a38 c7222d edf5fc",
        "Light" to "f7f8fa ffffff ebecf0 000000 818594 3574f0 ffffff 315fbd 1f7a38 db3b4b edf3ff",
        "Dark" to "2b2d30 1e1f22 1e1f22 dfe1e5 6f737a 3574f0 ffffff 6b9bfa 73bd79 db5c5c 393b40",
        "High Contrast" to "000000 000000 c4c4c4 ffffff e0861f 1aebff 000000 d2f53c 73bd79 fa3232 16ffffff",
        "Islands Dark" to "191a1c 191a1c 26282c d1d3d9 73767c 3871e1 ffffff 71a1fe 73bd79 f57e84 16ffffff",
        "Islands Light" to "ffffff ffffff e9eaee 000000 73767c 3871e1 ffffff 2f5eb9 1f7a38 c54e58 08000000",
        "Islands Darcula" to "2b2b2b 2b2b2b 404040 bbbbbb 828282 365880 bbbbbb 589df6 73bd79 db5c5c 393b40",
    ).mapValues { (_, words) ->
        val (panel, ground, line, text, quiet) = words.split(" ").map(::colour)
        val (accent, onAccent, link, good, bad) = words.split(" ").drop(5).map(::colour)
        val idea = if (ColorUtil.isDark(panel)) "e5b04b" else "8f5f00"
        BoardColours(panel, ground, line, text, quiet, accent, onAccent, link, good, bad, colour(idea), colour(words.substringAfterLast(" ")))
    }

    private fun colour(hex: String) = if (hex.length == 8) Color(hex.toLong(16).toInt(), true) else Color(hex.toInt(16))

    @Test
    fun `text can be read on everything it stands on`() = themes.forEach { (name, c) ->
        for ((what, colour) in c.byName().filterKeys { it in setOf("text", "quiet", "link", "good", "bad", "idea") }) {
            for ((where, behind) in c.byName().filterKeys { it in setOf("panel", "ground", "hover") }) {
                assertTrue("$name: $what on $where is ${contrast(colour, behind)}", contrast(colour, behind) >= READABLE)
            }
        }
        assertTrue("$name: the main button", contrast(c.onAccent, c.accent) >= READABLE)
        val mark = ViewSwitch.underVeil(c)
        assertTrue("$name: the switch", contrast(c.onAccent, mark) >= READABLE)
        if (!ColorUtil.isDark(c.panel)) {
            assertTrue("$name: the switch in a window not in use", contrast(c.onAccent, ColorUtil.mix(mark, Color.WHITE, ViewSwitch.VEIL)) >= READABLE)
        }
    }

    @Test
    fun `the open task, borders and the row under the pointer can be told from the panel`() = themes.forEach { (name, c) ->
        assertTrue("$name: ground", contrast(c.ground, c.panel) >= 1.05)
        assertTrue("$name: hover", contrast(c.hover, c.panel) >= 1.05)
        assertTrue("$name: line", minOf(contrast(c.line, c.panel), contrast(c.line, c.ground)) >= 1.2)
    }

    @Test
    fun `a project can have colours of its own, which are readable as well`() {
        val own = themes.getValue("Dark").with(mapOf("accent" to colour("aa3377"), "text" to colour("202020")))
        assertEquals(colour("aa3377"), own.accent)
        assertEquals(themes.getValue("Dark").ground, own.ground)
        assertTrue(contrast(own.text, own.panel) >= READABLE)
    }

    @Test
    fun `colours that are good stay as they are`() {
        assertEquals(colour("dfe1e5"), themes.getValue("Dark").text)
        assertEquals(colour("1e1f22"), themes.getValue("Dark").ground)
        assertEquals(21.0, contrast(Color.BLACK, Color.WHITE), 0.01)
    }
}
