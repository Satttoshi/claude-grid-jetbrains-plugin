package dev.claudegrid.board

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.google.gson.JsonObject
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.UIUtil
import dev.claudegrid.session.BOARD_OWNER
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.WorkerSpec
import dev.claudegrid.session.ConversationTracker
import dev.claudegrid.session.FakeTerminal
import dev.claudegrid.state.ClaudeGridState
import dev.claudegrid.ui.GridPanel
import dev.claudegrid.ui.GridView
import dev.claudegrid.ui.ViewSwitchAction
import dev.claudegrid.ui.GridWithBoard
import dev.claudegrid.ui.SessionPane
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JRadioButton

/** The board beside the panes. */
class BoardTest : BasePlatformTestCase() {
    private lateinit var manager: ClaudeSessionManager
    private lateinit var board: BoardManager
    private lateinit var browsers: FakeBrowsers
    private lateinit var root: Path

    private val grid get() = UIUtil.findComponentOfType(host, GridPanel::class.java)!!
    private fun part(view: GridView) = UIUtil.findComponentsOfType(host.switch, JRadioButton::class.java)[view.ordinal]
    private val host by lazy { GridWithBoard.create(project, testRootDisposable) }

    override fun setUp() {
        super.setUp()
        manager = ClaudeSessionManager.getInstance(project)
        manager.terminalFactory = { _, workDir, name, env, seen -> FakeTerminal(workDir, name, env, seen = seen) }
        board = BoardManager.getInstance(project)
        root = Files.createTempDirectory("claude-grid-board")
        BoardTasks.getInstance(project).root = root
        // No test asks the real Claude.
        BoardTasks.getInstance(project).askClaude = { _, _ -> error("not here") }
        board.linking = false
        use(FakeBrowsers())
    }

    override fun tearDown() {
        // The platform empties the fields of a test.
        val folder = root
        try {
            ClaudeGridState.getInstance(project).state.apply { board = false; boardShown = true; boardOpen = null; boardDrafts = mutableMapOf(); boardWidth = 400; boardAlone = false; boardButtons = mutableListOf(); boardTasks = mutableListOf(); boardQueue = mutableListOf(); boardLinks = mutableListOf(); boardLinking = true }
            settle()
            manager.sessions.toList().forEach { ConversationTracker.forget(it.id); manager.close(it) }
            manager.clearClosed()
        } finally {
            super.tearDown()
            folder.toFile().deleteRecursively()
        }
    }

    /** Whatever the board was asked for is done after this. */
    private fun settle() {
        var done = false
        BoardTasks.getInstance(project).ask(JsonObject().apply { addProperty("do", "nothing") }) { done = true }
        PlatformTestUtil.waitWithEventsDispatching("the board does not answer", { done }, 20)
    }

