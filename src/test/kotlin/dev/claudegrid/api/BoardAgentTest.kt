package dev.claudegrid.api

import com.google.gson.JsonParser
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.UIUtil
import dev.claudegrid.session.BOARD_OWNER
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ConversationTracker
import dev.claudegrid.session.SessionStatus
import dev.claudegrid.session.WorkerSpec
import dev.claudegrid.ui.GridPanel
import dev.claudegrid.ui.SessionPane
import java.nio.file.Files

/** What is different for the agents of the board, and what the panes tell it. */
class BoardAgentTest : GridApiTestCase() {
    private val question = ""","tool_name":"AskUserQuestion","tool_input":{"questions":[{"question":"Which colour?","header":"Colour","options":[{"label":"Blue"},{"label":"Red"}],"multiSelect":false}]}"""

    override fun tearDown() {
        manager.questionsAnsweredOnBoard = false
        super.tearDown()
    }

    private fun boardAgent(): ClaudeSession = manager.createWorker(WorkerSpec(BOARD_OWNER, "#1 Paint the shed", "Paint it"))
        .also { hook(it, "SessionStart"); hook(it, "UserPromptSubmit") }

    fun `test nobody but the board controls its agents, but they count for the limit`() {
        val agent = boardAgent()
        for (tool in listOf(GridApi.CLOSE_SESSION, GridApi.SEND_MESSAGE)) {
            assertTrue("not started by you" in failure(Caller.External, tool, """{"id":"${agent.id}","message":"Stop"}"""))
        }
        assertEquals(1, manager.activeWorkers.size)
        manager.maxParallel = 1
        assertTrue("at most 1" in failure(Caller.External, GridApi.CREATE_SESSION, """{"title":"T","prompt":"P","parallel":true}"""))
        call(Caller.Pane(agent.id), GridApi.REPORT_RESULT, """{"outcome":"done","summary":"Painted"}""")
        assertNotNull("agent control is not needed", agent.report)
    }

    fun `test the board answers a question of its agent`() {
        manager.questionsAnsweredOnBoard = true
        val agent = boardAgent()
        val waiting = hookLater(agent, "PreToolUse", question)
        assertFalse(waiting.isDone)
        assertEquals(SessionStatus.NEEDS_INPUT, agent.status)
        assertEquals("Which colour?", agent.question!!.getAsJsonArray("questions")[0].asJsonObject.string("question"))

        assertTrue(manager.answer(agent, mapOf("Which colour?" to "Blue")))
        val asked = JsonParser.parseString("{${question.substringAfter("\"tool_input\":{")}").asJsonObject.toString().removeSuffix("}")
        assertEquals(
            """{"hookSpecificOutput":{"hookEventName":"PreToolUse","permissionDecision":"allow","updatedInput":$asked,"answers":{"Which colour?":"Blue"}}}}""",
            waiting.get().toString(),
        )
        assertEquals(SessionStatus.WORKING, agent.status)
        assertNull(agent.question)
        assertFalse("only once", manager.answer(agent, mapOf("Which colour?" to "Red")))
    }

    fun `test a question goes back to its pane when the board cannot answer it any more`() {
        manager.questionsAnsweredOnBoard = true
        val agent = boardAgent()
        val waiting = hookLater(agent, "PreToolUse", question)
        manager.questionsAnsweredOnBoard = false
        assertNull(waiting.get())
        assertEquals("it still waits for the user", SessionStatus.NEEDS_INPUT, agent.status)
        assertNotNull(agent.question)
        assertFalse(manager.answer(agent, mapOf("Which colour?" to "Blue")))

        assertNull("the board is hidden", hook(agent, "PreToolUse", question))
        manager.questionsAnsweredOnBoard = true
        assertNull("not one of the board", hook(createWorker(extra = ""","parallel":true"""), "PreToolUse", question))
        val closed = hookLater(agent, "PreToolUse", question)
        manager.close(agent)
        assertNull(closed.get())
    }

    fun `test an agent that was interrupted while it asked does not wait any more`() {
        manager.questionsAnsweredOnBoard = true
        val agent = boardAgent()
        hookLater(agent, "PreToolUse", question).cancel(false)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals(SessionStatus.WORKING, agent.status)
        manager.settleInterrupted(agent)
        assertEquals(SessionStatus.IDLE, agent.status)
    }

    fun `test only a question may wait`() {
        val hooks = JsonParser.parseString(Files.readString(ConversationTracker.settingsFile)).asJsonObject.getAsJsonObject("hooks")
        val all = hooks.entrySet().flatMap { (event, entries) -> entries.asJsonArray.map { event to it.asJsonObject } }
        for ((event, entry) in all) {
            val hook = entry.getAsJsonArray("hooks")[0].asJsonObject
            if ("curl" !in hook.string("command")!!) continue
            val waits = entry.string("matcher") == "AskUserQuestion"
            assertEquals(event, waits, "-m 5 " !in hook.string("command")!!)
            assertEquals(event, if (waits) 600 else null, hook["timeout"]?.asInt)
        }
        assertEquals(2, hooks.getAsJsonArray("PreToolUse").size())
    }

    fun `test a permission is said in words`() {
        val agent = boardAgent()
        fun wish(tool: String, input: String): String? {
            hook(agent, "PermissionRequest", ""","tool_name":"$tool","tool_input":$input""")
            return agent.permission
        }
        assertEquals("It wants to run `git push`", wish("Bash", """{"command":"git push"}"""))
        assertEquals("It wants to run `cat <<EOF …`", wish("Bash", """{"command":"cat <<EOF\nx\nEOF"}"""))
        assertEquals("It wants to change `src/shed.kt`", wish("Edit", """{"file_path":"src/shed.kt"}"""))
        assertEquals("It wants to use `mcp__web__open`", wish("mcp__web__open", "{}"))
        hook(agent, "PostToolUse")
        assertNull(agent.permission)
    }

    fun `test the pane of a task lights up, also in the dock`() {
        val grid = GridPanel.create(project, testRootDisposable)
        val (first, second) = List(2) { manager.createSession() }
        manager.minimize(second)
        val publisher = project.messageBus.syncPublisher(ClaudeGridListener.TOPIC)
        fun lit() = UIUtil.findComponentsOfType(grid, SessionPane::class.java).filter { it.pointedAt }.map { it.session }
        fun chip() = UIUtil.findComponentsOfType(grid, JBLabel::class.java).single { it.text == second.name }
        publisher.sessionPointedAt(first)
        assertEquals(listOf(first), lit())
        publisher.sessionPointedAt(second)
        assertEmpty(lit())
        assertTrue(chip().isOpaque)
        publisher.sessionPointedAt(null)
        assertFalse(chip().isOpaque)
    }

    fun `test a pane that is asked for comes out from behind a maximized one`() {
        val (first, second) = List(2) { manager.createSession() }
        manager.toggleMaximize(first)
        manager.restore(second)
        assertNull(manager.maximizedId)
        assertEquals(second, manager.focusedSession)
    }
}
