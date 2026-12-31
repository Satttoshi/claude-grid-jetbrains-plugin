package dev.claudegrid.api

import com.google.gson.JsonObject
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.Toggleable
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import dev.claudegrid.actions.ToggleAgentControlAction
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ConversationTracker
import dev.claudegrid.session.Outcome
import dev.claudegrid.session.SessionStatus
import dev.claudegrid.state.ClaudeGridState
import java.nio.file.Files

/** The tools of the grid API and the status they report. */
class GridApiTest : GridApiTestCase() {
    private fun toolNames(caller: Caller) = request(caller, "tools/list").get()!!.getAsJsonObject("result").getAsJsonArray("tools")
        .map { it.asJsonObject.string("name")!! }

    fun `test controllers and workers get different tools and instructions`() {
        val worker = createWorker()
        assertContainsElements(toolNames(Caller.External), GridApi.CREATE_SESSION, GridApi.WATCH_SESSIONS)
        assertDoesntContain(toolNames(Caller.External), GridApi.REPORT_RESULT)
        assertSameElements(toolNames(Caller.Pane(worker.id)), GridApi.REPORT_RESULT, GridApi.GET_TASK)
        assertContainsElements(toolNames(Caller.Pane(manager.createSession().id)), GridApi.CREATE_SESSION)

        fun instructions(caller: Caller) = request(caller, "initialize").get()!!.getAsJsonObject("result").string("instructions")!!
        assertTrue(GridApi.REPORT_RESULT in instructions(Caller.Pane(worker.id)))
        assertTrue(GridApi.CREATE_SESSION in instructions(Caller.External))
        // Claude Code cuts both off at this length.
        assertTrue(listOf(Caller.External, Caller.Pane(worker.id)).all { instructions(it).length < 2048 })
        assertTrue(request(Caller.External, "tools/list").get()!!.getAsJsonObject("result").getAsJsonArray("tools")
            .all { it.asJsonObject.string("description")!!.length < 2048 })
    }

