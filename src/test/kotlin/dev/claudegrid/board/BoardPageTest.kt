package dev.claudegrid.board

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BoardPageTest {
    private val draft = "</script><script>alert(1)</script> \$1"
    private val first = JsonObject().apply { addProperty("draft", draft) }

    @Test
    fun `what the user typed cannot become part of the page`() {
        val page = BoardPage.html(first, "send(message)")
        assertFalse(page.contains("<script>alert"))
        assertTrue(page.contains("\\u003c/script>\\u003cscript>alert(1)"))
        assertFalse(BoardPage.tell(first).contains("<"))
    }

    @Test
    fun `the page knows the plugin before its own script runs, and cannot load anything`() {
        val page = BoardPage.html(first, "send(message)")
        val policy = page.indexOf("default-src 'none'")
        assertTrue(policy in 0 until page.indexOf("window.claudeGrid={version"))
        assertTrue(page.indexOf("window.claudeGrid={version") < page.indexOf("<script type=\"module\""))
        assertFalse(Regex("(src|href)=\"?https?:").containsMatchIn(page))
    }

    @Test
    fun `besides itself the page gets only slides and pictures`() {
        val policy = BoardPage.html(first, "send(message)").substringAfter("Content-Security-Policy\" content=\"").substringBefore('"')
        val others = policy.split("; ").filter { "http" in it }
        val slides = "http://127.0.0.1:*/api/claude-grid/slides/"
        assertEquals(listOf("img-src $slides http://127.0.0.1:*/api/claude-grid/pictures/", "media-src $slides"), others)
    }

    @Test
    fun `page and plugin speak the same version`() {
        val bridge = File("board/src/bridge.ts").readText()
        assertEquals("export const VERSION = ${BoardPage.VERSION};", Regex("export const VERSION = .*").find(bridge)?.value)
        assertEquals("a text names a picture the same way", "export const PICTURE = /${Pictures.PATTERN}/;", Regex("export const PICTURE = .*").find(bridge)?.value)
        assertEquals("and what stands for it as well", "export const MENTION = /${Pictures.MENTION_PATTERN}/;", Regex("export const MENTION = .*").find(bridge)?.value)
        val colours = Regex("COLOURS = \\[(.*?)]").find(bridge)!!.groupValues[1].split(",").map { it.trim(' ', '\'') }
        val black = java.awt.Color.BLACK
        assertEquals(colours.toSet(), BoardColours(black, black, black, black, black, black, black, black, black, black, black, black).byName().keys)
    }
}
