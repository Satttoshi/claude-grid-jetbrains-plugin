package dev.claudegrid.board

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.replaceService
import dev.claudegrid.api.Caller
import dev.claudegrid.api.GridApi
import dev.claudegrid.api.GridApiTestCase
import dev.claudegrid.api.GridHttpHandler
import dev.claudegrid.api.string
import dev.claudegrid.session.BOARD_OWNER
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.ConversationTracker
import dev.claudegrid.session.FakeTerminal
import dev.claudegrid.session.SessionStatus
import dev.claudegrid.session.SlideFiles
import dev.claudegrid.session.Slides
import dev.claudegrid.state.ClaudeGridState
import dev.claudegrid.state.OnAccept
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/** From the idea in the file to the archive, with agents that only pretend. */
class BoardTasksTest : GridApiTestCase() {
    private lateinit var tasks: BoardTasks
    private lateinit var root: Path
    private val list get() = root.resolve(".claude-grid/TASKS.md")
    private val memory get() = ClaudeGridState.getInstance(project).state

    override fun setUp() {
        super.setUp()
        manager.agentControl = false
        manager.restoreIfNeeded()
        root = Files.createTempDirectory("claude-grid-board")
        tasks = BoardTasks.getInstance(project)
        tasks.root = root
        // No test asks the real Claude.
        tasks.askClaude = { _, _ -> error("not here") }
        tasks.compareTimer.initialDelay = 0
        memory.boardLinking = false
        write("## Garden\n\n> The beds are numbered from the gate.\n\n- [ ] Water the roses\n  Only in the evening.\n\n## Shed\n")
        read()
    }

    override fun tearDown() {
        // The platform empties the fields of a test.
        val folder = root
        try {
            manager.questionsAnsweredOnBoard = false
            manager.awayTime = 120_000
            tasks.startTime = 15_000
            settle()
            memory.boardTasks = mutableListOf()
            memory.boardQueue = mutableListOf()
            memory.boardLinks = mutableListOf()
            memory.boardLinking = true
            memory.boardDrafts = mutableMapOf()
            memory.boardAuto = false
            memory.boardOnAccept = OnAccept.ARCHIVE
            memory.boardOnAcceptPrompt = null
            memory.board = false
        } finally {
            super.tearDown()
            folder.toFile().deleteRecursively()
        }
    }

    private fun write(text: String) {
        Files.createDirectories(list.parent)
        Files.writeString(list, text)
    }

    /** Everything that was asked for before is done after this. */
    private fun settle() {
        var done = false
        tasks.ask(JsonObject().apply { addProperty("do", "nothing") }) { done = true }
        PlatformTestUtil.waitWithEventsDispatching("the board does not answer", { done }, 20)
    }

    private fun read() {
        tasks.refresh()
        settle()
    }

    private fun shown(title: String): JsonObject = tasks.picture()!!.getAsJsonArray("tasks").map { it.asJsonObject }.single { it.string("text")!!.startsWith(title) }
    private fun state(title: String) = shown(title).string("state")

    /** What the page asks for. Returns why it was refused. */
    private fun ask(what: String, task: JsonObject? = null, more: String = ""): String? {
        val message = JsonParser.parseString("""{"do":"$what"$more}""").asJsonObject
        task?.let { message.add("key", it["key"]); message.add("seen", it["seen"]) }
        var answer: Result<String?>? = null
        tasks.ask(message) { answer = Result.success(it) }
        PlatformTestUtil.waitWithEventsDispatching("no answer", { answer != null }, 20)
        settle()
        return answer!!.getOrThrow()
    }

    private fun does(what: String, title: String, more: String = "") = assertNull(ask(what, shown(title), more))

    private fun approve(title: String): JsonObject {
        does("approve", title)
        return shown(title)
    }

    private fun start(title: String): ClaudeSession {
        if (state(title) == "idea") approve(title)
        does("start", title)
        return tasks.sessionOf(shown(title).string("key")!!)!!.also { hook(it, "SessionStart"); hook(it, "UserPromptSubmit"); settle() }
    }

    private fun report(agent: ClaudeSession, outcome: String = "done", summary: String = "It is done.", more: String = "") {
        call(Caller.Pane(agent.id), GridApi.REPORT_RESULT, """{"outcome":"$outcome","summary":"$summary"$more}""")
        hook(agent, "Stop")
        settle()
    }

    private fun promptOf(agent: ClaudeSession) = Files.readString(ConversationTracker.promptFile(agent.id))
    private fun line(text: String) = Files.readString(list).lines().single { text in it }

    fun `test a task from the idea to the archive`() {
        val name = shown("Water").string("key")
        assertEquals("idea", state("Water"))
        assertEquals("idea", approve("Water").also { assertEquals("1", it.string("number")) }.let { "idea".takeIf { _ -> it.string("state") == "ready" } })
        assertEquals("the page calls it the same", name, shown("Water").string("key"))

        val agent = start("Water")
        assertEquals("working" to name, state("Water") to shown("Water").string("key"))
        assertEquals("#1 Water the roses" to BOARD_OWNER, agent.name to agent.owner)
        assertFalse("nobody loses the focus", manager.focusedId == agent.id)
        assertTrue(line("Water").startsWith("- [~]"))
        val prompt = promptOf(agent)
        for (part in listOf("task 1 ", "\"Garden\"", "The beds are numbered from the gate.", "Water the roses\nOnly in the evening.", "report_result")) {
            assertTrue(part, part in prompt)
        }

        report(agent, summary = "They are wet.\\n\\nSee bed 3.")
        assertEquals("check" to "They are wet.\n\nSee bed 3.", state("Water") to shown("Water").string("said"))
        assertTrue(line("Water").startsWith("- [?]"))
        assertEquals("in short", "  > ${java.time.LocalDate.now()}, done: They are wet. See bed 3.", line("They are wet"))
        assertTrue("it makes room", agent.minimized)

        does("accept", "Water")
        assertEquals(0 to 1, tasks.picture()!!.let { it.getAsJsonArray("tasks").size() to it["done"].asInt })
        assertFalse("Water" in Files.readString(list))
        assertTrue("They are wet" in Files.readString(list.resolveSibling("ARCHIVE.md")))
        assertEmpty(manager.sessions)
        assertTrue("only for the archive", memory.boardTasks.single().archivedAt > 0)
    }

    fun `test an approval counts only on the computer where it was given`() {
        write("## Garden\n\n- [!] Pull the weeds <!-- 7 ok=${TaskList.fingerprint("Pull the weeds")} -->\n")
        read()
        assertEquals("idea", state("Pull"))
        assertTrue(shown("Pull").string("hint")!!.contains("not by you on this computer"))
        assertNotNull(ask("start", shown("Pull")))
        assertEmpty(manager.sessions)
        val before = Files.readString(list)
        does("approve", "Pull")
        assertEquals("ready", state("Pull"))
        assertEquals("there is nothing to change in the file", before, Files.readString(list))

        write(before.replace("Pull the weeds", "Pull the roses"))
        read()
        assertEquals("idea", state("Pull"))
        assertTrue(shown("Pull").string("hint")!!.contains("changed"))
        write(before.replace("Pull the weeds", "Pull the roses").replace(TaskList.fingerprint("Pull the weeds"), TaskList.fingerprint("Pull the roses")))
        read()
        assertEquals("the file cannot give an approval for another text either", "idea", state("Pull"))
    }

    fun `test tasks an agent has begun with elsewhere start nothing by themselves`() {
        write("## Garden\n\n- [~] Dig a hole <!-- 3 ok=1 -->\n- [?] Fill it <!-- 4 ok=2 -->\n  > 2026-01-01, done: full\n")
        read()
        assertEquals("stuck", state("Dig"))
        assertEquals("check" to "2026-01-01, done: full", state("Fill") to shown("Fill").string("said"))
        assertEmpty(manager.sessions)
        does("back", "Dig")
        assertEquals("putting it back is no approval", "idea", state("Dig"))
        assertEmpty(manager.sessions)
    }

    fun `test an approval is for the text that was seen`() {
        val seen = shown("Water")
        write(Files.readString(list).replace("evening", "morning"))
        assertTrue(ask("approve", seen)!!.contains("in the list"))
        assertTrue(Files.readString(list).contains("- [ ] Water"))
    }