    fun `test protocol basics`() {
        assertEquals("2025-06-18", request(Caller.External, "initialize", """{"protocolVersion":"2025-06-18"}""").get()!!
            .getAsJsonObject("result").string("protocolVersion"))
        assertEquals("2025-11-25", request(Caller.External, "initialize", """{"protocolVersion":"1999-01-01"}""").get()!!
            .getAsJsonObject("result").string("protocolVersion"))
        assertEquals(-32601, request(Caller.External, "server/discover").get()!!.getAsJsonObject("error").get("code").asInt)
        assertNull(GridApi.getInstance(project).mcp.handle(parse("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""), Caller.External).get())
        assertTrue("Unknown tool" in failure(Caller.External, "nope"))
    }

    fun `test a worker starts with its prompt and options and keeps the focus where it is`() {
        val mine = manager.createSession()
        val worker = createWorker(extra = ""","model":"sonnet","permissionMode":"acceptEdits"""")
        val prompt = ConversationTracker.promptFile(worker.id)
        assertEquals("Fix the \"jump\" bug", Files.readString(prompt))
        assertEquals(
            "claude --mcp-config '${ApiFiles.mcpConfig}' --settings '${ConversationTracker.settingsFile}' --model 'sonnet' " +
                "--permission-mode 'acceptEdits' --session-id ${worker.id} \"\$(cat '$prompt')\"",
            terminals.last().commands.single(),
        )
        assertEquals("Fix jump", worker.name)
        assertEquals(mine.id, manager.focusedId)
    }

    fun `test a shell that cannot pass the prompt lets the worker fetch it`() {
        shellPath = "powershell.exe"
        val worker = createWorker()
        assertTrue(terminals.last().commands.single().endsWith(" '${ApiFiles.FETCH_TASK_PROMPT}'"))
        assertEquals("Fix the \"jump\" bug", call(Caller.Pane(worker.id), GridApi.GET_TASK).string("task"))
    }

    fun `test arguments are checked`() {
        fun create(extra: String) = failure(Caller.External, GridApi.CREATE_SESSION, """{"title":"T","prompt":"P"$extra}""")
        assertTrue("permissionMode" in create(""","permissionMode":"bypassPermissions""""))
        assertTrue("parallel" in create(""","parallel":"yes""""))
        assertTrue("model" in create(""","model":"x'; rm -rf /""""))
        assertTrue("prompt" in failure(Caller.External, GridApi.CREATE_SESSION, """{"title":"T"}"""))
        assertTrue("too long" in failure(Caller.External, GridApi.CREATE_SESSION, """{"title":"T","prompt":"${"x".repeat(100_001)}"}"""))
        assertEmpty(manager.sessions)
    }

    fun `test agent control is off until the user switches it on`() {
        assertFalse(ClaudeGridState().state.agentControl)
        manager.agentControl = false
        val session = manager.createSession()
        assertFalse("--mcp-config" in terminals.last().commands.single())
        for (caller in listOf(Caller.External, Caller.Pane(session.id))) {
            assertTrue("switched off" in failure(caller, GridApi.LIST_SESSIONS))
            assertTrue("switched off" in failure(caller, GridApi.CREATE_SESSION, """{"title":"T","prompt":"P"}"""))
        }
        // The status is tracked all the same, so it is right when agent control is switched on.
        hook(session, "UserPromptSubmit")
        assertEquals(SessionStatus.WORKING, session.status)

        manager.agentControl = true
        manager.reload(session)
        assertTrue("--mcp-config" in terminals.last().commands.single())
        call(Caller.Pane(session.id), GridApi.LIST_SESSIONS)
    }

    fun `test the switch shows its state`() {
        val action = ActionManager.getInstance().getAction("ClaudeGrid.ToggleAgentControl")
        fun shown(kind: ActionUiKind) = AnActionEvent.createEvent(
            SimpleDataContext.getProjectContext(project), action.templatePresentation.clone(), "ClaudeGridTest", kind, null,
        ).also(action::update).presentation
        assertSame(ToggleAgentControlAction.ACTIVE_ICON, shown(ActionUiKind.TOOLBAR).icon)
        // With an icon the menu would draw a box over the text instead of a check mark.
        shown(ActionUiKind.POPUP).let {
            assertNull(it.icon)
            assertTrue(Toggleable.isSelected(it))
        }
        manager.agentControl = false
        assertSame(ToggleAgentControlAction.INACTIVE_ICON, shown(ActionUiKind.TOOLBAR).icon)
        shown(ActionUiKind.POPUP).let {
            assertNull(it.icon)
            assertFalse(Toggleable.isSelected(it))
        }
    }

    fun `test switching agent control off ends waiting but lets a running worker report`() {
        val worker = createWorker()
        val answer = callLater(Caller.External, GridApi.WAIT_FOR_SESSIONS, """{"ids":["${worker.id}"]}""")
        manager.agentControl = false
        assertTrue(result(answer).get("timedOut").asBoolean)
        assertTrue("switched off" in failure(Caller.External, GridApi.CLOSE_SESSION, """{"id":"${worker.id}"}"""))
        finish(worker)
        assertEquals(Outcome.DONE, worker.report?.outcome)
        manager.restore(worker)
        manager.reload(worker)
        assertTrue("--mcp-config" in terminals.last().commands.single())
    }

    fun `test only one worker is active at a time by default`() {
        val first = createWorker()
        assertTrue(first.id in failure(Caller.External, GridApi.CREATE_SESSION, """{"title":"T","prompt":"P"}"""))
        hook(first, "PermissionRequest", ""","tool_name":"Bash"""")
        assertTrue("needs_input" in failure(Caller.External, GridApi.CREATE_SESSION, """{"title":"T","prompt":"P"}"""))
        finish(first)
        assertNotSame(first, createWorker())
    }

    fun `test parallel workers stay within the limit the user set`() {
        val parallel = ""","parallel":true"""
        val another = """{"title":"T","prompt":"P"$parallel}"""
        manager.maxParallel = 2
        val first = createWorker(extra = parallel)
        val second = createWorker(extra = parallel)
        assertTrue("still active" in failure(Caller.External, GridApi.CREATE_SESSION, """{"title":"T","prompt":"P"}"""))
        failure(Caller.External, GridApi.CREATE_SESSION, another).let {
            assertTrue(it, "at most 2" in it && first.id in it && second.id in it)
        }
        finish(first, "blocked")
        createWorker(extra = parallel)

        // A follow-up gets a session working again, so it counts too.
        val message = """{"id":"${first.id}","message":"Go on"}"""
        assertTrue("at most 2" in failure(Caller.External, GridApi.SEND_MESSAGE, message))
        assertEquals(SessionStatus.IDLE, first.status)
        manager.maxParallel = 3
        call(Caller.External, GridApi.SEND_MESSAGE, message)
        assertEquals(SessionStatus.WORKING, first.status)

        manager.maxParallel = 1
        assertTrue("at most 1" in failure(Caller.External, GridApi.CREATE_SESSION, another))
        assertEquals(3, manager.sessions.size)
    }

    fun `test callers see the parallel limit and its changes at once`() {
        fun parallel(answer: JsonObject) = answer.getAsJsonObject("parallel").let { p -> listOf("limit", "active", "free").map { p.get(it).asInt } }
        manager.createSession() // the user's own sessions do not count
        val first = createWorker()
        createWorker(extra = ""","parallel":true""")
        val before = call(Caller.External, GridApi.LIST_SESSIONS)
        assertEquals(listOf(3, 2, 1), parallel(before))

        val watching = callLater(Caller.External, GridApi.WATCH_SESSIONS, """{"since":${before.get("revision")}}""")
        assertFalse(watching.isDone)
        manager.maxParallel = 5
        assertEquals(listOf(5, 2, 3), parallel(result(watching)))
        manager.maxParallel = 1
        assertEquals(listOf(1, 2, 0), parallel(call(Caller.External, GridApi.LIST_SESSIONS)))
        finish(first)
        assertEquals(listOf(1, 1, 0), parallel(call(Caller.External, GridApi.LIST_SESSIONS)))
    }

    fun `test the user sets the parallel limit in the menu`() {
        assertEquals(ClaudeGridState.DEFAULT_MAX_PARALLEL, manager.maxParallel)
        val group = ActionManager.getInstance().getAction("ClaudeGrid.ParallelLimit") as ActionGroup
        val limits = group.getChildren(null).filterIsInstance<ToggleAction>()
        fun event(action: AnAction) = TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project))
        fun selected() = limits.filter { it.isSelected(event(it)) }.map { it.templatePresentation.text }
        assertEquals(listOf("3"), selected())
        limits[4].let { it.setSelected(event(it), true) }
        assertEquals(5, manager.maxParallel)
        assertEquals(5, ClaudeGridState.getInstance(project).state.maxParallel)
        assertEquals(listOf("5"), selected())

        // The limit is about what agents start, so it can only be set while they may.
        fun enabled() = event(group).also(group::update).presentation.isEnabled
        assertTrue(enabled())
        manager.agentControl = false
        assertFalse(enabled())
    }

    fun `test status follows the hooks`() {
        val worker = createWorker()
        assertEquals(SessionStatus.STARTING, worker.status)
        // Claude's start title must not look like a finished turn while the prompt is still to come.
        terminals.last().setTitle("✳ Claude Code")
        assertEquals(SessionStatus.STARTING, worker.status)
        hook(worker, "UserPromptSubmit")
        assertEquals(SessionStatus.WORKING, worker.status)
        hook(worker, "PermissionRequest", ""","tool_name":"Bash"""")
        hook(worker, "Notification", ""","message":"Claude needs your permission"""")
        assertEquals(SessionStatus.NEEDS_INPUT, worker.status)
        assertEquals("permission for Bash", worker.statusDetail)
        hook(worker, "PostToolUse", ""","tool_name":"Bash"""")
        assertEquals(SessionStatus.WORKING, worker.status)
        hook(worker, "StopFailure", ""","error":"rate_limit"""")
        assertEquals(SessionStatus.ERROR, worker.status)
        assertEquals("rate_limit", call(Caller.External, GridApi.GET_SESSION, """{"id":"${worker.id}"}""").string("statusDetail"))
        hook(worker, "SessionEnd", ""","reason":"clear"""")
        assertEquals(SessionStatus.ERROR, worker.status)
        hook(worker, "SessionEnd", ""","reason":"prompt_input_exit"""")
        assertEquals(SessionStatus.EXITED, worker.status)
    }

    fun `test a failed resume does not count as an exit once claude is back`() {
        val session = manager.createSession()
        hook(session, "SessionEnd", ""","reason":"other"""")
        assertEquals(SessionStatus.EXITED, session.status)
        hook(session, "SessionStart", ""","source":"startup"""")
        assertEquals(SessionStatus.IDLE, session.status)

        val worker = createWorker()
        hook(worker, "SessionStart", ""","source":"startup"""")
        assertEquals(SessionStatus.STARTING, worker.status)
        hook(worker, "UserPromptSubmit")
        hook(worker, "SessionStart", ""","source":"compact"""")
        assertEquals(SessionStatus.WORKING, worker.status)
    }

    fun `test the user's own sessions have a status too`() {
        val session = manager.createSession()
        terminals.last().setTitle("✳ Claude Code")
        assertEquals(SessionStatus.IDLE, session.status)
        terminals.last().setTitle("⠂ Fix login bug")
        assertEquals(SessionStatus.WORKING, session.status)
        assertNull(hook(session, "Stop"))
        assertEquals(SessionStatus.IDLE, session.status)
    }

    fun `test an interrupted turn settles without a hook`() {
        val worker = createWorker()
        hook(worker, "UserPromptSubmit")
        terminals.last().setTitle("⠂ Fix jump")
        manager.settleInterrupted(worker)
        assertEquals(SessionStatus.WORKING, worker.status)
        terminals.last().setTitle("✳ Fix jump")
        manager.settleInterrupted(worker)
        assertEquals(SessionStatus.IDLE, worker.status)
        assertNull(worker.report)
    }

    fun `test a worker that forgets its report is reminded once`() {
        val worker = createWorker()
        hook(worker, "UserPromptSubmit")
        assertEquals("block", hook(worker, "Stop", ""","stop_hook_active":false""")!!.string("decision"))
        assertEquals(SessionStatus.WORKING, worker.status)
        assertNull(hook(worker, "Stop", ""","stop_hook_active":true,"last_assistant_message":"Hm""""))
        assertEquals(SessionStatus.IDLE, worker.status)
        assertEquals("Hm", worker.lastMessage)
    }

    fun `test background tasks keep a worker busy only until it reported`() {
        val worker = createWorker()
        hook(worker, "UserPromptSubmit")
        val tasks = ""","stop_hook_active":true,"background_tasks":[{"id":"1","type":"shell"}]"""
        hook(worker, "Stop", tasks)
        assertEquals(SessionStatus.WORKING, worker.status)
        manager.settleInterrupted(worker)
        assertEquals(SessionStatus.WORKING, worker.status)
        call(Caller.Pane(worker.id), GridApi.REPORT_RESULT, """{"outcome":"done","summary":"ok"}""")
        hook(worker, "Stop", tasks)
        assertEquals(SessionStatus.IDLE, worker.status)
    }

    fun `test waiting returns the report once the turn has ended`() {
        val worker = createWorker()
        val answer = callLater(Caller.External, GridApi.WAIT_FOR_SESSIONS, """{"ids":["${worker.id}"]}""")
        hook(worker, "UserPromptSubmit")
        call(Caller.Pane(worker.id), GridApi.REPORT_RESULT, """{"outcome":"done","summary":"Jump works"}""")
        assertFalse(answer.isDone)
        hook(worker, "Stop", ""","last_assistant_message":"All done"""")
        val session = result(answer).getAsJsonArray("sessions").single().asJsonObject
        assertEquals("idle", session.string("status"))
        assertEquals("All done", session.string("lastMessage"))
        assertEquals("done", session.getAsJsonObject("report").string("outcome"))
        assertEquals("Jump works", session.getAsJsonObject("report").string("summary"))
    }

    fun `test waiting ends when the session is closed or needs input`() {
        val worker = createWorker()
        val input = callLater(Caller.External, GridApi.WAIT_FOR_SESSIONS, """{"ids":["${worker.id}"]}""")
        hook(worker, "PreToolUse", ""","tool_name":"AskUserQuestion"""")
        assertEquals("needs_input", result(input).getAsJsonArray("sessions").single().asJsonObject.string("status"))

        hook(worker, "PostToolUse")
        val closed = callLater(Caller.External, GridApi.WAIT_FOR_SESSIONS, """{"ids":["${worker.id}"]}""")
        manager.close(worker)
        assertEquals("closed", result(closed).getAsJsonArray("sessions").single().asJsonObject.string("status"))
    }

    fun `test waiting can go on while the user has to answer`() {
        val worker = createWorker()
        hook(worker, "PermissionRequest", ""","tool_name":"Bash"""")
        val arguments = """{"ids":["${worker.id}"],"returnOnNeedsInput":false}"""
        val answer = callLater(Caller.External, GridApi.WAIT_FOR_SESSIONS, arguments)
        assertFalse(answer.isDone)
        hook(worker, "PostToolUse")
        hook(worker, "PermissionRequest", ""","tool_name":"Edit"""")
        assertFalse(answer.isDone)
        finish(worker)
        assertEquals("idle", result(answer).getAsJsonArray("sessions").single().asJsonObject.string("status"))
    }

    fun `test waiting for an unused session of the user that is closed`() {
        val session = manager.createSession()
        val answer = callLater(Caller.External, GridApi.WAIT_FOR_SESSIONS, """{"ids":["${session.id}"]}""")
        manager.close(session)
        assertEquals("closed", result(answer).getAsJsonArray("sessions").single().asJsonObject.string("status"))
    }

    fun `test waiting times out`() {
        val worker = createWorker()
        val answer = callLater(Caller.External, GridApi.WAIT_FOR_SESSIONS, """{"ids":["${worker.id}"],"timeoutSeconds":0}""")
        PlatformTestUtil.waitWithEventsDispatching("no timeout", { answer.isDone }, 10)
        assertTrue(result(answer).get("timedOut").asBoolean)
        assertTrue("No session" in failure(Caller.External, GridApi.WAIT_FOR_SESSIONS, """{"ids":["nope"]}"""))
    }

    fun `test a dashboard sees every change once`() {
        val worker = createWorker()
        val first = call(Caller.External, GridApi.WATCH_SESSIONS)
        val next = callLater(Caller.External, GridApi.WATCH_SESSIONS, """{"since":${first.get("revision")}}""")
        assertFalse(next.isDone)
        hook(worker, "UserPromptSubmit")
        val changed = result(next)
        assertEquals("working", changed.getAsJsonArray("sessions").single().asJsonObject.string("status"))
        assertTrue(changed.get("revision").asLong > first.get("revision").asLong)
    }

    fun `test a finished worker goes to the dock unless it did not succeed or the user is in it`() {
        val mine = manager.createSession()
        val done = createWorker().also { finish(it) }
        assertTrue(done.minimized)
        assertTrue(done.needsAttention)
        assertFalse(done.done)
        assertEquals(mine.id, manager.focusedId)
        assertFalse(createWorker().also { finish(it, "blocked") }.minimized)
        val watched = createWorker()
        manager.focusedId = watched.id
        finish(watched)
        assertFalse(watched.minimized)
    }

    fun `test a follow-up needs an idle session and a new report`() {
        val worker = createWorker()
        val message = """{"id":"${worker.id}","message":"Also fix the landing"}"""
        assertTrue("starting" in failure(Caller.External, GridApi.SEND_MESSAGE, message))
        finish(worker, "blocked")
        call(Caller.External, GridApi.SEND_MESSAGE, message)
        assertEquals(listOf("Also fix the landing"), terminals.last().prompts)
        assertEquals(SessionStatus.WORKING, worker.status)
        assertNotNull("Claude has not confirmed it yet", worker.report)
        arrive()
        assertEquals(SessionStatus.WORKING, worker.status)
        assertNull(worker.report)
        finish(worker, "blocked")
        manager.claudeRunning = { false }
        failure(Caller.External, GridApi.SEND_MESSAGE, message)
        assertEquals(1, terminals.last().prompts.size)
    }

    private fun get(id: String) = call(Caller.External, GridApi.GET_SESSION, """{"id":"$id"}""")
    private fun send(id: String, message: String) = call(Caller.External, GridApi.SEND_MESSAGE, """{"id":"$id","message":"$message"}""")

    /** A worker that has reported and does not get the next message. */
    private fun deafWorker(): ClaudeSession {
        manager.confirmTime = 100
        return createWorker().also { finish(it, "blocked"); terminals.last().losesPrompts = true }
    }

    fun `test a caller learns that its message did not arrive`() {
        val worker = deafWorker()
        manager.userIsIn = { true }
        send(worker.id, "Also fix the landing").let {
            assertEquals("working" to "sending", it.string("status") to it.string("messageState"))
            assertNull("that is not the answer", it["report"])
        }
        val waiting = callLater(Caller.External, GridApi.WAIT_FOR_SESSIONS, """{"ids":["${worker.id}"]}""")
        PlatformTestUtil.waitWithEventsDispatching("it waits for ever", { waiting.isDone }, 10)
        val session = result(waiting).getAsJsonArray("sessions").single().asJsonObject
        assertEquals("idle" to "not_delivered", session.string("status") to session.string("messageState"))
        assertEquals("Also fix the landing", session.string("undeliveredMessage"))
        assertEquals("the one from before", "Jump works", session.getAsJsonObject("report").string("summary"))
        assertEmpty("it does not keep its place", manager.activeWorkers)
        assertEquals("nobody closes a pane the user is in", listOf(worker), manager.sessions)

        assertEquals("starting" to "sending", send(worker.id, "Also fix the landing").let { it.string("status") to it.string("messageState") })
        assertEquals("not typed again, since it may still be in the input line", 1, terminals.first().prompts.size)
        val again = manager.sessions.single()
        assertEquals("Also fix the landing", Files.readString(ConversationTracker.promptFile(again.id)))
        hook(again, "SessionStart")
        prompt(again, "Also fix the landing")
        assertEquals("working" to null, get(again.id).let { it.string("status") to it.string("messageState") })
        assertNull(again.report)
    }

    fun `test claude is started again for a message that did not arrive`() {
        val mine = manager.createSession()
        val worker = deafWorker()
        send(worker.id, "Also fix the landing")
        val waiting = callLater(Caller.External, GridApi.WAIT_FOR_SESSIONS, """{"ids":["${worker.id}"]}""")
        PlatformTestUtil.waitWithEventsDispatching("nothing happens", { manager.sessions.last() !== worker }, 10)
        val again = manager.sessions.last()
        assertEquals(worker.id to SessionStatus.STARTING, again.id to again.status)
        assertTrue(terminals.last().commands.single().contains("--resume ${worker.id} \"\$(cat '${ConversationTracker.promptFile(worker.id)}')\""))
        assertEquals("the user keeps the focus", mine.id, manager.focusedId)
        assertEquals("nothing is lost if that fails as well", Outcome.BLOCKED, again.report?.outcome)
        assertFalse("the caller goes on waiting for the answer", waiting.isDone)
        manager.confirmTime = 15_000
        hook(again, "SessionStart")
        prompt(again, "Also fix the landing")
        finish(again)
        assertEquals("done", result(waiting).getAsJsonArray("sessions").single().asJsonObject.getAsJsonObject("report").string("outcome"))
    }

    fun `test a claude that is there but never takes its message gives its place back`() {
        val worker = deafWorker()
        send(worker.id, "/compact")
        PlatformTestUtil.waitWithEventsDispatching("it stays at work", { worker.status == SessionStatus.IDLE }, 10)
        assertEquals("it may have been carried out", listOf(worker), manager.sessions)
        assertEquals("not_delivered", get(worker.id).string("messageState"))
        manager.close(worker)
        assertEquals("closed" to "not_delivered", get(worker.id).let { it.string("status") to it.string("messageState") })
        call(Caller.External, GridApi.REOPEN_SESSION, """{"id":"${worker.id}","prompt":"/compact"}""")
        val again = manager.sessions.single()
        assertEquals("sending", get(again.id).string("messageState"))
        hook(again, "SessionStart")
        assertEquals(SessionStatus.STARTING, again.status)
        PlatformTestUtil.waitWithEventsDispatching("it stays at the start", { again.status == SessionStatus.IDLE }, 10)
        assertEquals(1, manager.sessions.size)
        assertEquals("Jump works", again.report?.summary)
    }

    fun `test a message is not lost when the IDE is closed before Claude has it`() {
        val worker = deafWorker()
        manager.confirmTime = 15_000
        send(worker.id, "Also fix the landing")
        val saved = ClaudeGridState.getInstance(project).state.sessions.single()
        assertEquals("Also fix the landing" to "BLOCKED", saved.undelivered to saved.outcome)
        manager.reload(worker)
        assertEquals("not_delivered" to "Also fix the landing", get(worker.id).let { it.string("messageState") to it.string("undeliveredMessage") })
        val fresh = manager.sessions.single()
        hook(fresh, "SessionStart")
        send(fresh.id, "Also fix the landing")
        assertEquals("this claude has never seen it", listOf("Also fix the landing"), terminals.last().prompts)
        arrive()
        assertNull(get(fresh.id)["messageState"])
        assertNull(ClaudeGridState.getInstance(project).state.sessions.single().undelivered)
    }

    fun `test a worker is not reminded of a message it has not got`() {
        val worker = createWorker()
        hook(worker, "UserPromptSubmit")
        hook(worker, "Stop", ""","stop_hook_active":true""")
        assertNull(worker.report)
        terminals.last().losesPrompts = true
        send(worker.id, "Also fix the landing")
        prompt(worker, "What have you done so far?")
        assertEquals("not_delivered", get(worker.id).string("messageState"))
        assertNull(hook(worker, "Stop", ""","stop_hook_active":false"""))
        assertEquals(SessionStatus.IDLE, worker.status)
    }

    fun `test without hooks nothing is typed that could not be confirmed`() {
        val worker = createWorker()
        hook(worker, "UserPromptSubmit")
        call(Caller.Pane(worker.id), GridApi.REPORT_RESULT, """{"outcome":"blocked","summary":"ok"}""")
        hook(worker, "Stop")
        worker.hasHooks = false
        assertTrue(GridApi.REOPEN_SESSION in failure(Caller.External, GridApi.SEND_MESSAGE, """{"id":"${worker.id}","message":"Go on"}"""))
        assertEmpty(terminals.last().prompts)
    }

    fun `test callers control only what they started`() {
        val mine = manager.createSession()
        val other = manager.createSession()
        val worker = createWorker(Caller.Pane(mine.id))
        val arguments = """{"id":"${worker.id}"}"""
        assertTrue("not started by you" in failure(Caller.Pane(other.id), GridApi.CLOSE_SESSION, arguments))
        assertTrue("not started by you" in failure(Caller.External, GridApi.CLOSE_SESSION, """{"id":"${mine.id}"}"""))
        assertEquals("closed", call(Caller.Pane(mine.id), GridApi.CLOSE_SESSION, arguments).string("status"))
        assertSameElements(manager.sessions, mine, other)
    }

    /** A session of the user that is closed again. */
    private fun closedByUser(name: String = "Login page"): String {
        val session = manager.createSession()
        manager.rename(session, name)
        manager.close(session)
        return session.id
    }

    fun `test a closed session of the user is reopened with a new prompt`() {
        val id = closedByUser()
        val mine = manager.createSession()
        val answer = call(Caller.Pane(mine.id), GridApi.REOPEN_SESSION, """{"id":"$id","prompt":"The API changed"}""")
        assertEquals("starting", answer.string("status"))
        assertEquals(mine.id, answer.string("startedBy"))
        val command = terminals.last().commands.single()
        assertTrue(command, " --resume $id \"\$(cat '${ConversationTracker.promptFile(id)}')\" || " in command)
        assertTrue(command, "--mcp-config" in command)
        assertEquals("The API changed", call(Caller.Pane(id), GridApi.GET_TASK).string("task"))
        assertEquals(mine.id, manager.focusedId)
        assertEmpty(manager.closedSessions)

        // The idle title Claude shows before it takes the prompt must not look like a finished turn.
        val session = manager.sessions.single { it.id == id }
        terminals.last().setTitle("✳ Login page")
        assertEquals(SessionStatus.STARTING, session.status)
        val waiting = callLater(Caller.Pane(mine.id), GridApi.WAIT_FOR_SESSIONS, """{"ids":["$id"]}""")
        finish(session, "blocked")
        assertEquals("blocked", result(waiting).getAsJsonArray("sessions").single().asJsonObject.getAsJsonObject("report").string("outcome"))

        // Claude has the prompt now, so a reload must not send it again.
        manager.reload(session)
        assertTrue(" --resume $id || " in terminals.last().commands.single())
        assertEquals("closed", call(Caller.Pane(mine.id), GridApi.CLOSE_SESSION, """{"id":"$id"}""").string("status"))
    }

    fun `test a reopened worker keeps its options but not its report`() {
        val worker = createWorker(extra = ""","model":"sonnet"""").also { finish(it, "blocked") }
        manager.close(worker)
        shellPath = "powershell.exe"
        val answer = call(Caller.External, GridApi.REOPEN_SESSION, """{"id":"${worker.id}","prompt":"You have access now"}""")
        assertNull(answer.get("report"))
        assertEquals("Fix jump", answer.string("name"))
        val command = terminals.last().commands.single()
        assertTrue(command, "--model 'sonnet' --resume ${worker.id} '${ApiFiles.FETCH_TASK_PROMPT}'; if" in command)
        assertEquals("You have access now", call(Caller.Pane(worker.id), GridApi.GET_TASK).string("task"))
    }

    fun `test reopening respects the parallel limit`() {
        val id = closedByUser()
        val active = createWorker()
        assertTrue(active.id in failure(Caller.External, GridApi.REOPEN_SESSION, """{"id":"$id","prompt":"P"}"""))
        val parallel = """{"id":"$id","prompt":"P","parallel":true}"""
        manager.maxParallel = 1
        assertTrue("at most 1" in failure(Caller.External, GridApi.REOPEN_SESSION, parallel))
        assertEquals(id, manager.closedSessions.single().id)
        manager.maxParallel = 2
        call(Caller.External, GridApi.REOPEN_SESSION, parallel)
        assertEquals(2, manager.sessions.size)
    }

    fun `test what cannot be reopened`() {
        fun reopen(id: String) = failure(Caller.External, GridApi.REOPEN_SESSION, """{"id":"$id","prompt":"P"}""")
        assertTrue("No closed session" in reopen("nope"))
        val open = manager.createSession()
        assertTrue("not closed" in reopen(open.id))
        val closed = closedByUser()
        assertTrue("prompt" in failure(Caller.External, GridApi.REOPEN_SESSION, """{"id":"$closed"}"""))
        assertTrue(GridApi.REOPEN_SESSION in failure(Caller.External, GridApi.SEND_MESSAGE, """{"id":"$closed","message":"M"}"""))
        manager.agentControl = false
        assertTrue("switched off" in reopen(closed))
        manager.agentControl = true

        // Started via Claude's picker, which never reported what the user picked.
        val picked = manager.createSession(pickFromClaude = true)
        manager.setDone(picked, true)
        manager.close(picked)
        assertTrue("only the user" in reopen(picked.id))

        val transcripts = Files.createTempDirectory("claude-grid-transcripts")
        fun report(pane: String, conversation: String) {
            Files.writeString(ConversationTracker.dir.resolve("$pane.json"), json {
                addProperty("session_id", conversation)
                addProperty("transcript_path", transcripts.resolve("$conversation.jsonl").toString())
            }.toString())
        }
        try {
            // Claude has deleted the conversation.
            val gone = closedByUser().also { report(it, it) }
            assertTrue(GridApi.CREATE_SESSION in reopen(gone))
            // The user resumed the conversation in another pane.
            val moved = closedByUser().also { report(it, open.id) }
            assertTrue(open.id in reopen(moved))
        } finally {
            transcripts.toFile().deleteRecursively()
        }
        assertEquals(listOf(open), manager.sessions)
    }

    fun `test closed sessions can be searched`() {
        val login = closedByUser()
        val worker = createWorker()
        manager.report(worker, Outcome.DONE, "Jump works. " + "x".repeat(1000))
        manager.close(worker)
        fun find(arguments: String) = call(Caller.External, GridApi.LIST_CLOSED_SESSIONS, arguments)
        fun ids(answer: JsonObject) = answer.getAsJsonArray("sessions").map { it.asJsonObject.string("id") }
        assertEquals(listOf(worker.id, login), ids(find("{}")))
        assertEquals(listOf(login), ids(find("""{"query":"page LOGIN"}""")))
        assertEmpty(ids(find("""{"query":"login jump"}""")))
        find("""{"limit":1}""").let {
            assertEquals(2, it.get("total").asInt)
            assertEquals(listOf(worker.id), ids(it))
        }
        val summary = find("""{"query":"works"}""").getAsJsonArray("sessions").single().asJsonObject.getAsJsonObject("report").string("summary")!!
        assertTrue(summary, summary.startsWith("Jump works.") && summary.length < 400)
        assertTrue("limit" in failure(Caller.External, GridApi.LIST_CLOSED_SESSIONS, """{"limit":"all"}"""))
    }

    fun `test the pull request of a report has to be an address, and is kept with it`() {
        val worker = createWorker()
        fun report(address: String) = """{"outcome":"done","summary":"Jump works","pullRequest":"$address"}"""
        for (wrong in listOf("12", "example.org/pull/12", "javascript:alert(1)", "see https://example.org/pull/12")) {
            assertTrue("Nothing was reported yet" in failure(Caller.Pane(worker.id), GridApi.REPORT_RESULT, report(wrong)))
        }
        assertNull(worker.report)
        call(Caller.Pane(worker.id), GridApi.REPORT_RESULT, report(""))
        assertNull(worker.report!!.pullRequest)
        call(Caller.Pane(worker.id), GridApi.REPORT_RESULT, report("https://example.org/pull/12"))
        manager.close(worker)
        assertEquals("https://example.org/pull/12", call(Caller.External, GridApi.GET_SESSION, """{"id":"${worker.id}"}""").getAsJsonObject("report").string("pullRequest"))
        assertEquals("https://example.org/pull/12", manager.reopen(worker.id)!!.report?.pullRequest)
    }

    fun `test the report survives reload, close and reopen`() {
        val worker = createWorker(extra = ""","model":"sonnet"""").also { finish(it, "blocked") }
        assertEquals("BLOCKED", ClaudeGridState.getInstance(project).state.sessions.single().outcome)
        manager.reload(worker)
        val fresh = manager.sessions.single()
        assertEquals(Outcome.BLOCKED, fresh.report?.outcome)
        assertTrue(fresh.isWorker)
        assertTrue(terminals.last().commands.single().contains(" --model 'sonnet' --resume ${worker.id} || "))
        manager.close(fresh)
        assertEquals("Jump works", call(Caller.External, GridApi.GET_SESSION, """{"id":"${worker.id}"}""").getAsJsonObject("report").string("summary"))
        assertEquals("Jump works", manager.reopen(worker.id)!!.report?.summary)
    }
}
