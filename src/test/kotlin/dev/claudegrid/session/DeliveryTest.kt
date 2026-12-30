package dev.claudegrid.session

import dev.claudegrid.api.ApiFiles
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which prompt confirms a message. How Claude Code changes a text was tried with 2.1.358. */
class DeliveryTest {
    private val long = "The red ones, too.\n\nOther agents may have worked in this folder since your report: look at what is there."

    @Test
    fun `the same text confirms it, however it is spaced`() {
        assertTrue(Delivery("Go on").isIn("Go on"))
        assertTrue(Delivery(long).isIn(long.replace("\n", "\r\n") + "  "))
        assertTrue(Delivery("a\tb \n").isIn("a    b"))
        assertTrue("an accent can be written in two ways", Delivery("u\u0308ber\u200b den Zaun").isIn("\u00fcber den Zaun"))
    }

    @Test
    fun `a long text is marked as pasted`() =
        assertTrue(Delivery(long).isIn("\n\n<pasted_content id=\"3830\">\n$long\n</pasted_content id=\"3830\">\n"))

    @Test
    fun `what was in the input line before does not matter`() = assertTrue(Delivery(long).isIn("my draft $long"))

    @Test
    fun `another prompt does not confirm it`() {
        assertFalse(Delivery(long).isIn("What have you changed so far?"))
        assertFalse(Delivery(long).isIn(""))
        assertFalse(Delivery(long).isIn("The red ones, too."))
        assertFalse("a few words can be in any prompt", Delivery("Go on").isIn("Go on with the docs instead"))
    }

    @Test
    fun `a claude that was started for it gets another text, or fetches it`() {
        val delivery = Delivery("Go on", "It was closed. Go on", way = Delivery.Way.STARTED)
        assertTrue(delivery.isIn("It was closed. Go on"))
        assertTrue(delivery.isIn(ApiFiles.FETCH_TASK_PROMPT))
        assertFalse(delivery.isIn("Go on"))
        assertFalse(Delivery("Go on").isIn(ApiFiles.FETCH_TASK_PROMPT))
    }
}