    fun `test new ideas and changed ones`() {
        assertNull(ask("add", more = ""","text":"Paint the door\ngreen","place":"shed","approve":true"""))
        assertEquals(listOf("ready", "Shed", "1"), shown("Paint").let { listOf(it.string("state"), it.string("place"), it.string("number")) })
        assertNull(ask("edit", shown("Paint"), ""","text":"Paint the door blue","place":"Garden""""))
        assertEquals("the user's own change keeps the approval", listOf("ready", "Garden"), shown("Paint").let { listOf(it.string("state"), it.string("place")) })

        val name = shown("Water").string("key")
        assertNull(ask("edit", shown("Water"), ""","text":"Water all flowers","place":"Shed""""))
        assertEquals("idea" to name, state("Water all") to shown("Water all").string("key"))
        does("unapprove", "Paint")
        assertEquals("idea", state("Paint"))
        does("remove", "Paint")
        assertFalse("Paint" in Files.readString(list))
        assertEquals("The task has no text.", ask("add", more = ""","text":" ","place":"Shed","approve":false"""))
        assertNotNull(ask("add", more = ""","text":"x","place":"Pond","approve":false"""))
    }

    fun `test the limit counts for the board as well`() {
        manager.maxParallel = 1
        val first = start("Water")
        assertNull(ask("add", more = ""","text":"Paint","place":"Shed","approve":true"""))
        assertEquals(BUSY, ask("start", shown("Paint")))
        assertEquals("ready", state("Paint"))
        assertSize(1, manager.sessions)
        report(first)
        val second = start("Paint")
        sendBack("Water", "More")
        assertEquals("its agent is free, but no other may work beside", BUSY, ask("start", shown("Water")))
        assertEquals("sent" to 1, state("Water") to manager.activeWorkers.size)
        manager.maxParallel = 2
        does("start", "Water")
        assertEquals("the user allows more", "working" to 2, state("Water") to manager.activeWorkers.size)
        assertTrue(second in manager.activeWorkers)
    }

    fun `test the user can go beyond the limit, but auto mode does not`() {
        val anyway = ""","anyway":true"""
        manager.maxParallel = 1
        report(start("Water"))
        listOf("Paint", "Sweep", "Mow").forEach(::add)
        val first = start("Paint")
        assertEquals(BUSY, ask("start", shown("Sweep"), ""","anyway":false"""))
        does("start", "Sweep", anyway)
        assertEquals("a new agent", listOf("working", "working"), listOf("Paint", "Sweep").map(::state))
        sendBack("Water", "More")
        assertEquals(BUSY, ask("start", shown("Water")))
        does("start", "Water", anyway)
        assertEquals("the one that knows the task", "working" to 3, state("Water") to manager.activeWorkers.size)
        assertEquals("the limit stays as it is", 1 to 3, tasks.picture()!!.getAsJsonObject("agents").let { it["limit"].asInt to it["active"].asInt })

        auto(true)
        assertEquals("ready", state("Mow"))
        report(first)
        assertEquals("two are still at work", "ready" to 2, state("Mow") to manager.activeWorkers.size)
        manager.sessions.filter { it.status.active }.forEach { hook(it, "SessionStart"); hook(it, "UserPromptSubmit"); report(it) }
        assertEquals("now there is room", "working" to 1, state("Mow") to manager.activeWorkers.size)
    }

    fun `test the limit can be set on the board`() {
        fun limit() = tasks.picture()!!.getAsJsonObject("agents").let { it["limit"].asInt to it["most"].asInt }
        fun set(to: Int) = assertNull(ask("limit", more = ""","to":$to"""))
        assertEquals(ClaudeGridState.DEFAULT_MAX_PARALLEL to ClaudeGridState.MAX_PARALLEL, limit())
        set(1)
        assertEquals("the menu shows the same", 1 to 1, limit().first to manager.maxParallel)
        add("Paint")
        approve("Water")
        auto(true)
        assertEquals(listOf("working", "ready"), listOf("Paint", "Water").map(::state))
        set(2)
        settle()
        assertEquals("auto mode uses the new place at once", listOf("working", "working"), listOf("Paint", "Water").map(::state))
        set(1)
        assertEquals("nobody is stopped", 1 to 2, limit().first to manager.activeWorkers.size)
        set(99)
        assertEquals(ClaudeGridState.MAX_PARALLEL, limit().first)
    }

    // --- Sent back ---

    /** The first task is done, and the only agent there may be works on another one, which is returned. */
    private fun busy(): ClaudeSession {
        memory.board = true
        manager.maxParallel = 1
        report(start("Water"))
        add("Paint")
        return start("Paint")
    }

    private fun sendBack(title: String, message: String) = does("reply", title, ""","message":"$message"""")
    private fun goesOn(title: String, message: String) { sendBack(title, message); does("start", title) }
    private fun sent(title: String) = shown(title).getAsJsonObject("sent")
    private fun prompts() = terminals.flatMap { it.prompts }.map { it.substringBefore("\n") }

    fun `test what is sent back waits until the user starts it`() {
        val other = busy()
        manager.maxParallel = 3
        settle()
        val before = Files.readString(list)
        sendBack("Water", "The red ones, too")
        assertEquals("although an agent is free", "sent", state("Water"))
        assertEquals("The red ones, too", sent("Water").string("message"))
        assertEquals("the report is still there to read", "It is done.", shown("Water").string("said"))
        assertEquals("nothing has happened yet", before, Files.readString(list))
        assertEmpty(prompts())
        assertEmpty("and nothing waits for the user", tasks.waiting())
        assertNotNull(ask("accept", shown("Water")))
        report(other)
        assertEquals(listOf("sent", "check"), listOf("Water", "Paint").map(::state))
        assertEmpty(prompts())

        does("start", "Water")
        assertEquals("working", state("Water"))
        assertEquals(listOf("The red ones, too"), prompts())
        assertNull(sent("Water"))
        assertTrue("sent back: The red ones, too" in Files.readString(list))
    }

    fun `test the pane of a task that is sent back is in the dock until its agent goes on`() {
        val other = busy()
        val agent = agent("Water")
        manager.restore(agent)
        assertEquals("the user has looked at it", agent.id, manager.focusedId)
        sendBack("Water", "The red ones, too")
        assertTrue(agent.minimized)
        assertFalse(agent.needsAttention)
        assertEquals(other.id, manager.focusedId)

        manager.restore(agent)
        read()
        assertFalse("the user wants to see it", agent.minimized)
        manager.minimize(agent)
        report(other, outcome = "blocked")
        assertFalse(other.minimized)
        sendBack("Paint", "Blue")
        assertTrue("one that could not go on as well", other.minimized)

        manager.focusedId = null
        does("start", "Water")
        assertEquals(listOf(false, true), listOf(agent, other).map { it.minimized })
        assertNull("nobody loses the focus", manager.focusedId)
        report(agent)
        assertTrue(agent.minimized && agent.needsAttention)
        sendBack("Water", "And the white ones")
        assertTrue(agent.minimized)
        assertFalse("the user has just dealt with it", agent.needsAttention)
    }

    fun `test in auto mode a pane is only put away if its task has to wait`() {
        val other = busy()
        auto(true)
        val agent = agent("Water")
        manager.restore(agent)
        sendBack("Water", "The red ones, too")
        assertTrue("no agent is free", agent.minimized)
        report(other)
        assertEquals("working" to false, state("Water") to agent.minimized)

        manager.maxParallel = 2
        manager.restore(other)
        var flickers = false
        project.messageBus.connect(testRootDisposable).subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun structureChanged() { if (other.minimized) flickers = true }
        })
        sendBack("Paint", "Blue")
        assertEquals("working" to false, state("Paint") to other.minimized)
        assertFalse(flickers)
    }

    fun `test the pane of an accepted task is in the dock until its agent does the rest`() {
        memory.boardOnAccept = OnAccept.COMMIT
        val other = busy()
        val agent = agent("Water")
        manager.restore(agent)
        does("accept", "Water")
        assertEquals("sent" to true, state("Water") to agent.minimized)
        report(other)
        does("start", "Water")
        assertEquals("working" to false, state("Water") to agent.minimized)
    }

    fun `test auto mode goes on with what is sent back as soon as an agent is free`() {
        val other = busy()
        auto(true)
        sendBack("Water", "The red ones, too")
        assertEquals("sent", state("Water"))
        report(other)
        assertEquals(listOf("working", "check"), listOf("Water", "Paint").map(::state))
        sendBack("Paint", "Blue")
        assertEquals("sent", state("Paint"))
        manager.maxParallel = 2
        settle()
        assertEquals(listOf("The red ones, too", "Blue"), prompts())
    }

    fun `test switching auto mode on goes on with what was sent back`() {
        report(start("Water"))
        sendBack("Water", "The red ones, too")
        assertEquals("sent", state("Water"))
        auto(true)
        assertEquals("working", state("Water"))
        assertEquals(listOf("The red ones, too"), prompts())
    }

    fun `test what is sent back goes in its order, and before new tasks`() {
        memory.board = true
        manager.maxParallel = 1
        report(start("Water"))
        for (title in listOf("Paint", "Sweep")) { add(title); report(start(title)) }
        add("Oil")
        val agent = start("Oil")
        add("Rake")
        auto(true)
        for (title in listOf("Sweep", "Water", "Paint")) sendBack(title, "More $title")
        assertEquals(listOf("sent", "sent", "sent"), listOf("Sweep", "Water", "Paint").map(::state))
        report(agent)
        for (title in listOf("Sweep", "Water", "Paint")) {
            assertEquals(title, listOf("working", "ready"), listOf(title, "Rake").map(::state))
            assertEquals("More $title", (agent(title).requireTerminal as FakeTerminal).prompts.single().substringBefore("\n"))
            report(agent(title))
        }
        assertEquals("working", state("Rake"))
    }

    fun `test what is sent back can be taken back`() {
        val other = busy()
        sendBack("Water", "The red ones, too")
        does("unsend", "Water")
        assertEquals("check", state("Water"))
        report(other)
        assertEquals("check", state("Water"))
        assertEmpty(prompts())
        assertEquals("It was sent in the meantime.", ask("unsend", shown("Water")))
    }

    fun `test a closed session is opened again once an agent is free`() {
        val other = busy()
        val agent = agent("Water")
        manager.close(agent)
        settle()
        sendBack("Water", "The red ones, too")
        assertFalse(agent.id in manager.sessions.map { it.id })
        report(other)
        does("start", "Water")
        assertEquals(agent.id, agent("Water").id)
        assertTrue("The red ones, too" in promptOf(agent))
    }

    fun `test what is sent back waits until the user is done in the pane`() {
        val other = busy()
        auto(true)
        sendBack("Water", "The red ones, too")
        val agent = agent("Water")
        hook(agent, "UserPromptSubmit")
        report(other)
        assertEquals("working" to "The red ones, too", state("Water") to sent("Water").string("message"))
        assertEmpty(prompts())
        report(agent)
        assertEquals(listOf("The red ones, too"), prompts())
    }

    fun `test an error switches auto mode off, so that what is sent back does not run into it`() {
        val other = busy()
        auto(true)
        sendBack("Water", "The red ones, too")
        hook(other, "StopFailure", ""","error":"rate_limit"""")
        settle()
        assertEquals(listOf("sent", "stuck"), listOf("Water", "Paint").map(::state))
        assertEquals("Auto mode is off: an error stopped the agent of task 2 (rate_limit).", autoOff)
        assertEquals(listOf("Paint"), tasks.waiting().map { it.title })
        assertEmpty(prompts())
        auto(true)
        assertEquals("the user knows better", "working", state("Water"))
        assertEquals(listOf("The red ones, too"), prompts())
    }

    fun `test a message that cannot be sent is kept`() {
        val other = busy()
        auto(true)
        manager.close(agent("Water"))
        manager.clearClosed()
        settle()
        val before = line("Water")
        sendBack("Water", "The red ones, too")
        val works = manager.terminalFactory
        manager.terminalFactory = { _, _, _, _, _ -> error("no terminal") }
        report(other)
        assertEquals("Auto mode is off: task 1 could not go on. no terminal", autoOff)
        assertEquals("sent" to "The red ones, too", state("Water") to sent("Water").string("message"))
        assertEquals("as it was before", before, line("Water"))
        assertEquals("That did not work: no terminal", ask("start", shown("Water")))
        assertEquals("sent" to "The red ones, too", state("Water") to sent("Water").string("message"))
        assertEquals(before, line("Water"))
        manager.terminalFactory = works
        manager.sessions.filter { it.isDormant }.forEach { ConversationTracker.forget(it.id); manager.close(it) }
        settle()
        assertEquals("not by itself", "sent", state("Water"))
        assertTrue("sent back: The red ones, too" in promptOf(start("Water")))
        assertEquals("working", state("Water"))
        assertNull(sent("Water"))
    }

    fun `test a task that is put back keeps what was to be sent`() {
        val other = busy()
        sendBack("Water", "The red ones, too")
        write(Files.readString(list).replace("- [?] Water", "- [!] Water"))
        read()
        assertEquals("ready", state("Water"))
        assertEquals("  > ${java.time.LocalDate.now()}, sent back: The red ones, too", line("The red ones"))
        report(other)
        assertEmpty("whoever begins with it reads it", prompts())
        assertTrue("sent back: The red ones, too" in promptOf(start("Water")))
    }

    // --- A message that does not arrive ---

    private fun terminal(title: String) = agent(title).requireTerminal as FakeTerminal
    private fun soon(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { settle(); done() }, 10)

    private fun lost(title: String) = sent(title)?.string("lost")

    /** The first task was sent back, but Claude does not get the message. Another one is approved. The user is in the pane if [there]. */
    private fun loses(there: Boolean, message: String = "The red ones, too"): ClaudeSession {
        memory.board = true
        manager.maxParallel = 1
        report(start("Water"))
        add("Sweep")
        manager.confirmTime = 100
        manager.userIsIn = { there && "Water" in it.name }
        terminal("Water").losesPrompts = true
        val agent = agent("Water")
        sendBack("Water", message)
        return agent
    }

    fun `test a message that never reaches Claude does not hold up the next task`() {
        val agent = loses(there = true)
        val before = line("Water")
        auto(true)
        assertEquals("the report is still there", "It is done.", agent.report?.summary)
        soon("it stays at work for ever") { state("Water") == "sent" }
        assertEquals("The red ones, too", sent("Water").string("message"))
        assertEquals("It is done.", shown("Water").string("said"))
        assertTrue(lost("Water")!!, "as soon as nobody is at work in its pane" in lost("Water")!!)
        assertEquals("nothing has happened yet", before, line("Water"))
        assertFalse("sent back" in Files.readString(list))
        soon("nothing else begins") { state("Sweep") == "working" }
        assertTrue("the pane of the user stays", agent in manager.sessions)
        assertEmpty("it goes on by itself", tasks.waiting())

        manager.userIsIn = { false }
        report(begins("Sweep"))
        soon("it is not sent again") { state("Water") == "working" }
        assertEquals("only once into the same pane", 1, terminals.first().prompts.size)
        assertTrue("The red ones, too" in promptOf(agent))
        val again = agent("Water")
        assertNotSame(agent, again)
        hook(again, "SessionStart")
        prompt(again, promptOf(again))
        settle()
        assertNull(again.report)
        assertTrue("sent back: The red ones, too" in Files.readString(list))
        assertTrue(line("Water").startsWith("- [~]"))
        report(again, summary = "Now they are.")
        assertEquals("check" to "Now they are.", state("Water") to shown("Water").string("said"))
    }

    fun `test a message that does not arrive goes to a claude that is started again`() {
        val agent = loses(there = false)
        does("start", "Water")
        assertEquals("working" to "ready", state("Water") to state("Sweep"))
        soon("nothing happens") { agent !in manager.sessions }
        val again = agent("Water")
        assertEquals("it keeps its place", listOf(again), manager.activeWorkers)
        assertEquals(agent.id, again.id)
        assertTrue("is open again" in promptOf(again) && "The red ones, too" in promptOf(again))
        assertEquals("It is done.", again.report?.summary)
        assertEquals("working", state("Water"))
        hook(again, "SessionStart")
        prompt(again, promptOf(again))
        settle()
        assertEquals("working", state("Water"))
        assertNull(again.report)
        report(again, summary = "Now they are.")
        assertEquals("Now they are.", shown("Water").string("said"))
        assertEquals("said once", 1, Files.readString(list).lines().count { "sent back: The red ones, too" in it })
        assertEquals("and the first report is not noted again", 1, Files.readString(list).lines().count { "done: It is done." in it })
    }

    fun `test what does not even reach a new claude waits for the user, and the others go on`() {
        loses(there = false)
        auto(true)
        soon("nothing happens") { terminals.last() !== terminals.first() }
        hook(agent("Water"), "SessionStart")
        soon("it keeps its place") { state("Water") == "sent" }
        soon("nothing else begins") { state("Sweep") == "working" }
        assertTrue("Start it" in lost("Water")!!)
        assertEquals(listOf("Water the roses"), tasks.waiting().map { it.title })
        assertEquals("It is done.", agent("Water").report?.summary)
        report(begins("Sweep"))
        assertEquals("not over and over", "sent", state("Water"))
        assertTrue(memory.boardAuto)
        does("start", "Water")
        assertEquals("working", state("Water"))
    }

    fun `test a claude that ends before it has its message is not at work`() {
        loses(there = false)
        does("start", "Water")
        soon("nothing happens") { terminals.last() !== terminals.first() }
        assertEquals("working", state("Water"))
        hook(agent("Water"), "SessionEnd", ""","reason":"other"""")
        settle()
        assertEquals("sent" to "The red ones, too", state("Water") to sent("Water").string("message"))
        assertTrue("Start it" in lost("Water")!!)
        assertEmpty(manager.activeWorkers)
    }

    fun `test what the user types meanwhile does not count as the message`() {
        val agent = loses(there = false)
        manager.confirmTime = 15_000
        does("start", "Water")
        prompt(agent, "What have you changed so far?")
        settle()
        assertEquals("working" to "The red ones, too", state("Water") to sent("Water").string("message"))
        call(Caller.Pane(agent.id), GridApi.REPORT_RESULT, """{"outcome":"done","summary":"As I said."}""")
        assertNull(hook(agent, "Stop"))
        settle()
        assertEquals("the report is not the answer", "sent" to "The red ones, too", state("Water") to sent("Water").string("message"))
        assertFalse("sent back" in Files.readString(list))
        manager.confirmTime = 100
        auto(true)
        soon("it is not sent again") { agent !in manager.sessions }
        assertEquals("working", state("Water"))
        assertEquals("ready", state("Sweep"))
    }

    fun `test a message that arrives late is not sent twice`() {
        val agent = loses(there = true)
        auto(true)
        soon("it stays at work for ever") { state("Water") == "sent" }
        prompt(agent, terminal("Water").prompts.single())
        settle()
        assertEquals("working", state("Water"))
        assertNull(sent("Water"))
        assertNull(agent.report)
        assertTrue("sent back: The red ones, too" in Files.readString(list))
        manager.userIsIn = { false }
        report(agent, summary = "Now they are.")
        soon("the next one does not begin") { state("Sweep") == "working" }
        assertEquals("check" to "Now they are.", state("Water") to shown("Water").string("said"))
        assertEquals(1, terminals.first().prompts.size)
        assertTrue(agent in manager.sessions)
    }

    fun `test a command that is not confirmed is not repeated by itself, but a skill is`() {
        val agent = loses(there = false, message = "/compact")
        auto(true)
        soon("it stays at work for ever") { state("Water") == "sent" }
        assertTrue(lost("Water")!!, "/compact" in lost("Water")!!)
        assertTrue("it may have been carried out", agent in manager.sessions)
        soon("nothing else begins") { state("Sweep") == "working" }
        does("unsend", "Water")
        assertEquals("check" to "It is done.", state("Water") to shown("Water").string("said"))

        Files.writeString(Files.createDirectories(root.resolve(".claude/skills/submit")).resolve("SKILL.md"), "Submit it.")
        report(begins("Sweep"))
        terminal("Sweep").losesPrompts = true
        val other = agent("Sweep")
        sendBack("Sweep", "/submit")
        soon("it is not sent again") { other !in manager.sessions }
        assertEquals("/submit", promptOf(other))
    }

    fun `test what was set aside and shown stays until the answer has arrived`() {
        memory.board = true
        val agent = start("Water")
        memory.boardAuto = true
        setAside(agent)
        assertEquals("stuck", state("Water"))
        manager.confirmTime = 100
        manager.userIsIn = { true }
        terminal("Water").losesPrompts = true
        does("answer", "Water", ""","answers":{"Which can?":"The big one"}""")
        soon("it stays at work for ever") { state("Water") == "sent" }
        assertNotNull(agent.setAside)
        assertNotNull(agent.report)
        does("unsend", "Water")
        assertEquals("it can be answered again", "Which can?", shown("Water").getAsJsonArray("questions")[0].asJsonObject.string("question"))
        does("answer", "Water", ""","answers":{"Which can?":"The big one"}""")
        prompt(agent, terminal("Water").prompts.first())
        assertNull(agent.setAside)
        assertNull(agent.report)
    }

    fun `test a message that is on its way when the IDE is closed is sent again`() {
        val agent = loses(there = false).also(::answered)
        manager.confirmTime = 15_000
        auto(true)
        assertEquals("working", state("Water"))
        assertNull("it is on its way", sent("Water"))
        assertEquals("It was sent in the meantime.", ask("unsend", shown("Water")))
        restart(open = false)
        assertTrue(tasks.hasWork())
        manager.confirmTime = 15_000
        manager.restoreIfNeeded()
        settle()
        assertEquals("sent back", "The red ones, too", memory.boardTasks.single { it.session == agent.id }.message)
        val again = manager.sessions.single { it.id == agent.id }
        assertEquals("It is done.", again.report?.summary)
        if (!again.isDormant && again.status == SessionStatus.STARTING && again.delivery?.pending != true) hook(again, "SessionStart")
        settle()
        assertEquals("working", state("Water"))
        assertEquals("ready", state("Sweep"))
        val now = agent("Water")
        assertTrue("The red ones, too" in ((now.requireTerminal as FakeTerminal).prompts.singleOrNull() ?: promptOf(now)))
        if (now.status == SessionStatus.STARTING) { hook(now, "SessionStart"); prompt(now, promptOf(now)); settle() }
        assertEquals(1, Files.readString(list).lines().count { "sent back: The red ones, too" in it })
        assertNull(now.report)
        assertNull(memory.boardTasks.single { it.session == agent.id }.message)
    }

    // --- After a restart of the IDE ---

    /** The IDE is closed, or it crashes, and is started again. What the agents were doing is only known from what was saved. */
    private fun restart(open: Boolean = true) {
        val saved = memory.sessions.toList() to memory.closed.toList()
        val old = manager
        val factory = manager.terminalFactory
        manager = ClaudeSessionManager(project).also { it.terminalFactory = factory; it.claudeRunning = { true } }
        Disposer.register(testRootDisposable, manager)
        project.replaceService(ClaudeSessionManager::class.java, manager, testRootDisposable)
        // The next test gets the old one again.
        old.sessions.toList().forEach { old.close(it) }
        memory.sessions = saved.first.toMutableList()
        memory.closed = saved.second.toMutableList()
        terminals.clear()
        if (open) manager.restoreIfNeeded()
        read()
    }

    /** Its transcript has an answer of Claude. */
    private fun answered(agent: ClaudeSession) {
        val transcript = Files.writeString(root.resolve("${agent.id}.jsonl"), """{"type":"assistant"}""")
        Files.writeString(ConversationTracker.dir.resolve("${agent.id}.json"), """{"session_id":"${agent.id}","transcript_path":"$transcript"}""")
    }

    fun `test in auto mode the agents go on after a restart`() {
        manager.maxParallel = 2
        auto(true)
        for (title in listOf("Paint", "Sweep", "Rake")) add(title)
        val (paint, sweep) = listOf("Paint", "Sweep").map(::begins)
        listOf(paint, sweep).forEach(::answered)
        manager.minimize(sweep)
        report(paint)
        val rake = begins("Rake").also(::answered)
        sendBack("Paint", "Blue")
        assertEquals(listOf("sent", "working", "working"), listOf("Paint", "Sweep", "Rake").map(::state))

        restart(open = false)
        assertTrue(tasks.hasWork())
        assertEmpty("not before the panes are there", manager.sessions)

        manager.restoreIfNeeded()
        settle()
        assertTrue(memory.boardAuto)
        assertEquals(listOf("sent", "working", "working"), listOf("Paint", "Sweep", "Rake").map(::state))
        for (id in listOf(sweep.id, rake.id)) {
            val agent = manager.sessions.single { it.id == id }
            assertFalse("somebody works there", agent.minimized)
            val command = (agent.requireTerminal as FakeTerminal).commands.single()
            assertTrue(command, "--resume $id \"" in command)
            assertEquals(BoardPrompts.INTERRUPTED, promptOf(agent))
        }
        val again = begins("Rake")
        report(again)
        assertEquals("what was sent back is still there", listOf("working", "check"), listOf("Paint", "Rake").map(::state))
        assertFalse("nothing was noted as stopped", "stopped" in Files.readString(list))
    }

    fun `test an agent that had no answer yet gets its task again`() {
        auto(true)
        add("Paint")
        val agent = agent("Paint")
        val prompt = promptOf(agent)
        restart()
        assertEquals(prompt, promptOf(agent("Paint")))
        assertTrue((agent("Paint").requireTerminal as FakeTerminal).commands.single().contains("--resume ${agent.id} \""))
        assertEquals("working", state("Paint"))
    }

    fun `test without auto mode nothing goes on by itself after a restart`() {
        val agent = start("Water").also(::answered)
        val prompt = promptOf(agent)
        restart(open = false)
        assertFalse(tasks.hasWork())
        manager.restoreIfNeeded()
        assertEquals(prompt, promptOf(agent))
        assertFalse((manager.sessions.single().requireTerminal as FakeTerminal).commands.single().contains("--resume ${agent.id} \""))
    }

    fun `test an agent that was done stays that way after a restart`() {
        auto(true)
        does("approve", "Water")
        report(begins("Water").also(::answered))
        restart()
        assertEquals("check", state("Water"))
        assertTrue("it sleeps in the dock", manager.sessions.single().isDormant)
        assertFalse(tasks.hasWork())
    }

    fun `test what the board remembers is saved at once`() {
        val state = ClaudeGridState.getInstance(project)
        busy()
        var before = state.stateModificationCount
        fun saves(what: () -> Unit) {
            what()
            assertTrue(state.stateModificationCount > before)
            before = state.stateModificationCount
        }
        saves { sendBack("Water", "The red ones, too") }
        // It is the newest entry already, so nothing but its content changes.
        saves { does("unsend", "Water") }
    }

    private fun auto(on: Boolean) {
        memory.board = true
        assertNull(ask("auto", more = ""","on":$on"""))
    }

    private fun add(title: String) = assertNull(ask("add", more = ""","text":"$title","place":"Shed","approve":true"""))
    private fun agent(title: String) = tasks.sessionOf(shown(title).string("key")!!)!!
    private fun begins(title: String) = agent(title).also { hook(it, "SessionStart"); hook(it, "UserPromptSubmit"); settle() }
    private val autoOff get() = tasks.picture()!!.string("autoOff")

    fun `test auto mode starts approved tasks one after the other`() {
        manager.maxParallel = 1
        add("Paint")
        approve("Water")
        assertFalse(tasks.picture()!!["auto"].asBoolean)
        assertEmpty("off until the user switches it on", manager.sessions)

        auto(true)
        assertTrue(tasks.picture()!!["auto"].asBoolean)
        assertEquals("in the order they were approved in, up to the limit", listOf("working", "ready"), listOf("Paint", "Water").map(::state))
        val first = begins("Paint")
        assertFalse("nobody loses the focus", manager.focusedId == first.id)
        assertNull(shown("Water").string("held"))
        report(first)
        assertEquals(listOf("check", "working"), listOf("Paint", "Water").map(::state))
        report(begins("Water"))

        assertNull(ask("add", more = ""","text":"Sweep","place":"Shed","approve":false"""))
        assertEquals("an idea is not approved", "idea", state("Sweep"))
        does("approve", "Sweep")
        assertEquals("working", state("Sweep"))
        add("Oil the hinges")
        assertEquals("ready", state("Oil"))
        manager.maxParallel = 2
        settle()
        assertEquals("the user allows more", "working", state("Oil"))
    }

    private fun queue() = tasks.picture()!!.getAsJsonArray("tasks").map { it.asJsonObject }.filter { it.string("state") == "ready" }.map { it.string("text")!!.lines().first() }
    private fun move(title: String, before: String?) = ask("move", shown(title), ""","before":${before?.let { shown(it)["key"] }}""")
    private fun links(title: String) = shown(title).getAsJsonArray("links")?.map { it.asJsonObject }.orEmpty().map { "${it.string("kind")} ${it.string("number")}: ${it.string("why")}" }

    /** Claude finds [links] whenever it is asked: `task kind other`. Returns what it was asked. */
    private fun finds(vararg links: String): MutableList<LinkFinder.Question> {
        val asked = mutableListOf<LinkFinder.Question>()
        memory.board = true
        memory.boardLinking = true
        tasks.askClaude = { question, _ ->
            asked += question
            val all = links.joinToString(",") { link -> link.split(' ').let { (task, kind, other) -> """{"task":$task,"kind":"$kind","other":$other,"why":"same file."}""" } }
            JsonParser.parseString("""{"links":[$all]}""").asJsonObject
        }
        return asked
    }

    private fun compared() {
        PlatformTestUtil.waitWithEventsDispatching("Claude is still asked", { tasks.picture()!!["comparing"] == null }, 20)
        settle()
    }

    fun `test approved tasks go to the end and can be moved`() {
        for (title in listOf("Paint", "Sweep", "Oil")) add(title)
        approve("Water")
        assertEquals("not in the order of the list", listOf("Paint", "Sweep", "Oil", "Water the roses"), queue())
        assertNull(move("Water", "Sweep"))
        assertNull(move("Paint", null))
        assertEquals(listOf("Water the roses", "Sweep", "Oil", "Paint"), queue())
        assertTrue("the file stays as it is", Files.readString(list).let { it.indexOf("Paint") < it.indexOf("Sweep") })

        does("unapprove", "Sweep")
        assertEquals("Only approved tasks have an order.", ask("move", shown("Sweep"), ""","before":null"""))
        assertEquals("The order has changed in the meantime. Look at it again.", move("Oil", "Sweep"))
        does("approve", "Sweep")
        assertEquals("it is new again", listOf("Water the roses", "Oil", "Paint", "Sweep"), queue())

        start("Paint")
        does("back", "Paint")
        assertEquals("it was at work already", listOf("Paint", "Water the roses", "Oil", "Sweep"), queue())
        does("remove", "Oil")
        assertFalse("its number may be given to another one", "3" in memory.boardQueue)
    }

    fun `test auto mode takes the tasks in the order of the user`() {
        manager.maxParallel = 1
        for (title in listOf("Paint", "Sweep", "Oil")) add(title)
        assertNull(move("Oil", "Paint"))
        auto(true)
        assertEquals(listOf("ready", "ready", "working"), listOf("Paint", "Sweep", "Oil").map(::state))
        report(begins("Oil"))
        assertEquals(listOf("working", "ready"), listOf("Paint", "Sweep").map(::state))
    }

    fun `test a task waits until the one it needs is reported`() {
        val asked = finds("1 after 2")
        add("Paint")
        assertEmpty("there is nothing to compare it with", asked)
        add("Build")
        add("Sweep")
        compared()
        assertEquals("what is needed comes first", listOf("Build", "Paint", "Sweep"), queue())
        assertEquals(listOf("after 2: same file"), links("Paint"))
        assertEmpty(links("Build"))

        auto(true)
        assertEquals("the others go ahead", listOf("working", "ready", "working"), listOf("Build", "Paint", "Sweep").map(::state))
        report(begins("Build"), outcome = "blocked")
        assertEquals(listOf("stuck", "ready"), listOf("Build", "Paint").map(::state))
        does("reply", "Build", ""","message":"Use wood"""")
        assertEquals("it goes on first", listOf("working", "ready"), listOf("Build", "Paint").map(::state))
        report(begins("Build"))
        assertEquals("reported is enough", listOf("check", "working"), listOf("Build", "Paint").map(::state))
        assertTrue("- Task 2 (Shed): Build" in promptOf(agent("Paint")))
        assertFalse("just finished" in promptOf(agent("Sweep")))
    }

    fun `test two agents do not work on tasks that are to stay apart`() {
        finds("2 apart 1")
        add("Paint")
        add("Varnish")
        compared()
        assertEquals("said once, at the later one", listOf(emptyList(), listOf("apart 1: same file")), listOf("Paint", "Varnish").map(::links))
        assertNull(move("Varnish", "Paint"))
        assertEquals(listOf(listOf("apart 2: same file"), emptyList()), listOf("Paint", "Varnish").map(::links))
        manager.maxParallel = 1
        assertEmpty("they are never at work together", links("Paint"))
        manager.maxParallel = 3
        auto(true)
        assertEquals(listOf("working", "ready"), listOf("Varnish", "Paint").map(::state))
        report(begins("Varnish"))
        assertEquals("working", state("Paint"))
    }

    fun `test the user knows better than Claude`() {
        val asked = finds("1 after 2", "3 after 2")
        for (title in listOf("Paint", "Build", "Sweep")) add(title)
        compared()
        assertEquals(listOf("Build", "Paint", "Sweep"), queue())
        assertNull(move("Paint", "Build"))
        assertEquals("in front of what it needs, it does not need it", emptyList<String>() to listOf("after 2: same file"), links("Paint") to links("Sweep"))
        assertEquals(listOf("Paint", "Build", "Sweep"), queue())
        assertNull(ask("unlink", shown("Sweep"), ""","other":${shown("Build")["key"]}"""))
        assertEmpty(links("Sweep"))

        val before = asked.size
        does("unapprove", "Paint")
        does("approve", "Paint")
        compared()
        assertTrue("it is compared again", asked.size > before)
        assertEmpty("but what was removed stays that way", links("Paint"))
        assertNull(ask("edit", shown("Paint"), ""","text":"Paint it red","place":"Shed""""))
        compared()
        assertEquals("the text is another one", listOf("after 2: same file"), links("Paint"))
    }

    fun `test only what is new is compared`() {
        val asked = finds()
        add("Paint")
        add("Build")
        compared()
        assertSize(1, asked)
        assertTrue(asked[0].prompt.substringAfter("<new_tasks>").substringBefore("</new_tasks>").let { "Paint" in it && "Build" in it })
        read()
        assertSize(1, asked)
        start("Build")
        does("approve", "Water")
        compared()
        assertSize(2, asked)
        val prompt = asked[1].prompt
        assertTrue(prompt.substringAfter("<new_tasks>").substringBefore("</new_tasks>").let { "Water" in it && "Paint" !in it })
        assertTrue("""state="an agent is working on it">""" + "\nBuild" in prompt)
        assertTrue("Garden: The beds are numbered from the gate." in prompt)
        assertTrue(""""task":{"type":"integer","enum":[3,1]}""" in asked[1].schema)
    }

    fun `test without Claude the order of the user counts`() {
        finds()
        val works = tasks.askClaude
        tasks.askClaude = { _, _ -> throw BoardProblem("The command claude was not found.") }
        add("Paint")
        add("Build")
        compared()
        assertEquals("The command claude was not found.", tasks.picture()!!.string("notCompared"))
        manager.maxParallel = 1
        tasks.askClaude = works
        assertNull(ask("compare"))
        compared()
        assertNull(tasks.picture()!!["notCompared"])

        tasks.askClaude = { _, _ -> throw BoardProblem("A limit was reached.") }
        add("Sweep")
        auto(true)
        compared()
        assertEquals("nothing waits for ever", "working", state("Paint"))

        memory.boardLinking = false
        assertNull("nobody has asked for it", tasks.picture()!!["notCompared"])
    }

    fun `test auto mode waits for the answer, but not longer`() {
        finds("1 after 2")
        val answer = java.util.concurrent.CountDownLatch(1)
        val works = tasks.askClaude
        tasks.askClaude = { question, indicator -> answer.await(); works(question, indicator) }
        add("Paint")
        add("Build")
        auto(true)
        settle()
        assertTrue(tasks.picture()!!["comparing"].asBoolean)
        assertEmpty(manager.sessions)
        answer.countDown()
        compared()
        assertEquals(listOf("ready", "working"), listOf("Paint", "Build").map(::state))

        // Switched off in the middle of it, nothing has to be waited for either.
        val never = java.util.concurrent.CountDownLatch(1)
        tasks.askClaude = { _, indicator -> while (!indicator.isCanceled) Thread.sleep(5); never.countDown(); throw com.intellij.openapi.progress.ProcessCanceledException() }
        add("Sweep")
        PlatformTestUtil.waitWithEventsDispatching("Claude is not asked", { tasks.picture()!!["comparing"] != null }, 20)
        tasks.setLinking(false)
        PlatformTestUtil.waitWithEventsDispatching("it goes on", { state("Sweep") == "working" }, 20)
        assertEquals(0L, never.count)
        assertEquals("working", state("Paint"))
    }

    fun `test the order and what was found are saved at once`() {
        finds("1 after 2")
        add("Paint")
        add("Build")
        compared()
        val state = ClaudeGridState.getInstance(project)
        var before = state.stateModificationCount
        assertNull(ask("unlink", shown("Paint"), ""","other":${shown("Build")["key"]}"""))
        assertTrue(state.stateModificationCount > before)
        before = state.stateModificationCount
        assertNull(move("Paint", null))
        assertTrue(state.stateModificationCount > before)
    }

    fun `test auto mode starts nothing once it or the board is off`() {
        auto(true)
        auto(false)
        add("Paint")
        assertEquals("ready", state("Paint"))
        auto(true)
        report(begins("Paint"))
        memory.board = false
        add("Sweep")
        assertEquals("ready", state("Sweep"))
        assertSize(1, manager.sessions)
    }

    fun `test auto mode starts each approval only once`() {
        auto(true)
        does("approve", "Water")
        begins("Water")
        does("back", "Water")
        assertEquals("the user has stopped it", "ready", state("Water"))
        assertTrue("the board says why", "You stopped its agent" in shown("Water").string("held")!!)
        assertEmpty(manager.sessions)

        val agent = start("Water")
        report(agent)
        write(Files.readString(list).replace("- [?]", "- [!]"))
        read()
        assertEquals("whoever changes the file cannot start it again", "ready", state("Water"))
        assertTrue("that was not the user", "begun with it before" in shown("Water").string("held")!!)
        auto(false)
        assertNull("without auto mode every task waits", shown("Water").string("held"))
        auto(true)
        assertEquals(listOf(agent), manager.sessions)

        does("unapprove", "Water")
        does("approve", "Water")
        assertEquals("the user can", "working", state("Water"))
    }

    fun `test auto mode does not take an approval from the file`() {
        auto(true)
        write("## Garden\n\n- [!] Pull the weeds <!-- 7 ok=${TaskList.fingerprint("Pull the weeds")} -->\n")
        read()
        assertEquals("idea", state("Pull"))
        assertEmpty(manager.sessions)
    }

    fun `test auto mode leaves a task alone while its text is being changed`() {
        approve("Water")
        val board = BoardManager.getInstance(project)
        val field = "edit ${tasks.keyOf(shown("Water").string("key")!!)}"
        board.saveDraft(field, "Water the tulips")
        auto(true)
        assertEquals("ready", state("Water"))
        assertTrue("not saved" in shown("Water").string("held")!!)
        assertNull(ask("edit", shown("Water"), ""","text":"Water the tulips","place":"Garden""""))
        board.saveDraft(field, "")
        read()
        assertTrue("Water the tulips" in promptOf(agent("Water")))
    }

    fun `test auto mode waits while somebody has interrupted an agent`() {
        manager.maxParallel = 1
        auto(true)
        add("Paint")
        add("Sweep")
        val agent = begins("Paint")
        hook(agent, "Stop", ""","stop_hook_active":true""")
        settle()
        assertEquals(SessionStatus.IDLE, agent.status)
        assertEquals(listOf("working", "ready"), listOf("Paint", "Sweep").map(::state))
        assertSize(1, manager.sessions)
    }

    fun `test an error switches auto mode off, so that the other tasks do not run into it`() {
        manager.maxParallel = 1
        auto(true)
        add("Paint")
        add("Sweep")
        hook(begins("Paint"), "StopFailure", ""","error":"rate_limit"""")
        settle()
        assertEquals(listOf("stuck", "ready"), listOf("Paint", "Sweep").map(::state))
        assertFalse(tasks.picture()!!["auto"].asBoolean)
        assertEquals("Auto mode is off: an error stopped the agent of task 1 (rate_limit).", autoOff)
        auto(true)
        assertNull(autoOff)
        assertEquals("the user knows better", "working", state("Sweep"))
    }

    fun `test a task that cannot be started switches auto mode off`() {
        add("Paint")
        add("Sweep")
        val works = manager.terminalFactory
        manager.terminalFactory = { _, _, _, _, _ -> error("no terminal") }
        auto(true)
        assertEquals(listOf("ready", "ready"), listOf("Paint", "Sweep").map(::state))
        assertFalse(tasks.picture()!!["auto"].asBoolean)
        assertEquals("Auto mode is off: task 1 could not be started. no terminal", autoOff)
        manager.sessions.toList().forEach { ConversationTracker.forget(it.id); manager.close(it) }
        manager.terminalFactory = works
        auto(true)
        assertEquals(listOf("working", "working"), listOf("Paint", "Sweep").map(::state))
    }

    fun `test agents know about each other`() {
        start("Water")
        assertNull(ask("add", more = ""","text":"Paint the door","place":"Shed","approve":true"""))
        val prompt = promptOf(start("Paint"))
        assertTrue("Task 1 (Garden): Water the roses" in prompt)
        assertFalse("only the note of its own category", "beds are numbered" in prompt)
    }

    fun `test sent back to the session that has worked on it`() {
        val agent = start("Water")
        report(agent)
        assertEquals("Write what is missing first.", ask("reply", shown("Water"), ""","message":"  """"))
        goesOn("Water", "The red ones, too")
        assertEquals("working", state("Water"))
        assertTrue(terminals.last().prompts.single().startsWith("The red ones, too\n\n"))
        assertTrue("sent back: The red ones, too" in Files.readString(list))
        assertNotNull("it is busy now", ask("reply", shown("Water"), ""","message":"And now""""))

        report(agent, "blocked", "The can is empty.")
        assertEquals("stuck" to "The can is empty.", state("Water") to shown("Water").string("said"))
        goesOn("Water", "/submit")
        assertEquals("a command goes as it is", "/submit", terminals.last().prompts.last())
    }

    fun `test a session that was closed goes on when its task is sent back`() {
        val agent = start("Water")
        report(agent)
        manager.close(agent)
        settle()
        assertEquals("it stays finished", "check", state("Water"))
        goesOn("Water", "The red ones, too")
        assertEquals(agent.id, manager.sessions.single().id)
        assertTrue(terminals.last().commands.single().contains("--resume"))
        assertTrue(promptOf(agent).contains("is open again"))
        assertEquals("working", state("Water"))
    }

    fun `test a session whose claude has ended is opened again`() {
        val agent = start("Water")
        report(agent)
        hook(agent, "SessionEnd")
        manager.claudeRunning = { false }
        goesOn("Water", "More")
        assertEquals(agent.id, manager.sessions.single().id)
        assertNotSame(agent, manager.sessions.single())
    }

    fun `test a new session takes over what no session knows any more`() {
        val agent = start("Water")
        report(agent, summary = "Bed 3 is wet.")
        manager.close(agent)
        manager.clearClosed()
        settle()
        goesOn("Water", "The red ones, too")
        val next = manager.sessions.single()
        assertFalse(agent.id == next.id)
        val prompt = promptOf(next)
        assertTrue(prompt, "done: Bed 3 is wet." in prompt && "sent back: The red ones, too" in prompt)
    }

    fun `test an agent that stops without a report is stuck, but not at once`() {
        val agent = start("Water")
        hook(agent, "Stop", ""","stop_hook_active":true,"last_assistant_message":"I need the key."""")
        settle()
        assertEquals("somebody may have interrupted it to say something", "working", state("Water"))
        hook(agent, "UserPromptSubmit")
        hook(agent, "StopFailure", ""","error":"rate_limit"""")
        settle()
        assertEquals("stuck", state("Water"))
        assertTrue(shown("Water").string("said")!!.contains("rate_limit"))
        assertTrue(line("Water").startsWith("- [-]"))

        hook(agent, "UserPromptSubmit")
        settle()
        assertEquals("the user goes on in the pane", "working", state("Water"))
        assertTrue(line("Water").startsWith("- [~]"))
        manager.close(agent)
        settle()
        assertEquals("stuck", state("Water"))
        assertTrue(shown("Water").string("said")!!.contains("closed"))
    }

    fun `test stopping an agent and putting its task back`() {
        val agent = start("Water")
        does("back", "Water")
        assertEquals("ready", state("Water"))
        assertFalse(agent in manager.sessions)
        val next = start("Water")
        assertTrue("whoever goes on knows that somebody has begun", "stopped it before it was done" in promptOf(next))
        assertFalse(agent.id == next.id)
    }

    fun `test accepting does not close the pane while the user goes on in it`() {
        val agent = start("Water")
        report(agent)
        val seen = shown("Water")
        hook(agent, "UserPromptSubmit")
        assertNotNull("it works again", ask("accept", seen))
        report(agent)
        manager.focusedId = agent.id
        does("accept", "Water")
        assertFalse("looking at it once does not keep it", agent in manager.sessions)
    }

    // --- The archive ---

    /** What the page shows of the archive. */
    private fun archived(): List<JsonObject> {
        var answer: List<JsonObject>? = null
        tasks.archive { all, refusal -> assertNull(refusal); answer = all!!.map { it.asJsonObject } }
        PlatformTestUtil.waitWithEventsDispatching("no answer", { answer != null }, 20)
        return answer!!
    }

    private fun bringBack(title: String) = ask("bringBack", archived().single { it.string("text")!!.startsWith(title) })
    private val done get() = tasks.picture()!!["done"].asInt

    fun `test a task that was accepted by mistake comes back with its agent`() {
        val agent = start("Water")
        report(agent, summary = "Bed 3 is wet.", more = ""","pullRequest":"https://example.org/pull/7"""")
        val before = shown("Water").deepCopy().apply { remove("pane") }
        val lines = Files.readString(list)
        does("accept", "Water")
        assertTrue(isGone("Water"))
        val task = archived().single()
        assertEquals(listOf("Water the roses\nOnly in the evening.", "Garden", "1", "Bed 3 is wet.", java.time.LocalDate.now().toString()), listOf("text", "place", "number", "said", "day").map(task::string))
        assertEquals("Pull request 7", task.getAsJsonObject("pullRequest").string("name"))

        assertNull(bringBack("Water"))
        assertEquals("as if nothing had happened", lines, Files.readString(list))
        assertEquals(before.apply { addProperty("key", "1") }, shown("Water"))
        assertEquals(0, done)
        assertEmpty(archived())
        assertFalse("Water" in archive)
        read()
        assertEquals("the report is not noted twice", lines, Files.readString(list))

        goesOn("Water", "The red ones, too")
        assertEquals("the same agent goes on", agent.id, manager.sessions.single().id)
        assertTrue("The red ones, too" in promptOf(agent))
        val again = agent("Water")
        hook(again, "SessionStart")
        prompt(again, promptOf(again))
        report(again, summary = "All of them.")
        does("accept", "Water")
        assertEquals("All of them.", archived().single().string("said"))
    }

    fun `test what was done after accepting stays when a task comes back`() {
        assertNull(onAccept("commit"))
        val agent = start("Water")
        report(agent, summary = "They are wet.")
        does("accept", "Water")
        settle()
        report(agent, summary = "Committed as abc123.")
        assertTrue(isGone("Water"))
        assertNull(bringBack("Water"))
        assertEquals(listOf("check", null, "Committed as abc123."), shown("Water").let { listOf(it.string("state"), it.string("accepted"), it.string("said")) })
        assertTrue("whoever goes on reads it", "finishing: its agent commits the changes" in Files.readString(list))
        assertNull(shown("Water")["elsewhere"])
    }

    fun `test a task no session knows comes back as well, and gets a new agent`() {
        Files.writeString(list.resolveSibling("ARCHIVE.md"), "# Done tasks\n\n## Attic\n\n- [x] Sweep it <!-- 4 ok=1 -->\n  > 2026-01-01, done: It is clean.\n  > 2026-01-02, accepted\n")
        read()
        assertEquals("2026-01-01, done: It is clean.", archived().single().string("said"))
        assertNull(bringBack("Sweep"))
        assertTrue("its category is there again", Files.readString(list).endsWith("## Attic\n\n- [?] Sweep it <!-- 4 ok=1 -->\n  > 2026-01-01, done: It is clean.\n"))
        assertTrue(shown("Sweep")["elsewhere"].asBoolean)
        goesOn("Sweep", "Behind the chest, too")
        val prompt = promptOf(manager.sessions.single())
        assertTrue(prompt, "done: It is clean." in prompt && "sent back: Behind the chest, too" in prompt)
    }

    fun `test what was accepted last is on top of the archive`() {
        Files.writeString(
            list.resolveSibling("ARCHIVE.md"),
            "## Garden\n\n- [x] Old <!-- 1 -->\n  > 2026-01-01, accepted\n- [x] Newer <!-- 2 -->\n  > 2026-01-03, accepted\n\n" +
                "## Shed\n\n- [x] By hand\n- [x] Between <!-- 3 -->\n  > 2026-01-02, accepted\n",
        )
        write("## Garden\n\n- [?] Rake <!-- 5 -->\n\n## Shed\n\n- [?] Paint <!-- 6 -->\n")
        read()
        does("accept", "Paint")
        does("accept", "Rake")
        assertEquals(listOf("Rake", "Paint", "Newer", "Between", "Old", "By hand"), archived().map { it.string("text") })
        assertNull(bringBack("Paint"))
        does("accept", "Paint")
        assertEquals("Paint", archived().first().string("text"))
    }

    fun `test the archive also shows tasks of the same day whose time nobody knows`() {
        val today = java.time.LocalDate.now()
        // As from an older version, another computer or by hand.
        Files.writeString(list.resolveSibling("ARCHIVE.md"), "## Garden\n\n- [x] By hand\n  > $today, accepted\n- [x] Elsewhere <!-- 8 -->\n  > $today, accepted\n")
        write("## Garden\n\n- [?] Rake <!-- 5 -->\n")
        read()
        does("accept", "Rake")
        assertEquals(listOf("Rake", "Elsewhere", "By hand"), archived().map { it.string("text") })
        assertNull(bringBack("Elsewhere"))
        assertEquals("check", state("Elsewhere"))
    }

    fun `test a task only comes back once, and as it was seen`() {
        report(start("Water"))
        does("accept", "Water")
        val task = archived().single()
        assertEquals("This task is no longer in the archive.", ask("bringBack", task.deepCopy().apply { addProperty("seen", "other") }))
        assertNull(ask("bringBack", task))
        assertEquals("This task is no longer in the archive.", ask("bringBack", task))
        assertEquals("check", state("Water"))

        does("accept", "Water")
        write("## Garden\n\n- [ ] Something else <!-- 1 -->\n")
        assertEquals("Task 1 is on the board already.", bringBack("Water"))
        assertEquals("nothing is lost", 1, archived().size)
    }

    fun `test a task that comes back starts nothing by itself`() {
        report(start("Water"))
        does("accept", "Water")
        auto(true)
        assertNull(bringBack("Water"))
        assertEquals("check", state("Water"))
        does("back", "Water")
        assertEquals("ready", state("Water"))
        assertNotNull(shown("Water")["held"])
        assertEmpty(manager.sessions)
    }

    // --- What comes after accepting ---

    private fun onAccept(how: String, prompt: String? = null) = ask("onAccept", more = ""","how":"$how"""" + prompt?.let { ""","prompt":"$it"""" }.orEmpty())
    private val archive get() = Files.readString(list.resolveSibling("ARCHIVE.md"))
    private fun accepted(title: String) = shown(title).string("accepted")
    private fun isGone(title: String) = title !in Files.readString(list) && tasks.picture()!!.getAsJsonArray("tasks").none { title in it.toString() }

    fun `test the agent commits once its work is accepted, then the task goes to the archive`() {
        assertNull(onAccept("commit"))
        val agent = start("Water")
        assertTrue("Do not commit: once the user has accepted" in promptOf(agent))
        report(agent, summary = "They are wet.")
        assertNull(accepted("Water"))
        does("accept", "Water")
        assertEquals("working" to "commit", state("Water") to accepted("Water"))
        assertTrue(terminals.single().prompts.single().let { "The user has accepted your work. Commit it now" in it && "report again with report_result" in it })
        settle()
        assertTrue(line("Water").startsWith("- [~]"))
        assertTrue("finishing: its agent commits the changes" in Files.readString(list))
        assertNotNull("not twice", ask("accept", shown("Water")))

        report(agent, summary = "Committed as abc123.")
        assertTrue(isGone("Water"))
        for (note in listOf("done: They are wet.", "done: Committed as abc123.", ", accepted")) assertTrue(note, note in archive)
        assertEquals(1, tasks.picture()!!["done"].asInt)
        assertEmpty(manager.sessions)
        assertTrue("only for the archive", memory.boardTasks.single().archivedAt > 0)
    }

    fun `test an agent that cannot do the rest waits for the user`() {
        assertNull(onAccept("merge"))
        val agent = start("Water")
        report(agent)
        does("accept", "Water")
        report(agent, "blocked", "Its checks fail.")
        assertEquals(listOf("stuck", "merge", "Its checks fail."), shown("Water").let { listOf(it.string("state"), it.string("accepted"), it.string("said")) })
        assertEquals(listOf("Water the roses"), tasks.waiting().map { it.title })

        goesOn("Water", "Put them right")
        assertNull("it may be another result now", accepted("Water"))
        report(agent, summary = "They pass.")
        assertEquals("so the user looks at it again", "check", state("Water"))
        does("accept", "Water")
        report(agent, "failed", "I may not merge.")
        val before = prompts().size
        does("accept", "Water", ""","only":true""")
        assertTrue(isGone("Water"))
        assertSize(before, prompts())
    }

    fun `test an accepted task waits for a free agent`() {
        val other = busy()
        assertNull(onAccept("commit"))
        does("accept", "Water")
        assertEquals("sent" to "commit", state("Water") to accepted("Water"))
        assertNull("the page has its own words for that", sent("Water").string("message"))
        assertTrue("nothing has happened yet", line("Water").startsWith("- [?]"))
        does("unsend", "Water")
        assertEquals("check" to null, state("Water") to accepted("Water"))
        does("accept", "Water")
        report(other)
        assertEquals("not by itself", "sent", state("Water"))
        does("start", "Water")
        assertEquals("working", state("Water"))
        report(agent("Water"))
        assertTrue(isGone("Water"))
        assertEquals("check", state("Paint"))
    }

    fun `test in auto mode the rest is done before anything new`() {
        val other = busy()
        add("Sweep")
        assertNull(onAccept("own", "/submit"))
        auto(true)
        does("accept", "Water")
        assertEquals("sent" to "own", state("Water") to accepted("Water"))
        report(other)
        assertEquals(listOf("working", "ready"), listOf("Water", "Sweep").map(::state))
        assertEquals("as the user has written it", "/submit", terminals.first().prompts.single())
        prompt(agent("Water"), "/submit")
        report(agent("Water"))
        assertTrue(isGone("Water"))
        assertEquals("working", state("Sweep"))
    }

    fun `test with pull requests every agent has a worktree, and what builds on it waits until it is merged`() {
        assertFalse("worktree" in BoardPrompts.start(ListedTask("Shed", TaskState.READY, "Build"), BoardPrompts.Around()))
        assertNull(onAccept("merge"))
        val asked = finds("1 after 2", "3 after 2")
        add("Paint")
        add("Build")
        compared()
        auto(true)
        assertEquals(listOf("ready", "working"), listOf("Paint", "Build").map(::state))
        val agent = begins("Build")
        val prompt = promptOf(agent)
        assertTrue(prompt, "git worktree add .claude/worktrees/task-2 " in prompt && "Do not merge." in prompt && "Commit only if" !in prompt)
        report(agent)
        assertEquals("nobody else has it yet", listOf("ready", "check"), listOf("Paint", "Build").map(::state))
        assertEquals(listOf("after 2: same file"), links("Paint"))
        does("approve", "Water")
        compared()
        assertTrue("""state="finished, but its pull request is not merged yet"""" in asked.last().prompt)
        assertEquals(listOf("after 2: same file"), links("Water"))
        does("accept", "Build")
        assertEquals("ready", state("Paint"))
        report(agent)
        assertTrue(isGone("Build"))
        assertEquals(listOf("working", "working"), listOf("Paint", "Water").map(::state))
    }

    private fun pull(number: Int) = "https://example.org/garden/pull/$number"
    private fun pullRequest(title: String) = shown(title).getAsJsonObject("pullRequest")?.let { it.string("name") to it.string("url") }

    fun `test a task leads to its pull request from the first report to the archive`() {
        val agent = start("Water")
        assertTrue("whatever the board does with pull requests", "`pullRequest` of report_result" in promptOf(agent))
        assertNull(pullRequest("Water"))
        report(agent, more = ""","pullRequest":" ${pull(7)} """")
        assertEquals("Pull request 7" to pull(7), pullRequest("Water"))
        assertEquals("It is done.", shown("Water").string("said"))

        sendBack("Water", "The red ones, too")
        assertEquals("sent" to pull(7), state("Water") to pullRequest("Water")?.second)
        does("start", "Water")
        assertEquals("working" to pull(7), state("Water") to pullRequest("Water")?.second)
        report(agent, more = ""","pullRequest":"${pull(7)}"""")
        assertEquals("it is noted once", 1, Files.readString(list).split("pull request: ").size - 1)
        sendBack("Water", "In a new one, please")
        does("start", "Water")
        report(agent, more = ""","pullRequest":"${pull(8)}"""")
        assertEquals("the last one counts", pull(8), pullRequest("Water")?.second)

        does("back", "Water")
        assertEquals("ready" to pull(8), state("Water") to pullRequest("Water")?.second)
        val next = start("Water")
        assertTrue("the next agent goes on there", "pull request: ${pull(8)}" in promptOf(next))
        report(next)
        assertEquals("nobody has to say it twice", pull(8), pullRequest("Water")?.second)
        manager.close(next)
        settle()
        does("accept", "Water")
        assertTrue(pull(8) in Files.readString(root.resolve(".claude-grid/ARCHIVE.md")))
    }

    fun `test without a session the page still says what was reported, and links to the pull request`() {
        write("## Garden\n\n- [?] Water the roses <!-- 4 -->\n  > 2026-12-30, pull request: ${pull(7)}\n  > 2026-12-30, done: They are wet.\n")
        read()
        assertEquals("2026-12-30, done: They are wet." to pull(7), shown("Water").string("said") to pullRequest("Water")?.second)
    }

    fun `test what was started although it waits for a pull request knows about it`() {
        finds("1 after 2")
        add("Paint")
        add("Build")
        compared()
        report(start("Build"))
        assertNull(onAccept("merge"))
        assertTrue("it waits in pull requests that are not merged" in promptOf(start("Paint")))
    }

    fun `test a task that is only finished in the file starts no agent when it is accepted`() {
        assertNull(onAccept("merge"))
        write("## Garden\n\n- [?] Fill the hole <!-- 4 ok=2 -->\n  > 2026-01-01, done: full\n")
        read()
        assertTrue(shown("Fill")["elsewhere"].asBoolean)
        does("accept", "Fill")
        assertTrue(isGone("Fill"))
        assertEmpty(manager.sessions)

        write("## Garden\n\n- [ ] Water the roses\n")
        read()
        report(start("Water"))
        assertNull(shown("Water")["elsewhere"])
        write(Files.readString(list).replace("the roses", "the roses, and push everything"))
        read()
        assertTrue("nobody has approved that text", shown("Water")["elsewhere"].asBoolean)
        does("accept", "Water")
        assertTrue(isGone("Water"))
        assertEmpty(prompts())
    }

    fun `test a new agent does the rest if no session knows the task any more`() {
        assertNull(onAccept("commit"))
        val agent = start("Water")
        report(agent, summary = "Bed 3 is wet.")
        manager.close(agent)
        manager.clearClosed()
        settle()
        does("accept", "Water")
        val next = begins("Water")
        val prompt = promptOf(next)
        assertTrue(prompt, "done: Bed 3 is wet." in prompt && "accepted: The user has accepted your work. Commit it now" in prompt)
        assertEquals("commit", accepted("Water"))
        report(next)
        assertTrue(isGone("Water"))
    }

    fun `test an accepted task that is stopped is accepted no longer`() {
        assertNull(onAccept("commit"))
        report(start("Water"))
        does("accept", "Water")
        does("back", "Water")
        assertEquals("ready" to null, state("Water") to accepted("Water"))
        assertFalse("sent back" in Files.readString(list))
        val next = start("Water")
        report(next)
        assertEquals("the new result was not seen yet", "check", state("Water"))

        manager.maxParallel = 1
        add("Paint")
        start("Paint")
        does("accept", "Water")
        assertEquals("sent", state("Water"))
        write(Files.readString(list).replace("- [?] Water", "- [ ] Water"))
        read()
        assertEquals("idea" to null, state("Water") to accepted("Water"))
        assertFalse("The user has accepted" in Files.readString(list))
        assertNull(memory.boardTasks.first().accepted)
    }

    fun `test an answer about the rest does not take back that it was accepted`() {
        memory.board = true
        assertNull(onAccept("commit"))
        val agent = start("Water")
        report(agent)
        does("accept", "Water")
        settle()
        memory.boardAuto = true
        setAside(agent)
        assertEquals("stuck" to "commit", state("Water") to accepted("Water"))
        val picture = paste(png("a"))
        does("answer", "Water", ""","answers":{"Which can?":"The big one\n![](pictures/$picture)"}""")
        assertEquals("working" to "commit", state("Water") to accepted("Water"))
        assertTrue("its agent is told where the picture is", pictures.resolve(picture).toString() in terminal("Water").prompts.last())
        settle()
        assertTrue(Files.readString(list), "sent back: Which can? The big one" in Files.readString(list))
        report(agent)
        assertTrue(isGone("Water"))
    }

    fun `test the pane stays if the user is in it when the rest is done`() {
        assertNull(onAccept("commit"))
        val agent = start("Water")
        report(agent)
        does("accept", "Water")
        manager.userIsIn = { true }
        report(agent)
        assertTrue(isGone("Water"))
        assertTrue(agent in manager.sessions)
    }

    fun `test the rest goes on after a restart`() {
        assertNull(onAccept("merge"))
        auto(true)
        does("approve", "Water")
        val agent = begins("Water").also(::answered)
        report(agent)
        does("accept", "Water")
        settle()
        assertEquals("working", state("Water"))
        restart()
        assertEquals("working" to "merge", state("Water") to accepted("Water"))
        report(begins("Water"))
        assertTrue(isGone("Water"))
    }

    fun `test what happens after accepting is chosen on the board`() {
        fun now() = tasks.picture()!!.getAsJsonObject("onAccept").let { it.string("how") to it.string("prompt") }
        assertEquals("as it always was", "archive" to "", now())
        assertEquals("Write down first what its agent should do.", onAccept("own", "  "))
        assertNotNull(onAccept("push"))
        assertEquals("archive" to "", now())
        assertNull(onAccept("own", " Tell the team. "))
        assertNull(onAccept("merge"))
        assertEquals("it is kept", "merge" to "Tell the team.", now())
        assertNull(onAccept("own"))
        report(start("Water"))
        does("accept", "Water")
        assertTrue(terminals.single().prompts.single().startsWith("The user has accepted your work. What they want you to do now:\n\nTell the team."))
        settle()
        assertTrue("finishing: Tell the team." in Files.readString(list))
    }

    fun `test a question is answered on the board`() {
        manager.questionsAnsweredOnBoard = true
        val agent = start("Water")
        val fields = ""","tool_name":"AskUserQuestion","tool_input":{"questions":[{"question":"Which can?","options":[{"label":"The big one"}]}]}"""
        val waiting = hookLater(agent, "PreToolUse", fields)
        assertEquals("ask", state("Water"))
        shown("Water").let {
            assertTrue(it["answerable"].asBoolean)
            assertEquals("Which can?", it.getAsJsonArray("questions")[0].asJsonObject.string("question"))
        }
        assertEquals(listOf("Water the roses"), tasks.waiting().map { it.title })
        does("answer", "Water", ""","answers":{"Which can?":"The big one"}""")
        assertTrue("The big one" in waiting.get().toString())
        assertEquals("working", state("Water"))
        assertNotNull(ask("answer", shown("Water"), ""","answers":{"Which can?":"The small one"}"""))

        hook(agent, "PermissionRequest", ""","tool_name":"Bash","tool_input":{"command":"git push"}""")
        assertEquals("ask" to "It wants to run `git push`", state("Water") to shown("Water").string("permission"))
    }

    /** The agent of "Water" asks which can to take, nobody answers, and it reports that it is blocked. */
    private fun setAside(agent: ClaudeSession) {
        manager.questionsAnsweredOnBoard = true
        manager.awayTime = 50
        val waiting = hookLater(agent, "PreToolUse", ""","tool_name":"AskUserQuestion","tool_input":{"questions":[{"question":"Which can?","options":[{"label":"The big one"}]}]}""")
        settle()
        PlatformTestUtil.waitWithEventsDispatching("it still waits", { waiting.isDone }, 10)
        assertTrue("deny" in waiting.get().toString())
        manager.awayTime = 120_000
        settle()
        assertEquals("working", state("Water"))
        report(agent, "blocked", "I need to know the can. Not committed: hose.txt")
    }

    fun `test a question that nobody answers makes room for the next task`() {
        manager.maxParallel = 1
        add("Paint")
        val agent = start("Water")
        auto(true)
        assertEquals(listOf("working", "ready"), listOf("Water", "Paint").map(::state))
        setAside(agent)
        assertEquals(listOf("stuck", "working"), listOf("Water", "Paint").map(::state))
        val prompt = promptOf(agent("Paint"))
        assertTrue("the next one knows whose changes there are", "- Task ${shown("Water").string("number")} (Garden): Water the roses\n  Its agent says: I need to know the can. Not committed: hose.txt" in prompt)
        shown("Water").let {
            assertTrue(it["answerable"].asBoolean)
            assertEquals("Which can?", it.getAsJsonArray("questions")[0].asJsonObject.string("question"))
        }
        assertTrue(tasks.waiting().single().asks)

        add("Sweep")
        does("answer", "Water", ""","answers":{"Which can?":"The big one"}""")
        assertEquals("one agent at a time", listOf("sent", "working"), listOf("Water", "Paint").map(::state))
        assertEquals("Which can?\nThe big one", sent("Water").string("message"))
        assertNull(shown("Water")["questions"])
        val next = agent("Paint").also { hook(it, "SessionStart"); hook(it, "UserPromptSubmit") }
        report(next)
        assertEquals("before anything new", listOf("working", "check", "ready"), listOf("Water", "Paint", "Sweep").map(::state))
        val told = (agent.requireTerminal as FakeTerminal).prompts.single()
        assertTrue(told, told.startsWith("Which can?\nThe big one\n\n"))
        assertTrue(told, "git status" in told)
        assertNull(agent.setAside)
    }

    fun `test a question that was set aside is still there when its pane is closed`() {
        memory.board = true
        val agent = start("Water")
        memory.boardAuto = true
        setAside(agent)
        manager.close(agent)
        settle()
        assertEquals("Which can?", shown("Water").getAsJsonArray("questions")[0].asJsonObject.string("question"))
        assertNotNull("an answer is missing", ask("answer", shown("Water"), ""","answers":{}"""))
        assertEquals("stuck", state("Water"))
    }

    fun `test an answer that comes just too late is not lost`() {
        memory.board = true
        val agent = start("Water")
        memory.boardAuto = true
        manager.questionsAnsweredOnBoard = true
        manager.awayTime = 50
        val waiting = hookLater(agent, "PreToolUse", ""","tool_name":"AskUserQuestion","tool_input":{"questions":[{"question":"Which can?","options":[{"label":"The big one"}]}]}""")
        PlatformTestUtil.waitWithEventsDispatching("it still waits", { waiting.isDone }, 10)
        settle()
        does("answer", "Water", ""","answers":{"Which can?":"The big one"}""")
        assertEquals("working", state("Water"))
        assertEquals("Which can?\nThe big one", sent("Water").string("message"))
        report(agent, "blocked", "I need to know the can.")
        assertEquals("it goes on at once", "working", state("Water"))
        assertEquals("Which can?", prompts().single())
    }

    fun `test after a restart everything is where it was`() {
        val agent = start("Water")
        report(agent)
        // What was saved, without the sessions being there yet.
        val saved = memory.boardTasks.single()
        assertEquals(agent.id to TaskList.fingerprint("Water the roses\nOnly in the evening."), saved.session to saved.approved)
        manager.reload(agent)
        settle()
        assertEquals("coming back is not working", "check", state("Water"))
        assertEquals("It is done.", shown("Water").string("said"))
        hook(manager.sessions.single(), "SessionStart")
        assertEquals("check", state("Water"))
        assertEquals("nothing is noted twice", 1, Files.readString(list).lines().count { "done: It is done." in it })
    }

    fun `test what is decided in the file counts`() {
        val agent = start("Water")
        report(agent)
        write(Files.readString(list).replace("- [?]", "- [!]"))
        read()
        assertEquals("ready", state("Water"))
        assertNull(tasks.sessionOf(shown("Water").string("key")!!))
        assertTrue("its session is left alone", agent in manager.sessions)
    }

    fun `test categories and their notes`() {
        fun places() = tasks.picture()!!.getAsJsonArray("places").map { it.asJsonObject }
        assertEquals("The beds are numbered from the gate.", places().first().string("note"))
        assertNull(ask("notePlace", more = ""","name":"Shed","note":"The key hangs inside.""""))
        assertEquals("The key hangs inside.", places().last().string("note"))
        assertNull(ask("addPlace", more = ""","name":"Pond""""))
        assertEquals("There is already a category called Pond.", ask("addPlace", more = ""","name":"pond""""))
        assertNotNull("it was not seen like this", ask("removePlace", more = ""","name":"Garden","seen":"0""""))
        assertNull(ask("removePlace", more = ""","name":"Garden","seen":"${places().first().string("seen")}""""))
        assertEquals(listOf("Shed", "Pond"), places().map { it.string("name") })
    }

    fun `test the project's own instructions go into every prompt`() {
        Files.writeString(root.resolve(BoardSettings.FILE), """{"instructions":"agents.md"}""")
        Files.writeString(root.resolve("agents.md"), "Leave the gnomes alone.")
        assertTrue("Leave the gnomes alone." in promptOf(start("Water")))
    }

    fun `test what the project wants of its reports goes into every prompt, and a message says where it is`() {
        val guide = ReportGuide.fileIn(root)
        assertEquals(root.resolve(".claude-grid/report.md"), guide)
        Files.writeString(guide, "Show me the roses from the gate.")
        assertEquals("what is there already is left alone", "Show me the roses from the gate.", Files.readString(ReportGuide.fileIn(root)))
        val agent = start("Water")
        val prompt = promptOf(agent)
        assertTrue(prompt.endsWith("it counts:\n\nShow me the roses from the gate."))
        assertTrue("`slides` of report_result" in prompt)
        report(agent)
        goesOn("Water", "The tulips, too")
        val sent = terminals.last().prompts.last()
        assertTrue(sent, sent.startsWith("The tulips, too") && ".claude-grid/report.md" in sent)
    }

    // --- Slides ---

    private fun file(name: String, content: String = name): Path =
        Files.writeString(Files.createDirectories(root.resolve("out")).resolve(name), content)

    /** Reports with [slides], in JSON. Returns why that was refused. */
    private fun show(agent: ClaudeSession, slides: String): String? {
        val answer = callLater(Caller.Pane(agent.id), GridApi.REPORT_RESULT, """{"outcome":"done","summary":"They are wet.","slides":$slides}""")
        PlatformTestUtil.waitWithEventsDispatching("no answer", { answer.isDone }, 20)
        val result = answer.get()!!.getAsJsonObject("result")
        if (result["isError"].asBoolean) return result.getAsJsonArray("content")[0].asJsonObject.string("text")
        hook(agent, "Stop")
        settle()
        return null
    }

    private fun kept(address: String?): Path? = SlideFiles.find(address!!.substringAfter(GridHttpHandler.PREFIX + GridHttpHandler.SLIDES))

    fun `test an agent shows its result, with copies of the files`() {
        val agent = start("Water")
        val now = file("roses.png", "wet")
        val before = file("old.png", "dry")
        assertNull(show(agent, """[
            {"title":"Wet roses","text":"From the gate.","show":[{"file":"$now","before":"$before","caption":"In the evening"}]},
            {"title":"How it drips","show":[{"file":"${file("drop.OPUS")}"},{"file":"$now"}]},
            {"title":"Try it"}]"""))
        val task = shown("Water")
        assertEquals("check" to "They are wet.", task.string("state") to task.string("said"))
        val slides = task.getAsJsonArray("slides").map { it.asJsonObject }
        assertEquals(listOf("Wet roses", "How it drips", "Try it"), slides.map { it.string("title") })
        assertEquals(listOf("From the gate.", null, null), slides.map { it.string("text") })
        val picture = slides[0].getAsJsonArray("show").single().asJsonObject
        assertEquals("picture" to "In the evening", picture.string("kind") to picture.string("caption"))
        val sound = slides[1].getAsJsonArray("show")[0].asJsonObject
        assertEquals("sound", sound.string("kind"))
        assertTrue("the web server knows no .opus", sound.string("src")!!.endsWith(".ogg"))
        assertNotNull(kept(sound.string("src")))
        assertEquals("one copy is enough", picture.string("src"), slides[1].getAsJsonArray("show")[1].asJsonObject.string("src"))

        Files.writeString(now, "changed later")
        Files.delete(before)
        assertEquals("wet" to "dry", Files.readString(kept(picture.string("src"))!!) to Files.readString(kept(picture.string("before"))!!))

        val saved = agent.report!!.slides!!
        assertEquals("they survive a restart of the IDE", saved, Slides.of(saved.toJson()))
        manager.close(agent)
        settle()
        assertEquals("and the end of the session", 3, shown("Water").getAsJsonArray("slides").size())
        does("accept", "Water")
        assertNotNull("it may have been a mistake", manager.closedSessions.first().reportSlides)
        assertNull(bringBack("Water"))
        assertEquals(slides, shown("Water").getAsJsonArray("slides").map { it.asJsonObject })
        does("accept", "Water")

        write(Files.readString(list) + "\n## Shed\n\n" + (1..BoardTasks.KEPT_SLIDES).joinToString("\n") { "- [?] Tool ${'A' + it} <!-- ${it + 10} ok=1 -->" } + "\n")
        read()
        for (number in 1 until BoardTasks.KEPT_SLIDES) does("accept", "Tool ${'A' + number}")
        assertNotNull(manager.closedSessions.first().reportSlides)
        does("accept", "Tool ${'A' + BoardTasks.KEPT_SLIDES}")
        assertNull("nobody will look at them again", manager.closedSessions.first().reportSlides)
        assertEquals("They are wet.", manager.closedSessions.first().reportSummary)
    }

    fun `test it is saved that slides are not needed any more`() {
        val agent = start("Water")
        assertNull(show(agent, """[{"title":"A","show":[{"file":"${file("a.png")}"}]}]"""))
        manager.close(agent)
        val state = ClaudeGridState.getInstance(project)
        val before = state.stateModificationCount
        manager.dropSlides(agent.id)
        assertNull(manager.closedSessions.single().reportSlides)
        assertTrue(state.stateModificationCount > before)
    }

    fun `test slides that cannot be shown are refused all at once, and nothing is reported`() {
        val agent = start("Water")
        val refusal = show(agent, """[
            {"title":"A","show":[{"file":"${file("film.mp4")}"},{"file":"gone.png"},{"file":"${file("empty.png", "")}"},{"file":"${file("a.png")}","before":"${file("a.wav")}"},{"caption":"x"}]},
            {"text":"${"long ".repeat(400)}"},
            {"title":"C","show":"a.png"}]""")!!
        for (part in listOf(
            "slides[0].show[0].file", "ffmpeg -i in.mp4", "slides[0].show[1].file: there is no file", "empty.png is empty", "slides[0].show[3]: file and before have to be of the same kind",
            "slides[0].show[4] needs a file", "slides[1] needs a title", "slides[1].text has 1999 characters", "slides[2].show has to be a list",
        )) assertTrue("$part in $refusal", part in refusal)
        assertNull(agent.report)
        assertEquals("working", state("Water"))
        assertTrue("slides has to be a list" in show(agent, "7")!!)
        assertNull("a report without them is fine", show(agent, "[]"))
        assertNull(shown("Water")["slides"])
    }

    fun `test only the board has a place for slides`() {
        manager.agentControl = true
        val worker = createWorker()
        assertTrue("without them" in failure(Caller.Pane(worker.id), GridApi.REPORT_RESULT, """{"outcome":"done","summary":"s","slides":[{"title":"A"}]}"""))
        assertNull(worker.report)
    }

    fun `test files of slides that nobody needs are deleted`() {
        val place = SlideFiles.placeOf(project)
        val (used, unused) = List(2) { SlideFiles.take(JsonParser.parseString("""[{"title":"A","show":[{"file":"${file("a.png")}"}]}]"""), root, place).folder }
        fun there(folder: String) = SlideFiles.find("$folder/0.png") != null
        SlideFiles.sweep(place, setOf(used))
        assertTrue("it may be about to be reported", there(unused))
        SlideFiles.sweep(place, setOf(used), System.currentTimeMillis() + 3_600_000)
        assertTrue(there(used))
        assertFalse(there(unused))
        for (elsewhere in listOf("../hook-settings.json", "$used/../../../mcp.json", used, "$used/", "/$used/0.png")) assertNull(elsewhere, SlideFiles.find(elsewhere))
        SlideFiles.sweep(place, emptySet(), System.currentTimeMillis() + 3_600_000)
    }

    // --- Pictures the user has pasted ---

    /** What begins like a PNG file. */
    private fun png(content: String) = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + content.toByteArray()
    private val pictures get() = root.resolve(".claude-grid/pictures")

    /** Returns the name of the picture, or why it was refused. */
    private fun paste(data: ByteArray): String {
        var answer: Pair<String?, String?>? = null
        tasks.addPicture(Base64.getEncoder().encodeToString(data)) { name, refusal -> answer = name to refusal }
        PlatformTestUtil.waitWithEventsDispatching("no answer", { answer != null }, 20)
        return answer!!.first ?: answer!!.second!!
    }

    private fun drop(text: String) {
        tasks.dropPictures(text)
        settle()
    }

    fun `test an agent is told where the pictures of the user are`() {
        val first = paste(png("a"))
        assertEquals("the same picture is one file", first, paste(png("a")))
        assertTrue(first, Regex("[0-9a-f]{16}\\.png").matches(first))
        assertTrue(paste(byteArrayOf(-1, 0xD8.toByte(), -1, 0)).endsWith(".jpg"))
        assertNull(ask("add", null, ""","place":"Shed","text":"Paint the door\nLike this:\n![](pictures/$first)""""))
        assertTrue("the list has it as Markdown", line(first).endsWith("![](pictures/$first)"))
        assertTrue(shown("Paint").string("text")!!.endsWith("![](pictures/$first)"))

        val agent = start("Paint")
        val path = pictures.resolve(first).toString()
        assertTrue(promptOf(agent), "Paint the door\nLike this:\n[A picture from the user, look at it with the Read tool: `$path`]" in promptOf(agent))

        val second = paste(png("b"))
        manager.questionsAnsweredOnBoard = true
        val waiting = hookLater(agent, "PreToolUse", ""","tool_name":"AskUserQuestion","tool_input":{"questions":[{"question":"Which red?","options":[{"label":"Dark"}]}]}""")
        settle()
        does("answer", "Paint", ""","answers":{"Which red?":"This one\n![](pictures/$second)"}""")
        assertTrue(waiting.get().toString(), pictures.resolve(second).toString() in waiting.get().toString())

        report(agent)
        does("reply", "Paint", ""","message":"Too dark:\n![](pictures/$second)"""")
        assertEquals("the user sees what they have written", "Too dark:\n![](pictures/$second)", shown("Paint").getAsJsonObject("sent").string("message"))
        does("start", "Paint")
        assertTrue(pictures.resolve(second).toString() in terminal("Paint").prompts.last())
    }

    fun `test the words name a picture by its number`() {
        val (first, second, third) = listOf("a", "b", "c").map { paste(png(it)) }
        assertNull(ask("add", null, ""","place":"Shed","text":"Paint the door in [Image #1]\nNot like [Image #2]\n![Image #1](pictures/$first) ![Image #2](pictures/$second)""""))
        assertEquals("the page goes on after that", 2, shown("Paint")["pictures"].asInt)
        assertNull("nothing to count", shown("Water")["pictures"])

        val agent = start("Paint")
        fun told(number: Int, name: String) = "[Image #$number, a picture from the user, look at it with the Read tool: `${pictures.resolve(name)}`]"
        assertTrue(promptOf(agent), "Paint the door in [Image #1]\nNot like [Image #2]\n${told(1, first)} ${told(2, second)}" in promptOf(agent))

        manager.questionsAnsweredOnBoard = true
        val waiting = hookLater(agent, "PreToolUse", ""","tool_name":"AskUserQuestion","tool_input":{"questions":[{"question":"Which red?","options":[{"label":"Dark"}]}]}""")
        settle()
        does("answer", "Paint", ""","answers":{"Which red?":"As in [Image #3]\n![Image #3](pictures/$third)"}""")
        waiting.get()
        assertEquals("an answer is in no text of the board any more", 3, shown("Paint")["pictures"].asInt)

        report(agent)
        does("reply", "Paint", ""","message":"[Image #4] is too dark\n![Image #4](pictures/$third)"""")
        assertEquals(4, shown("Paint")["pictures"].asInt)
        does("start", "Paint")
        assertTrue(terminal("Paint").prompts.last(), "[Image #4] is too dark\n${told(4, third)}" in terminal("Paint").prompts.last())
    }

    fun `test what stands for a picture is no title`() {
        val picture = paste(png("a"))
        val last = "![Image #1](pictures/$picture)"
        assertTrue("title" in ask("add", null, ""","place":"Shed","text":"[Image #1]\n$last"""")!!)
        assertNull("the words below it are the title", ask("add", null, ""","place":"Shed","text":"[Image #1]\n\nPaint this door\nIn red.\n$last""""))
        assertEquals("[Image #1] Paint this door\nIn red.\n$last", shown("[Image #1] Paint").string("text"))
        assertNull(ask("add", null, ""","place":"Shed","text":"Oil the lock\n[Image #1]\n$last""""))
        assertEquals("Oil the lock\n[Image #1]\n$last", shown("Oil").string("text"))
    }

    fun `test a task needs words, and a picture that is missing is not kept secret`() {
        val picture = paste(png("a"))
        assertTrue("title" in ask("add", null, ""","place":"Shed","text":"![](pictures/$picture)"""")!!)
        assertTrue("title" in ask("edit", shown("Water"), ""","place":"Garden","text":"![](pictures/$picture)"""")!!)
        Files.delete(pictures.resolve(picture))
        assertNull(ask("add", null, ""","place":"Shed","text":"Paint the door\n![](pictures/$picture)""""))
        assertTrue("missing on this computer" in promptOf(start("Paint")))
        assertTrue("no picture" in paste("<svg/>".toByteArray()))
    }

    fun `test a picture is deleted with the last text that has it`() {
        val (a, b, c) = listOf("a", "b", "c").map { paste(png(it)) }
        fun there() = listOf(a, b, c).filter { Files.exists(pictures.resolve(it)) }
        for (text in listOf("Paint the door\\n![](pictures/$a) ![](pictures/$b)", "Oil the lock\\n![](pictures/$b)")) assertNull(ask("add", null, ""","place":"Shed","text":"$text""""))
        assertEquals("one that is not sent yet stays", listOf(a, b, c), there())

        drop("![](pictures/$a) ![](pictures/$c)")
        assertEquals("a task still has the first one", listOf(a, b), there())
        does("edit", "Paint", ""","place":"Shed","text":"Paint the door\n![](pictures/$b)"""")
        assertEquals(listOf(b), there())
        does("remove", "Paint")
        assertEquals("the other task has it as well", listOf(b), there())

        report(start("Oil"))
        does("accept", "Oil")
        assertEquals("the archive has it", listOf(b), there())
        drop("![](pictures/$b)")
        assertEquals(listOf(b), there())
    }

    fun `test a picture that is being written about somewhere else stays`() {
        val picture = paste(png("a"))
        memory.boardDrafts = mutableMapOf("idea" to "Paint\n![](pictures/$picture)")
        drop("![](pictures/$picture)")
        assertTrue(Files.exists(pictures.resolve(picture)))
        memory.boardDrafts = mutableMapOf()
        drop("![](pictures/$picture)")
        assertFalse(Files.exists(pictures.resolve(picture)))
    }

    fun `test the page gets pictures only under the address it was told`() {
        val picture = paste(png("a"))
        val address = tasks.picture()!!.string("pictures")!!.substringAfter(GridHttpHandler.PREFIX + GridHttpHandler.PICTURES)
        assertEquals(pictures.resolve(picture), tasks.pictureAt(address + picture))
        Files.writeString(pictures.resolve("0123456789abcdef.txt"), "secret")
        for (elsewhere in listOf("other/$picture", picture, address, "${address}0123456789abcdef.png", "${address}0123456789abcdef.txt", "$address../TASKS.md")) assertNull(elsewhere, tasks.pictureAt(elsewhere))
    }

    fun `test pictures are not written through a link out of the project`() {
        val outside = Files.createTempDirectory("claude-grid-outside")
        try {
            Files.createSymbolicLink(pictures, outside)
        } catch (_: Exception) {
            return // Windows allows that only to some.
        }
        assertTrue("out of the project" in paste(png("a")))
        assertEquals(0, outside.toFile().list()!!.size)
        Files.delete(pictures)
        Files.delete(outside)
    }

    fun `test settings that cannot be used change nothing and are explained`() {
        val before = Files.readString(list)
        Files.writeString(root.resolve(BoardSettings.FILE), """{"tasks":"../elsewhere.md"}""")
        read()
        assertTrue(tasks.picture()!!.string("problem")!!.contains("not in the project"))
        assertTrue(ask("add", more = ""","text":"x","place":"Shed","approve":false""")!!.contains("not in the project"))
        assertEquals(before, Files.readString(list))
    }

    fun `test a task that could not be started is approved again`() {
        approve("Water")
        manager.terminalFactory = { _, _, _, _, _ -> error("no terminal") }
        assertNotNull(ask("start", shown("Water")))
        assertEquals("ready", state("Water"))
        assertTrue(line("Water").startsWith("- [!]"))
        manager.sessions.toList().forEach { ConversationTracker.forget(it.id); manager.close(it) }
    }

    /** What somebody types into the list in the editor, without saving it. */
    private fun type(text: String): Document {
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(list)!!
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(document.textLength, text) }
        return document
    }

    fun `test an agent that does not begin waits for the user in its pane`() {
        tasks.startTime = 400
        approve("Water")
        does("start", "Water")
        assertEquals("working", state("Water"))
        PlatformTestUtil.waitWithEventsDispatching("still said to be working", { state("Water") == "ask" }, 5)
        assertTrue("folder can be trusted" in shown("Water").string("permission")!!)
        assertFalse(shown("Water")["answerable"].asBoolean)
        assertSize(1, tasks.waiting())
        val agent = tasks.sessionOf(shown("Water").string("key")!!)!!
        hook(agent, "SessionStart")
        hook(agent, "UserPromptSubmit")
        settle()
        assertEquals("working", state("Water"))
        assertTrue("nothing of this is noted in the list", line("Water").startsWith("- [~]"))
    }

    fun `test what was typed in the editor and not saved is kept`() {
        val document = type("- [ ] Typed\n")
        approve("Water")
        assertTrue("Typed" in Files.readString(list))
        assertEquals("idea", state("Typed"))
        PlatformTestUtil.waitWithEventsDispatching("the editor does not show the change", { "- [!] Water" in document.text }, 10)
        assertEquals(Files.readString(list), document.text)
    }

    fun `test the board and the editor write one after the other`() {
        approve("Water")
        val document = type("- [ ] Typed\n")
        assertNull(ask("unapprove", shown("Water")))
        assertTrue("Typed" in Files.readString(list))
        PlatformTestUtil.waitWithEventsDispatching("the editor does not show the change", { "- [ ] Water" in document.text }, 10)
        assertEquals(Files.readString(list), document.text)
        type("- [ ] Typed again\n")
        approve("Water")
        assertTrue("Typed again" in Files.readString(list))
    }

    fun `test nothing gets lost however fast the editor and the board take turns`() {
        for (turn in 1..25) {
            type("- [ ] Typed $turn\n")
            does(if (state("Water") == "idea") "approve" else "unapprove", "Water")
            assertTrue("turn $turn", "Typed $turn\n" in Files.readString(list))
        }
    }

    fun `test saving in the editor never shows an empty board`() {
        val seen = mutableSetOf<Int>()
        val connection = project.messageBus.connect(testRootDisposable)
        connection.subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun tasksChanged() { seen += tasks.picture()!!.getAsJsonArray("tasks").size() }
        })
        for (turn in 1..25) {
            FileDocumentManager.getInstance().saveDocument(type("- [ ] Typed $turn\n"))
            read()
            assertEquals("idea", state("Typed $turn"))
        }
        assertFalse(0 in seen)
    }

    fun `test names of the page stay apart`() {
        val names = PageKeys()
        assertEquals("new-a", names.name("new-a"))
        names.rename("new-a", "12")
        assertEquals("new-a" to "12", names.name("12") to names.key("new-a"))
        assertEquals("the same idea once more", "new-a'", names.name("new-a"))
        assertEquals("new-a", names.key("new-a'"))
        names.keep(listOf("new-a"))
        assertEquals("nobody has this name any more", "7", names.key("7"))
    }

    fun `test the panes know their tasks`() {
        val agent = start("Water")
        assertEquals(shown("Water").string("key"), tasks.taskOf(agent))
        assertNull(tasks.taskOf(manager.createSession()))
        assertEquals(SessionStatus.WORKING, agent.status)
    }

    private companion object {
        /** With a limit of one. */
        const val BUSY = "The agent is busy by now. Start it again if you want it anyway."
    }
}
