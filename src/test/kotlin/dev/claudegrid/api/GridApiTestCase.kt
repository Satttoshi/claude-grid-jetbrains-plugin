package dev.claudegrid.api

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.ConversationTracker
import dev.claudegrid.session.FakeTerminal
import dev.claudegrid.state.ClaudeGridState
import java.nio.file.Files
import java.util.concurrent.CompletableFuture

abstract class GridApiTestCase : BasePlatformTestCase() {
    protected lateinit var manager: ClaudeSessionManager
    protected val terminals = mutableListOf<FakeTerminal>()
    protected var shellPath = "/bin/zsh"

    override fun setUp() {
        super.setUp()
        manager = ClaudeSessionManager.getInstance(project)
        manager.terminalFactory = { _, workDir, name, env, seen -> FakeTerminal(workDir, name, env, shellPath, seen = seen).also { terminals += it; confirms(it) } }
        manager.claudeRunning = { true }
        manager.agentControl = true
    }

    override fun tearDown() {
        try {
            Files.deleteIfExists(GridApiAccess.getInstance(project).externalFile)
            manager.sessions.toList().forEach { ConversationTracker.forget(it.id); manager.close(it) }
            manager.clearClosed()
            manager.agentControl = false
            manager.maxParallel = ClaudeGridState.DEFAULT_MAX_PARALLEL
            manager.confirmTime = 15_000
            manager.userIsIn = { false }
        } finally {
            super.tearDown()
        }
    }

    /** Like the real one, the claude in [terminal] says a moment later which prompt it has got. */
    private fun confirms(terminal: FakeTerminal) {
        terminal.onPrompt = { text ->
            ApplicationManager.getApplication().invokeLater {
                manager.sessions.find { it.terminal === terminal }?.let { prompt(it, text) }
            }
        }
    }

    /** Claude has got [text], from whomever. */
    internal fun prompt(session: ClaudeSession, text: String) = hook(session, "UserPromptSubmit", ""","prompt":${JsonPrimitive(text)}""")

    /** What was sent has arrived. */
    protected fun arrive() = PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

    internal fun request(caller: Caller, method: String, params: String = "{}"): CompletableFuture<JsonObject?> =
        GridApi.getInstance(project).mcp.handle(parse("""{"jsonrpc":"2.0","id":1,"method":"$method","params":$params}"""), caller)

    internal fun callLater(caller: Caller, tool: String, arguments: String = "{}"): CompletableFuture<JsonObject?> =
        request(caller, "tools/call", """{"name":"$tool","arguments":$arguments}""")

    /** The result of a tool that answers at once. */
    internal fun call(caller: Caller, tool: String, arguments: String = "{}"): JsonObject = result(callLater(caller, tool, arguments))

    internal fun result(answer: CompletableFuture<JsonObject?>): JsonObject {
        assertTrue("not answered yet", answer.isDone)
        val result = answer.get()!!.getAsJsonObject("result") ?: error("${answer.get()}")
        assertFalse(result.toString(), result.get("isError").asBoolean)
        return result.getAsJsonObject("structuredContent")
    }

    /** The message of a tool call that has to fail. */
    internal fun failure(caller: Caller, tool: String, arguments: String = "{}"): String {
        val answer = callLater(caller, tool, arguments).get()!!
        answer.getAsJsonObject("error")?.let { return it.string("message")!! }
        val result = answer.getAsJsonObject("result")
        assertTrue(result.toString(), result.get("isError").asBoolean)
        return result.getAsJsonArray("content")[0].asJsonObject.string("text")!!
    }

    internal fun createWorker(caller: Caller = Caller.External, extra: String = ""): ClaudeSession {
        val id = call(caller, GridApi.CREATE_SESSION, """{"title":"Fix jump","prompt":"Fix the \"jump\" bug"$extra}""").string("id")
        return manager.sessions.single { it.id == id }
    }

    internal fun hook(session: ClaudeSession, event: String, fields: String = ""): JsonObject? =
        hookLater(session, event, fields).also { assertTrue("Claude waits", it.isDone) }.get()

    internal fun hookLater(session: ClaudeSession, event: String, fields: String = ""): CompletableFuture<JsonObject?> =
        HookEvents(manager).handle(session.id, parse("""{"hook_event_name":"$event"$fields}""").asJsonObject)

    /** The worker does its task and reports. */
    internal fun finish(worker: ClaudeSession, outcome: String = "done") {
        hook(worker, "UserPromptSubmit")
        call(Caller.Pane(worker.id), GridApi.REPORT_RESULT, """{"outcome":"$outcome","summary":"Jump works"}""")
        assertNull(hook(worker, "Stop", ""","last_assistant_message":"All done""""))
    }

    protected fun parse(json: String): JsonElement = JsonParser.parseString(json)
}