    private fun updated(action: AnAction) =
        TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project)).also { action.update(it) }.presentation
    private fun shown(action: AnAction) = updated(action).isVisible

    private fun use(fake: FakeBrowsers) {
        browsers = fake
        ApplicationManager.getApplication().replaceService(BoardBrowsers::class.java, fake, testRootDisposable)
    }

    private fun size(width: Int) {
        host.setBounds(0, 0, width, 600)
        host.doLayout()
    }

    fun `test nothing but the switch is there until the user switches it on`() {
        size(1200)
        assertFalse(board.enabled)
        assertFalse(host.boardVisible)
        assertEquals(1200, grid.width)
        assertTrue(shown(ViewSwitchAction(host.switch)))
        assertTrue(part(GridView.PANES).isSelected)
        assertEmpty(browsers.made)

        board.enabled = true
        host.doLayout()
        assertTrue(host.boardVisible)
        assertSize(1, browsers.made)
        assertEquals(1200 - 400 - 6, grid.width)

        board.enabled = false
        host.doLayout()
        assertFalse(host.boardVisible)
        assertTrue(browsers.made.single().disposed)
        assertEquals(1200, grid.width)
        assertTrue(part(GridView.PANES).isSelected)
    }

    fun `test choosing the board in the switch switches it on`() {
        size(1200)
        part(GridView.BOARD).doClick()
        assertTrue(board.enabled)
        assertEquals("it comes up as asked for", GridView.BOARD, host.view)
        assertSize(1, browsers.made)

        part(GridView.PANES).doClick()
        assertTrue("the grid only hides it, so agents can still say that they wait", board.enabled)
        assertEquals(GridView.PANES, host.view)

        board.enabled = false
        part(GridView.BOTH).doClick()
        assertTrue(board.enabled)
        assertEquals(GridView.BOTH, host.view)
    }

    fun `test the switch and the shortcut switch the board on in a narrow window`() {
        size(500)
        part(GridView.BOARD).doClick()
        assertTrue(board.enabled)
        assertEquals(GridView.BOARD, host.view)

        board.enabled = false
        assertEquals(GridView.PANES, host.view)
        assertTrue(shown(ActionManager.getInstance().getAction("ClaudeGrid.ToggleBoard")))
        host.toggleBoard()
        assertTrue(board.enabled)
        assertEquals(GridView.BOARD, host.view)
    }

    fun `test a hidden board keeps its page and starts no second one`() {
        board.enabled = true
        size(1200)
        host.show(GridView.PANES)
        assertFalse(host.boardVisible)
        assertFalse(board.shown)
        host.show(GridView.BOTH)
        assertTrue(host.boardVisible)
        assertFalse(browsers.made.single().disposed)
    }

    fun `test a board that was hidden starts no browser`() {
        board.enabled = true
        board.shown = false
        size(1200)
        assertEmpty(browsers.made)
    }

    fun `test the switch shows the panes, the board or both`() {
        val session = manager.createSession()
        board.enabled = true
        size(1200)
        assertEquals(GridView.BOTH, host.view)
        assertTrue(part(GridView.BOTH).isSelected)

        part(GridView.BOARD).doClick()
        assertEquals(GridView.BOARD, host.view)
        assertFalse(grid.isVisible)
        host.doLayout()
        assertEquals(1200, browsers.made.single().component.parent.width)
        assertFalse((session.terminal as FakeTerminal).disposed)

        part(GridView.PANES).doClick()
        assertEquals(GridView.PANES, host.view)
        host.toggleBoard()
        assertEquals("the shortcut brings back what was there", GridView.BOARD, host.view)

        part(GridView.BOTH).doClick()
        assertEquals(GridView.BOTH, host.view)
        host.show(GridView.PANES)
        assertTrue("the switch follows", part(GridView.PANES).isSelected)
        host.toggleBoard()
        assertEquals(GridView.BOTH, host.view)
    }

    fun `test a pane that is asked for comes back from behind the board`() {
        manager.createSession()
        board.enabled = true
        size(1200)
        host.show(GridView.BOARD)
        manager.createSession()
        assertEquals(GridView.PANES, host.view)
    }

    private fun begins() = manager.createWorker(WorkerSpec(BOARD_OWNER, "Water the roses", "Water the roses")).terminal as FakeTerminal

    fun `test an agent starts at once where nobody sees its pane, and with the size of its pane where somebody does`() {
        assertFalse("there are no panes yet", begins().seen)
        size(1200)
        // From here on the host is on the screen, as far as Swing can tell.
        host.addNotify()
        assertTrue(begins().seen)
        part(GridView.BOARD).doClick()
        assertFalse("behind the board its pane may not be seen for hours", begins().seen)
        part(GridView.BOTH).doClick()
        assertTrue(begins().seen)
        host.removeNotify()
        assertFalse("the tool window is closed", begins().seen)
    }

    fun `test what was open the last time starts behind the board as well`() {
        fun restored(): FakeTerminal {
            val saved = ClaudeGridState.getInstance(project).state.sessions.toList()
            val old = manager
            manager = ClaudeSessionManager(project).also { it.terminalFactory = old.terminalFactory }
            Disposer.register(testRootDisposable, manager)
            project.replaceService(ClaudeSessionManager::class.java, manager, testRootDisposable)
            old.sessions.toList().forEach { old.close(it) }
            ClaudeGridState.getInstance(project).state.sessions = saved.toMutableList()
            GridWithBoard.create(project, testRootDisposable)
            return manager.sessions.single().terminal as FakeTerminal
        }
        manager.createSession()
        assertTrue("its pane is there in a moment", restored().seen)
        board.enabled = true
        board.alone = true
        assertFalse(restored().seen)
    }

    fun `test a board that is switched off gives the room back to the panes`() {
        board.enabled = true
        size(1200)
        host.show(GridView.BOARD)
        board.enabled = false
        assertTrue(grid.isVisible)
    }

    fun `test a board alone stays in front when the window gets narrow and wide again`() {
        board.enabled = true
        size(1200)
        host.show(GridView.BOARD)
        size(500)
        assertEquals(GridView.BOARD, host.view)
        host.show(GridView.PANES)
        assertEquals(GridView.PANES, host.view)
        size(1200)
        assertEquals("whoever is typing in a pane keeps it", GridView.PANES, host.view)
    }

    fun `test in a narrow window the switch chooses between panes and board`() {
        val session = manager.createSession()
        board.enabled = true
        size(1200)
        size(500)
        assertFalse("the panes stay in front", host.boardVisible)
        assertTrue(grid.isVisible)
        assertFalse("there is no room for both", part(GridView.BOTH).isEnabled)

        part(GridView.BOARD).doClick()
        assertTrue(host.boardVisible)
        assertFalse(grid.isVisible)
        part(GridView.PANES).doClick()
        assertFalse(host.boardVisible)
        assertTrue(grid.isVisible)
        assertFalse((session.terminal as FakeTerminal).disposed)

        size(1200)
        assertTrue("there is room again", host.boardVisible && grid.isVisible)
        assertSize(1, browsers.made)
    }

    fun `test a pane that is asked for comes to the front of a narrow window`() {
        manager.createSession()
        manager.createSession()
        board.enabled = true
        size(500)
        host.showBoard(focus = false)
        assertFalse(grid.isVisible)
        manager.focusNext(1)
        assertTrue(grid.isVisible)
    }

    fun `test the board leaves room for the panes`() {
        board.enabled = true
        board.width = 5000
        size(1000)
        assertEquals(360, grid.width)
    }

    fun `test what was typed and the open task are kept`() {
        board.enabled = true
        size(1200)
        val page = browsers.made.single()
        page.say("""{"version":${BoardPage.VERSION},"do":"draft","name":"idea","text":"Show the moon"}""")
        page.say("""{"version":${BoardPage.VERSION},"do":"open","key":"t31"}""")
        assertEquals(mapOf("idea" to "Show the moon"), board.drafts)
        assertEquals("t31", board.open)

        board.enabled = false
        board.enabled = true
        assertTrue(browsers.made.last().page.contains(""""drafts":{"idea":"Show the moon"},"open":"t31""""))

        browsers.made.last().say("""{"version":${BoardPage.VERSION},"do":"draft","name":"idea","text":""}""")
        assertEmpty(board.drafts.entries)
    }

    fun `test slides get the whole tool window, and give it back`() {
        val session = manager.createSession()
        board.enabled = true
        size(1200)
        val page = browsers.made.single()
        fun present(on: Boolean) = page.say("""{"version":${BoardPage.VERSION},"do":"present","on":$on}""")
        present(true)
        assertEquals(GridView.BOARD, host.view)
        host.doLayout()
        assertEquals(1200, page.component.parent.width)
        assertFalse("that is not what the user has chosen", board.alone)
        assertFalse((session.terminal as FakeTerminal).disposed)
        present(false)
        assertEquals(GridView.BOTH, host.view)

        present(true)
        size(500)
        assertEquals("they stay when the window gets narrow", GridView.BOARD, host.view)
        size(1200)
        part(GridView.BOTH).doClick()
        assertEquals("the switch still works", GridView.BOTH, host.view)
        present(true)
        manager.createSession()
        assertTrue("a pane that is asked for comes to the front", host.gridVisible)
        host.show(GridView.BOARD)
        present(true)
        present(false)
        assertEquals("whoever had only the board has it again", GridView.BOARD, host.view)
    }

    fun `test the switch comes before the buttons in a narrow title bar`() {
        size(400)
        assertFalse(board.enabled)
        assertFalse(host.showsPaneButtons || host.showsGridButtons)
        assertTrue(host.switch.compact)
        assertTrue(part(GridView.BOTH).isVisible && host.showsAgentButton)
        size(360)
        assertFalse("the last part must not be cut off", part(GridView.BOTH).isVisible)
        assertTrue(host.showsAgentButton)
        size(320)
        assertFalse(host.showsAgentButton)
        size(600)
        assertTrue(host.showsGridButtons && !host.showsPaneButtons)
        size(1200)
        assertTrue(host.showsPaneButtons && host.showsGridButtons)
        assertFalse(host.switch.compact)
        host.show(GridView.BOARD)
        assertFalse("there are no panes to see", host.showsPaneButtons || host.showsGridButtons)
    }

    fun `test the board needs no agent control, but its agents have the limit`() {
        val limit = ActionManager.getInstance().getAction("ClaudeGrid.ParallelLimit")
        assertFalse(updated(limit).isEnabled)
        board.enabled = true
        assertTrue(updated(limit).isEnabled)
        assertFalse(manager.agentControl)
    }

    fun `test only web addresses are opened`() {
        val opened = mutableListOf<String>()
        val browse = board.browse
        Disposer.register(testRootDisposable) { board.browse = browse }
        board.browse = { opened += it }
        board.enabled = true
        size(1200)
        for (url in listOf("https://example.org/pull/12", "file:///C:/Windows/notepad.exe", "javascript:alert(1)", "https://example.org/a b", "notepad")) {
            browsers.made.single().say("""{"version":${BoardPage.VERSION},"do":"browse","url":"$url"}""")
        }
        assertEquals(listOf("https://example.org/pull/12"), opened)
    }

    fun `test the user's own buttons are kept`() {
        board.enabled = true
        size(1200)
        browsers.made.single().say("""{"version":${BoardPage.VERSION},"do":"buttons","buttons":[{"id":"b1","name":"Submit","prompt":"/submit"}]}""")
        assertEquals(listOf(OwnButton("b1", "Submit", "/submit")), board.buttons)

        board.enabled = false
        board.enabled = true
        assertTrue(browsers.made.last().page.contains(""""buttons":[{"id":"b1","name":"Submit","prompt":"/submit"}]"""))
    }

    fun `test the page hears nothing before it is ready, then how it looks and whether it is seen`() {
        board.enabled = true
        size(1200)
        val page = browsers.made.single()
        Files.createDirectories(root.resolve(".claude-grid"))
        Files.writeString(root.resolve(".claude-grid/TASKS.md"), "## Garden\n\n- [ ] Read after the page was made\n")
        BoardTasks.getInstance(project).refresh()
        settle()
        assertEmpty(page.told)
        page.say("""{"version":${BoardPage.VERSION},"do":"ready"}""")
        assertEquals(listOf("look", "state", "seen"), page.told.map { it["is"].asString })
        settle()
        assertEquals("what has not changed is not told again", 1, page.told.count { it["is"].asString == "state" })
    }

    /** The page as the user has it in front of them, with one task in the list. */
    private fun pageWith(list: String): FakeBrowser {
        Files.createDirectories(root.resolve(".claude-grid"))
        Files.writeString(root.resolve(".claude-grid/TASKS.md"), list)
        board.enabled = true
        size(1200)
        return browsers.made.single().also { it.say("""{"version":${BoardPage.VERSION},"do":"ready"}"""); settle() }
    }

    private fun FakeBrowser.last(what: String) = told.last { it["is"].asString == what }
    private fun FakeBrowser.task(): JsonObject {
        // What was read before the page was made is already in its first picture and not told again.
        val state = told.lastOrNull { it["is"].asString == "state" }?.getAsJsonObject("state") ?: BoardTasks.getInstance(project).picture()!!
        return state.getAsJsonArray("tasks").single().asJsonObject
    }

    /** What the user does with the only task. */
    private fun FakeBrowser.act(what: String): JsonObject {
        say("""{"version":${BoardPage.VERSION},"id":7,"do":"$what","key":${task()["key"]},"seen":${task()["seen"]}}""")
        settle()
        return last("answer").also { assertEquals(7, it["id"].asInt) }.getAsJsonObject("answer")
    }

    fun `test the page gets the tasks of the project and changes them`() {
        val page = pageWith("## Garden\n\n- [ ] Water the roses\n")
        assertEquals("Water the roses" to "idea", page.task()["text"].asString to page.task()["state"].asString)
        assertTrue(page.act("approve")["ok"].asBoolean)
        assertEquals("ready", page.task()["state"].asString)
        page.act("accept").let { assertEquals(false to "There is nothing to accept yet.", it["ok"].asBoolean to it["error"].asString) }
        val before = page.told.map { it["is"].asString }
        assertEquals("the page knows the change before it gets the answer", "answer", before.last())
    }

    fun `test the page gets the archive when it asks for it`() {
        val page = pageWith("## Garden\n\n- [?] Water the roses <!-- 3 -->\n")
        assertTrue(page.act("accept")["ok"].asBoolean)
        page.say("""{"version":${BoardPage.VERSION},"id":8,"do":"archive"}""")
        settle()
        val answer = page.last("answer").also { assertEquals(8, it["id"].asInt) }.getAsJsonObject("answer")
        assertEquals("Water the roses", answer.getAsJsonArray("archive").single().asJsonObject["text"].asString)
        assertFalse("only then", page.last("state").toString().contains("roses"))
    }

    fun `test a pasted picture gets its name as the answer`() {
        val page = pageWith("## Garden\n\n- [ ] Water the roses\n")
        fun paste(data: String): JsonObject {
            page.say("""{"version":${BoardPage.VERSION},"id":7,"do":"picture","data":"$data"}""")
            settle()
            return page.last("answer").also { assertEquals(7, it["id"].asInt) }.getAsJsonObject("answer")
        }
        val name = paste("iVBORw0KGgoA").let { assertTrue(it["ok"].asBoolean); it["picture"].asString }
        val file = root.resolve(".claude-grid/pictures/$name")
        assertTrue(Files.exists(file))
        paste("AAAA").let { assertEquals(false to null, it["ok"].asBoolean to it["picture"]) }
        page.say("""{"version":${BoardPage.VERSION},"do":"drop","text":"![](pictures/$name)"}""")
        settle()
        assertFalse(Files.exists(file))
    }

    fun `test closing the project while a question is open causes no error`() {
        val folder = Files.createTempDirectory("claude-grid-board")
        Files.createDirectories(folder.resolve(".claude-grid"))
        Files.writeString(folder.resolve(".claude-grid/TASKS.md"), "## Garden\n\n- [ ] Water the roses\n")
        val other = PlatformTestUtil.loadAndOpenProject(folder, testRootDisposable)
        try {
            val sessions = ClaudeSessionManager.getInstance(other).also { it.terminalFactory = manager.terminalFactory }
            BoardManager.getInstance(other).enabled = true
            // Like the content of a tool window, it goes with a service, which is after the project itself.
            GridWithBoard.create(other, sessions).apply { setSize(1200, 600); doLayout() }
            val page = browsers.made.last()
            page.say("""{"version":${BoardPage.VERSION},"do":"ready"}""")
            val agent = sessions.createWorker(WorkerSpec(BOARD_OWNER, "Water the roses", "Water the roses"))
            sessions.questionsAnsweredOnBoard = true
            val answer = sessions.takeQuestion(agent, JsonObject())
            assertFalse(answer.isDone)
            PlatformTestUtil.forceCloseProjectWithoutSaving(other)
            assertTrue(page.disposed)
            assertTrue("Claude does not wait for an answer any more", answer.isDone)
        } finally {
            if (!other.isDisposed) PlatformTestUtil.forceCloseProjectWithoutSaving(other)
            folder.toFile().deleteRecursively()
        }
    }

    fun `test everything is drawn again once a change has settled`() {
        val page = pageWith("## Garden\n\n- [ ] Water the roses\n")
        PlatformTestUtil.waitWithEventsDispatching("not drawn again", { page.redrawn == 1 }, 5)
        page.act("approve")
        PlatformTestUtil.waitWithEventsDispatching("not drawn again", { page.redrawn == 2 }, 5)
    }

    fun `test the colours of the project are used as soon as they are read`() {
        val page = pageWith("## Garden\n\n- [ ] Water the roses\n")
        fun accent() = page.last("look").getAsJsonObject("look").getAsJsonObject("colours")["accent"].asString.lowercase()
        assertFalse(accent() == "#aa3377")
        Files.writeString(root.resolve(".claude-grid/board.json"), """{"colours":{"dark":{"accent":"#aa3377"},"light":{"accent":"#aa3377"}}}""")
        BoardTasks.getInstance(project).refresh()
        settle()
        assertEquals("#aa3377", accent())
    }

    fun `test a task and its pane know each other`() {
        val own = manager.createSession()
        val page = pageWith("## Garden\n\n- [ ] Water the roses\n")
        page.act("approve")
        page.act("start")
        val agent = manager.sessions.single { it.isWorker }
        val key = page.task()["key"].asString
        val pane = UIUtil.findComponentsOfType(grid, SessionPane::class.java).single { it.session === agent }

        page.say("""{"version":${BoardPage.VERSION},"do":"point","key":"$key"}""")
        assertTrue(pane.pointedAt)
        page.say("""{"version":${BoardPage.VERSION},"do":"point","key":null}""")
        assertFalse(pane.pointedAt)

        val publisher = project.messageBus.syncPublisher(ClaudeGridListener.TOPIC)
        board.open = null
        publisher.paneEntered(own)
        assertNull("its pane has no task", board.open)
        publisher.paneEntered(agent)
        assertEquals(key, page.last("chosen")["key"].asString)
        assertEquals("the name that is still known after a restart", "1", board.open)

        manager.minimize(agent, focusNext = false)
        manager.focusedId = own.id
        page.say("""{"version":${BoardPage.VERSION},"do":"show","key":"$key","focus":false}""")
        assertFalse("a click brings it out of the dock", agent.minimized)
        assertEquals("and leaves the focus where it is", own.id, manager.focusedId)
        page.say("""{"version":${BoardPage.VERSION},"do":"show","key":"$key","focus":true}""")
        assertEquals(agent.id, manager.focusedId)
    }

    fun `test a task waits for the user until it is accepted`() {
        val page = pageWith("## Garden\n\n- [?] Water the roses <!-- 1 -->\n")
        assertEquals("check", page.task()["state"].asString)
        assertSize(1, BoardTasks.getInstance(project).waiting())
        assertEquals("the board is seen", 0, host.switch.waiting)
        host.show(GridView.PANES)
        assertEquals(1, host.switch.waiting)
        page.act("accept")
        assertEmpty(BoardTasks.getInstance(project).waiting())
        assertEquals(0, host.switch.waiting)
    }

    fun `test messages of another version or that are none are ignored`() {
        board.enabled = true
        size(1200)
        val page = browsers.made.single()
        page.say("""{"version":1,"do":"open","key":"t31"}""")
        page.say("nonsense")
        assertNull(board.open)
    }

    fun `test without a browser the board says why`() {
        use(FakeBrowsers(whyNot = "No browser here."))
        board.enabled = true
        size(1200)
        assertTrue(host.boardVisible)
        assertEquals("No browser here.", UIUtil.findComponentsOfType(host, JBLabel::class.java).single { it.text == "No browser here." }.text)
        assertEmpty(browsers.made)
        Disposer.dispose(host)
    }
}
