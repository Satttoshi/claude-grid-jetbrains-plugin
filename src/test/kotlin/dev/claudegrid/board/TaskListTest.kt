package dev.claudegrid.board

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/** The list belongs to whoever edits it: the board reads what people type, and changes nothing but the task it is about. */
class TaskListTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val files by lazy { TaskFiles(folder.root.toPath().resolve("TASKS.md")) }

    private val sample = """
        |# Tasks
        |
        |- [ ] not below a category
        |
        |## Garden
        |
        |- [ ] Water the roses
        |  The red ones first.
        |
        |  - a point of the idea
        |  > 2026-01-02, blocked: no water
        |* a line without a box
        |
        |Some words between.
        |
        |```
        |## no heading
        |- [ ] no task
        |```
        |
        |## Pond & bridge ##
        |
        |- [ ] Louder frogs
        |
        |### Not a category
        |
        |## Shed
        |""".trimMargin()

    private fun approve(list: TaskList, task: ListedTask, number: Int) = list.replace(task, task.approve(number))
    private fun add(list: TaskList, place: String, text: String) = list.add(ListedTask(place, TaskState.IDEA, TaskList.clean(text)))

    @Test
    fun `the fingerprint does not depend on how the lines are broken`() {
        assertEquals("aa4a7c6b", TaskList.fingerprint("Let the wolves howl far away"))
        assertEquals("aa4a7c6b", TaskList.fingerprint("  Let the wolves\n\thowl\u00a0far   away\n"))
    }

    @Test
    fun `reads what somebody typed`() {
        val (first, second, third) = TaskList(sample).tasks
        assertEquals("Water the roses\nThe red ones first.\n\n- a point of the idea", first.text)
        assertEquals(listOf("2026-01-02, blocked: no water"), first.notes)
        assertEquals(Triple("Garden", TaskState.IDEA, "a line without a box"), Triple(second.place, second.state, second.text))
        assertEquals("Pond & bridge" to "Louder frogs", third.place to third.text)
        assertEquals(3, TaskList(sample).tasks.size)
        assertEquals(sample, TaskList(sample).toString())
    }

    @Test
    fun `a change touches only its task`() {
        val list = TaskList(sample)
        val second = list.tasks[1]
        assertEquals(sample, approve(list, second, 1).toString().replace("- [!] a line without a box <!-- 1 ok=${second.fingerprint} -->", "* a line without a box"))
    }

    @Test
    fun `only an approval counts as approved, and only for its text`() {
        TaskList("## Shed\n\n- [!] typed by hand\n").tasks.single().let { assertEquals(TaskState.IDEA to true, it.state to it.changed) }
        val approved = approve(TaskList(sample), TaskList(sample).tasks.last(), 4).toString()
        assertEquals(TaskState.READY, TaskList(approved).tasks.last().state)
        TaskList(approved.replace("Louder", "Fewer")).tasks.last().let { assertEquals(TaskState.IDEA to true, it.state to it.changed) }
    }

    @Test
    fun `awkward texts come back as they were`() {
        var list = TaskList("## Shed\n")
        for (text in listOf("One\n# not a heading\n## Garden\n- [x] not a task", "Two\n```\n  code\n```\nend", "Umlaute äöü – ✓", "[x] a box", "- [ ] a task in a task")) {
            list = add(TaskList(list.toString()), "Shed", text)
            assertEquals(text, TaskList(list.toString()).tasks.last().text)
        }
        list = add(list, "Shed", "Quote\n> said <!-- 9 -->")
        TaskList(list.toString()).tasks.last().let { assertTrue(it.notes.isEmpty()); assertNull(it.number) }
        assertEquals(6, TaskList(list.toString()).tasks.size)
        assertThrows(BoardProblem::class.java) { TaskList.clean(" \n ") }
    }

    @Test
    fun `a copied line is a new idea, and the same idea twice has two keys`() {
        val row = "- [!] One <!-- 3 ok=${TaskList.fingerprint("One")} -->"
        val copied = TaskList("## Shed\n$row\n$row\n").tasks
        assertEquals(listOf(TaskState.READY, TaskState.IDEA), copied.map { it.state })
        assertEquals(3, TaskList("## Shed\n- [ ] same\n- [ ] same\n- [ ] same\n").tasks.map { it.key }.toSet().size)
    }

    @Test
    fun `a task moves to another category and keeps its approval`() {
        val list = approve(TaskList(sample), TaskList(sample).tasks.last(), 4)
        val task = list.tasks.last()
        val moved = TaskList(list.replace(task, task.copy(place = "Shed", text = "Louder frogs\n\nat night").approve(4)).toString())
        moved.tasks.last().let { assertEquals(listOf("Shed", TaskState.READY, "Louder frogs\n\nat night", 4), listOf(it.place, it.state, it.text, it.number)) }
        assertEquals(3, moved.tasks.size)
    }

    @Test
    fun `categories are the headings`() {
        val list = TaskList(sample).addPlace("  Tool   box ")
        assertEquals(listOf("Garden", "Pond & bridge", "Shed", "Tool box"), list.places.map { it.name })
        for (name in listOf("SHED", "", "# x", "x #", "a <!-- b", "x".repeat(41))) assertThrows(name, BoardProblem::class.java) { list.addPlace(name) }
        val less = list.removePlace(list.place("pond & BRIDGE")!!)
        assertEquals(listOf("Garden", "Shed", "Tool box"), less.places.map { it.name })
        assertTrue("Some words between." in less.toString())
        assertThrows(BoardProblem::class.java) { TaskList("## Shed\n- [~] Paint it <!-- 1 -->\n## Garden\n").let { it.removePlace(it.places.first()) } }
        assertThrows(BoardProblem::class.java) { TaskList("## Shed\n").let { it.removePlace(it.places.single()) } }
    }

    @Test
    fun `a category can have a note for agents`() {
        val list = TaskList(sample)
        fun changed(from: TaskList, name: String, note: String) = TaskList(from.note(from.place(name)!!, note).toString())
        val noted = changed(changed(list, "Garden", "Beds:\n\n- [ ] not a task\n## nor a heading"), "Shed", "The key hangs inside.")
        assertEquals("Beds:\n\n- [ ] not a task\n## nor a heading", noted.place("Garden")!!.note)
        assertEquals("The key hangs inside.", noted.place("Shed")!!.note)
        assertEquals(list.tasks.map { it.text }, noted.tasks.map { it.text })
        assertEquals("Another one", changed(noted, "Garden", "Another one").place("Garden")!!.note)
        assertEquals("taking them away leaves nothing behind", sample, changed(changed(noted, "Garden", ""), "Shed", " ").toString())
        assertEquals("", list.place("Garden")!!.note)

        val filled = add(noted, "Shed", "Paint it").toString()
        assertTrue(filled, filled.endsWith("## Shed\n\n> The key hangs inside.\n\n- [ ] Paint it\n"))
        assertEquals("## Shed\n\n> Dry\n\n- [ ] Paint it\n", TaskList("## Shed\n- [ ] Paint it\n").let { it.note(it.places.single(), "Dry") }.toString())
    }

    private fun write(text: String) { Files.writeString(files.list, text) }

    @Test
    fun `what is done goes to the archive, which keeps its numbers`() {
        write("# Tasks\n\n## Garden\n\n- [x] Water <!-- 7 ok=1 -->\n  far away\n  > 2026-01-01, done: It is wet.\n\n## Shed\n\n- [ ] Paint it\n- [X] typed by hand\n- [!] Lock it <!-- 3 ok=0 -->\n")
        files.writeAndArchive(files.read(), "2026-01-02")
        assertEquals("# Tasks\n\n## Garden\n\n## Shed\n\n- [ ] Paint it\n- [!] Lock it <!-- 3 ok=0 -->\n", Files.readString(files.list))
        val (water, byHand) = files.readArchive().tasks
        assertEquals(listOf("Garden", 7, "Water\nfar away", listOf("2026-01-01, done: It is wet.", "2026-01-02, accepted")), listOf(water.place, water.number, water.text, water.notes))
        assertEquals("Shed" to "typed by hand", byHand.place to byHand.text)
        assertEquals("a number is never given twice", 8, files.nextNumber(files.read()))
        val before = Files.readString(files.archive)
        files.writeAndArchive(files.read(), "2026-01-03")
        assertEquals("nothing new, nothing written", before, Files.readString(files.archive))
    }

    @Test
    fun `a task is not doubled if the list could not be written after the archive`() {
        write("## Garden\n\n- [x] Water <!-- 7 ok=1 -->\n")
        val list = files.read()
        files.writeAndArchive(list, "2026-01-02")
        write(list.toString())
        files.writeAndArchive(files.read(), "2026-01-03")
        assertEquals(1, files.readArchive().tasks.size)
        assertTrue(files.read().tasks.isEmpty())
    }

    @Test
    fun `what comes back from the archive is as it was before`() {
        val before = "# Tasks\n\n## Garden\n\n- [?] Water <!-- 7 ok=1 -->\n  far away\n  > 2026-01-01, done: It is wet.\n\n## Shed\n"
        write(before.replace("[?]", "[x]"))
        files.writeAndArchive(files.read(), "2026-01-02")
        val water = files.readArchive().tasks.single()
        assertEquals("2026-01-02", water.acceptedOn)
        files.write(files.read().bringBack(water))
        files.removeArchived(water)
        assertEquals(before, Files.readString(files.list))
        assertTrue(files.readArchive().tasks.isEmpty())
        assertEquals("one that was moved there by hand", listOf("2026-01-01, done: It is wet."), water.notAccepted().notAccepted().notes)
        assertEquals("a category that is gone comes back, too", "## Shed\n\n## Garden\n\n- [?] Water <!-- 7 ok=1 -->\n  far away\n  > 2026-01-01, done: It is wet.\n", TaskList("## Shed\n").bringBack(water).toString())
    }

    @Test
    fun `line ends and the mark at the start of the file stay`() {
        write("\uFEFF## Garden\r\n\r\n- [ ] Water\r\n\r\n## Shed\r\n")
        val list = files.read()
        files.write(approve(list, list.tasks.single(), 1))
        assertEquals("\uFEFF## Garden\r\n\r\n- [!] Water <!-- 1 ok=${TaskList.fingerprint("Water")} -->\r\n\r\n## Shed\r\n", Files.readString(files.list))
    }

    @Test
    fun `a project without a list gets one with the first change`() {
        val list = files.read()
        assertFalse(Files.exists(files.list))
        assertEquals(listOf("General"), list.places.map { it.name })
        assertTrue(list.tasks.isEmpty())
        files.write(add(list, "General", "Begin"))
        assertEquals("Begin", files.read().tasks.single().text)
        Files.list(folder.root.toPath()).use { all -> assertEquals(listOf("TASKS.md"), all.map { it.fileName.toString() }.toList()) }
    }

    @Test
    fun `the settings of a project stay in the project`() {
        val root = folder.newFolder("project").toPath()
        val file = root.resolve(BoardSettings.FILE)
        Files.createDirectories(file.parent)
        fun read(json: String): BoardSettings { Files.writeString(file, json); return BoardSettings.read(root) }
        fun name(path: Path) = root.relativize(path).toString().replace('\\', '/')

        Files.deleteIfExists(file)
        BoardSettings.read(root).let { assertEquals(".claude-grid/TASKS.md" to ".claude-grid/instructions.md", name(it.tasks) to name(it.instructions)) }
        assertEquals(".claude-grid/report.md", name(BoardSettings.read(root).report))
        read("""{"tasks":"docs/tasks.md","instructions":"docs/agents.md","report":"docs/reports.md","colours":{"dark":{"accent":"#112233"}}}""").let {
            assertNull(it.problem)
            assertEquals("docs/tasks.md" to "docs/agents.md", name(it.tasks) to name(it.instructions))
            assertEquals("docs/reports.md", name(it.report))
            assertEquals(0x112233, it.colours(dark = true).getValue("accent").rgb and 0xffffff)
            assertTrue(it.colours(dark = false).isEmpty())
        }
        val outside = folder.root.toPath().resolve("other.md").toString().replace("\\", "/")
        for (json in listOf("""{"tasks":"../other.md"}""", """{"report":"../other.md"}""", """{"tasks":"$outside"}""", """{"tasks":".git/hooks/pre-commit"}""", """{"tasks":7.5}""", "[", """{"colours":{"dark":{"accent":"red"}}}""")) {
            assertTrue(json, read(json).problem != null)
        }
    }
}
