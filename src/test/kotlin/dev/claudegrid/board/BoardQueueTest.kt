package dev.claudegrid.board

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class BoardQueueTest {
    private fun order(wanted: String, vararg needs: String) = BoardQueue.inOrder(
        wanted.split(' '), needs.map { it.split(" after ") }.groupBy({ it[0] }, { it[1] }).mapValues { it.value.toSet() },
    ).joinToString(" ")

    @Test
    fun `what is needed is pulled up, everything else stays`() {
        assertEquals("a b c d", order("a b c d"))
        assertEquals("a d b c", order("a b c d", "b after d"))
        assertEquals("it comes first anyway", "a b c d", order("a b c d", "d after a"))
        assertEquals("through others as well", "d c a b", order("a b c d", "a after c", "c after d"))
        assertEquals("in the order of the user", "b d a c", order("a b c d", "a after d", "a after b"))
        assertEquals("what is not there is no reason", "a b", order("a b", "a after x"))
    }

    @Test
    fun `a circle does not hold anything up`() {
        assertEquals(setOf("a", "b", "c"), order("a b c", "a after b", "b after a").split(' ').toSet())
        val needs = mapOf("a" to setOf("b"), "b" to setOf("c"))
        assertTrue(BoardQueue.needs("a", "c", needs))
        assertFalse(BoardQueue.needs("c", "a", needs))
        assertFalse(BoardQueue.needs("a", "x", needs + ("c" to setOf("a"))))
    }

    @Test
    fun `only links that were asked for are taken from an answer`() {
        fun read(vararg links: String) = LinkFinder.read(
            JsonParser.parseString("""{"links":[${links.joinToString(",")}]}""").asJsonObject, new = setOf("3"), waiting = setOf("1", "3"), all = setOf("1", "2", "3"),
        )
        fun link(task: Any, kind: String, other: Any, why: String = "both\\n change it.") = """{"task":$task,"kind":"$kind","other":$other,"why":"$why"}"""
        assertEquals(listOf(TaskLink("3", "2", false, "both change it"), TaskLink("1", "3", true, "both change it")), read(link(3, "after", 2), link(1, "apart", 3)))
        assertEquals("a task that has begun waits for nothing", emptyList<TaskLink>(), read(link(2, "after", 3)))
        assertEquals("they were compared before", emptyList<TaskLink>(), read(link(1, "after", 2)))
        assertEquals(emptyList<TaskLink>(), read(link(3, "after", 3), link(3, "after", 9), link(3, "maybe", 1), "7"))
        assertEquals(160, read(link(3, "after", 1, "x".repeat(500))).single().why.length)
    }

    @Test
    fun `an answer of Claude Code is read in both of its forms`() {
        assertEquals("""{"links":[]}""", LinkFinder.answerIn("""{"type":"result","result":"","structured_output":{"links":[]}}""").toString())
        assertEquals("""{"links":[]}""", LinkFinder.answerIn("""{"type":"result","result":"{\"links\":[]}"}""").toString())
        assertNull(LinkFinder.answerIn("""{"type":"result","is_error":true,"result":"Please run /login"}"""))
        assertNull(LinkFinder.answerIn("command not found"))
    }

    @Test
    fun `claude is found where the shell would find it`() {
        val root = Files.createTempDirectory("claude-grid-path")
        try {
            fun program(path: String) = root.resolve(path).also { Files.createDirectories(it.parent); Files.writeString(it, ""); it.toFile().setExecutable(true) }
            Files.createDirectories(root.resolve("a/claude"))
            Files.writeString(Files.createDirectories(root.resolve("b")).resolve("claude"), "not a program")
            val folders = listOf("missing", "a", "b", "c", "d").map(root::resolve)
            assertNull(LinkFinder.find("claude", folders, listOf("")))
            val third = program("c/claude")
            program("d/claude")
            assertEquals(third, LinkFinder.find("claude", folders, listOf("")))
            val windows = program("c/claude.cmd")
            assertEquals("a shell script is nothing Windows can start", windows, LinkFinder.find("claude", folders, listOf(".exe", ".cmd", "")))
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
