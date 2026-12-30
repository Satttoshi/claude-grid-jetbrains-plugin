package dev.claudegrid.api

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.UIUtil
import dev.claudegrid.board.BoardPrompts
import dev.claudegrid.session.BOARD_OWNER
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ConversationTracker
import dev.claudegrid.session.SessionStatus
import dev.claudegrid.session.WorkerSpec
import dev.claudegrid.state.ClaudeGridState
import dev.claudegrid.ui.GridPanel
import dev.claudegrid.ui.SessionPane
import java.nio.file.Files
import java.util.concurrent.CompletableFuture

/** What is different for the agents of the board, and what the panes tell it. */
class BoardAgentTest : GridApiTestCase() {
    private val question = ""","tool_name":"AskUserQuestion","tool_input":{"questions":[{"question":"Which colour?","header":"Colour","options":[{"label":"Blue"},{"label":"Red"}],"multiSelect":false}]}"""

    private val memory get() = ClaudeGridState.getInstance(project).state
    private val push = ""","tool_name":"Bash","tool_input":{"command":"git push"}"""

    override fun tearDown() {
        manager.questionsAnsweredOnBoard = false
        manager.awayTime = 120_000
        manager.userIsIn = { false }
        memory.board = false
        memory.boardAuto = false
        super.tearDown()
    }

    /** In auto mode, with a user who is away after [time] milliseconds. */
    private fun auto(time: Long = 50) {
        memory.board = true
        memory.boardAuto = true
        manager.awayTime = time
        manager.userIsIn = { false }
    }

    private fun answerTo(waiting: CompletableFuture<JsonObject?>): JsonObject? {
        PlatformTestUtil.waitWithEventsDispatching("nothing was decided", { waiting.isDone }, 10)
        return waiting.get()?.getAsJsonObject("hookSpecificOutput")
    }

    /** Long enough for whatever would be set aside. */
    private fun letPass(time: Long = 300) {
        val end = System.currentTimeMillis() + time
        PlatformTestUtil.waitWithEventsDispatching("the time does not go by", { System.currentTimeMillis() > end }, 10)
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

    fun `test auto mode sets a question aside that nobody answers`() {
        auto()
        manager.questionsAnsweredOnBoard = true
        val agent = boardAgent()
        val waiting = hookLater(agent, "PreToolUse", question)
        assertTrue(manager.isSetAsideSoon(agent))
        val answer = answerTo(waiting)!!
        assertEquals("PreToolUse" to "deny", answer.string("hookEventName") to answer.string("permissionDecision"))
        assertEquals(BoardPrompts.AWAY_QUESTION, answer.string("permissionDecisionReason"))
        assertEquals(SessionStatus.WORKING, agent.status)
        assertNull(agent.question)
        assertFalse(manager.answer(agent, mapOf("Which colour?" to "Blue")))

        call(Caller.Pane(agent.id), GridApi.REPORT_RESULT, """{"outcome":"blocked","summary":"I need the colour"}""")
        assertEquals("it can still be answered", "Which colour?", agent.setAside!!.getAsJsonArray("questions")[0].asJsonObject.string("question"))
        call(Caller.Pane(agent.id), GridApi.REPORT_RESULT, """{"outcome":"done","summary":"I took blue"}""")
        assertNull("it has found a way", agent.setAside)
    }

    fun `test a question in the pane is set aside as well, and keeps its words until then`() {
        auto(400)
        val agent = boardAgent()
        assertNull("the board is hidden", hook(agent, "PreToolUse", question))
        val waiting = hookLater(agent, "PermissionRequest", question)
        assertFalse(waiting.isDone)
        assertNotNull(agent.question)
        assertNull("it is no permission", agent.permission)
        val answer = answerTo(waiting)!!
        assertEquals("deny", answer.getAsJsonObject("decision").string("behavior"))
        assertEquals(BoardPrompts.AWAY_QUESTION, answer.getAsJsonObject("decision").string("message"))
        assertNotNull(agent.setAside)
        hook(agent, "UserPromptSubmit")
        assertNull("somebody goes on with it by hand", agent.setAside)
    }

    fun `test auto mode turns down what nobody allows`() {
        auto()
        val agent = boardAgent()
        val decision = answerTo(hookLater(agent, "PermissionRequest", push))!!.getAsJsonObject("decision")
        assertEquals("deny" to BoardPrompts.AWAY_PERMISSION, decision.string("behavior") to decision.string("message"))
        assertEquals(SessionStatus.WORKING, agent.status)
        assertNull(agent.setAside)
    }

    fun `test nothing is set aside while the user is there`() {
        auto()
        manager.questionsAnsweredOnBoard = true
        val agent = boardAgent()
        manager.userIsIn = { true }
        val waiting = hookLater(agent, "PreToolUse", question)
        letPass()
        assertFalse("they are in its pane", waiting.isDone)
        manager.userIsIn = { false }
        assertNotNull(answerTo(waiting))

        manager.awayTime = 400
        val next = hookLater(agent, "PreToolUse", question)
        letPass(250)
        manager.attend(agent)
        letPass(250)
        assertFalse("they are writing an answer", next.isDone)
        assertNotNull(answerTo(next))
    }

    fun `test whoever goes to the pane to answer has all the time`() {
        auto()
        manager.awayTime = 200
        manager.questionsAnsweredOnBoard = true
        val agent = boardAgent()
        val waiting = hookLater(agent, "PreToolUse", question)
        manager.answerInPane(agent)
        assertNull(waiting.get())
        assertNull("Claude asks in the pane", hook(agent, "PermissionRequest", question))
        assertFalse(manager.isSetAsideSoon(agent))
        assertNotNull(agent.question)
        hook(agent, "PostToolUse", question)

        val permission = hookLater(agent, "PermissionRequest", push)
        assertFalse("that was about the last question", permission.isDone)
        manager.answerInPane(agent)
        assertNull(permission.get())
        assertEquals(SessionStatus.NEEDS_INPUT, agent.status)
    }

    fun `test what the user has allowed is not turned down later`() {
        auto(200)
        val agent = boardAgent()
        val waiting = hookLater(agent, "PermissionRequest", push)
        val other = hookLater(agent, "PermissionRequest", push.replace("push", "pull"))
        hook(agent, "PostToolUse", push)
        assertNull(waiting.get())
        assertFalse(other.isDone)
        assertNotNull(answerTo(other))
        assertNull(agent.setAside)
    }

    fun `test only auto mode and only the board turn something down`() {
        val agent = boardAgent()
        assertNull(hook(agent, "PermissionRequest", push))
        auto()
        assertNull(hook(createWorker(extra = ""","parallel":true"""), "PermissionRequest", push))
        val waiting = hookLater(agent, "PermissionRequest", push)
        manager.close(agent)
        assertNull(waiting.get())
    }

    fun `test only what the user is asked may wait`() {
        val hooks = JsonParser.parseString(Files.readString(ConversationTracker.settingsFile)).asJsonObject.getAsJsonObject("hooks")
        val all = hooks.entrySet().flatMap { (event, entries) -> entries.asJsonArray.map { event to it.asJsonObject } }
        for ((event, entry) in all) {
            val hook = entry.getAsJsonArray("hooks")[0].asJsonObject
            if ("curl" !in hook.string("command")!!) continue
            val waits = entry.string("matcher") == "AskUserQuestion" || event == "PermissionRequest"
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
