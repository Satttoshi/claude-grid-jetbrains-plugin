package dev.claudegrid.api

import com.google.gson.JsonObject
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.SessionStatus
import java.util.concurrent.CompletableFuture

/** Turns the events Claude's hooks report into the session's status. */
internal class HookEvents(private val manager: ClaudeSessionManager) {
    /**
     * Handles the hook input [event] of pane [paneId]; returns the hook's answer to Claude, if any. Only what the user is asked
     * may take its time to be answered.
     */
    fun handle(paneId: String, event: JsonObject): CompletableFuture<JsonObject?> {
        val session = manager.sessions.find { it.id == paneId } ?: return CompletableFuture.completedFuture(null)
        session.hasHooks = true
        val question = event.get("tool_input") as? JsonObject
        if (event.string("hook_event_name") == "PreToolUse" && event.string("tool_name") != "ExitPlanMode" && question != null) {
            return manager.takeQuestion(session, question)
        }
        if (event.string("hook_event_name") == "PermissionRequest") {
            handle(session, event)
            return manager.takeRequest(session, event.string("tool_name"), question)
        }
        return CompletableFuture.completedFuture(handle(session, event))
    }

    private fun handle(session: ClaudeSession, event: JsonObject): JsonObject? {
        when (event.string("hook_event_name")) {
            // Claude is up. After an exit as well: a resume without a conversation ends right away, and the launch
            // command starts claude again. In other states it only switched or compacted its conversation.
            "SessionStart" -> if (session.status == SessionStatus.STARTING || session.status == SessionStatus.EXITED) {
                manager.setStatus(session, if (session.awaitingPrompt) SessionStatus.STARTING else SessionStatus.IDLE)
                manager.claudeStarted(session)
            }
            "UserPromptSubmit" -> {
                session.awaitingPrompt = false
                working(session)
                manager.prompted(session, event.string("prompt").orEmpty())
            }
            // A question and a plan ask the user something without a permission request being involved.
            "PreToolUse" -> if (event.string("tool_name") == "ExitPlanMode") needsInput(session, "plan approval", "It has a plan and wants to begin with it.")
                else needsInput(session, "question", null)
            // A question or a plan has said before what it is about.
            "PermissionRequest" -> if (event.string("tool_name") !in ASKING || session.status != SessionStatus.NEEDS_INPUT) {
                needsInput(session, "permission for ${event.string("tool_name") ?: "a tool"}", wish(event))
            }
            // Comes seconds after a permission request, which said more precisely what it is about.
            "Notification" -> if (session.status != SessionStatus.NEEDS_INPUT) {
                (event.string("message") ?: "waiting for input").let { needsInput(session, it, it) }
            }
            // The tool ran, so whatever it was waiting for has been answered.
            "PostToolUse" -> {
                manager.requestGranted(session, event.string("tool_name"), event.get("tool_input") as? JsonObject)
                if (session.status == SessionStatus.NEEDS_INPUT) working(session)
            }
            "Stop" -> return stopped(session, event)
            "StopFailure" -> {
                session.lastMessage = event.string("last_assistant_message") ?: session.lastMessage
                manager.setStatus(session, SessionStatus.ERROR, event.string("error") ?: "unknown")
            }
            // After /clear and /resume claude goes on with another conversation.
            "SessionEnd" -> if (event.string("reason") !in setOf("clear", "resume")) manager.setStatus(session, SessionStatus.EXITED)
        }
        return null
    }

    private fun working(session: ClaudeSession) {
        session.inBackground = false
        manager.setStatus(session, SessionStatus.WORKING)
    }

    private fun needsInput(session: ClaudeSession, detail: String, permission: String?) {
        session.question = null
        session.permission = permission
        manager.setStatus(session, SessionStatus.NEEDS_INPUT, detail)
    }

    /** What Claude wants to be allowed, as a sentence. */
    private fun wish(event: JsonObject): String {
        val input = event.get("tool_input") as? JsonObject
        fun of(name: String) = input?.string(name)?.lines()?.let { if (it.size > 1) "${it.first()} …" else it.first() }?.take(MAX_WISH)
            ?.let { if ('`' in it) it else "`$it`" }
        return when (val tool = event.string("tool_name")) {
            "Bash", "PowerShell" -> of("command")?.let { "It wants to run $it" }
            "Edit", "MultiEdit", "Write", "NotebookEdit" -> (of("file_path") ?: of("notebook_path"))?.let { "It wants to change $it" }
            "Read" -> of("file_path")?.let { "It wants to read $it" }
            "WebFetch" -> of("url")?.let { "It wants to read $it" }
            else -> tool?.let { "It wants to use `$it`" }
        } ?: "It wants to be allowed something."
    }

    private fun stopped(session: ClaudeSession, event: JsonObject): JsonObject? {
        session.lastMessage = event.string("last_assistant_message") ?: session.lastMessage
        // What it was sent and has not got is nothing it could report on.
        val unreported = session.isWorker && session.report == null && session.delivery == null
        // Whoever started the worker waits for its verdict, so it is reminded once. stop_hook_active: it already was.
        if (unreported && event.get("stop_hook_active")?.asBoolean != true) {
            return json {
                addProperty("decision", "block")
                addProperty("reason", REMINDER)
            }
        }
        // Without a report, running background tasks mean that Claude will be woken up and goes on. After a report
        // they are leftovers such as a dev server.
        session.inBackground = session.report == null && (event.get("background_tasks")?.takeIf { it.isJsonArray }?.asJsonArray?.size() ?: 0) > 0
        if (session.inBackground) {
            manager.setStatus(session, SessionStatus.WORKING, "waiting for background tasks")
        } else {
            manager.setStatus(session, SessionStatus.IDLE)
        }
        return null
    }

    /** An event of Claude Code. If it [waits], its answer may take until the user has given it; every other one is answered at once. */
    class Event(val name: String, val matcher: String? = null, val waits: Boolean = false)

    companion object {
        private const val MAX_WISH = 300

        /** Tools that ask the user something. For Claude that is a permission as well. */
        private val ASKING = setOf("AskUserQuestion", "ExitPlanMode")

        /** The events to forward. */
        val EVENTS = listOf(
            Event("SessionStart"),
            Event("UserPromptSubmit"),
            Event("PreToolUse", "AskUserQuestion", waits = true),
            Event("PreToolUse", "ExitPlanMode"),
            Event("PermissionRequest", waits = true),
            Event("PostToolUse"),
            Event("Notification", "permission_prompt|elicitation_dialog"),
            Event("Stop"),
            Event("StopFailure"),
            Event("SessionEnd"),
        )

        const val REMINDER = "You have not reported the result of your task yet. If it is finished, or you cannot go on " +
            "without help, call the ${ApiFiles.SERVER_NAME} tool ${GridApi.REPORT_RESULT} now. If you are only waiting for " +
            "a background task, just end your turn again."
    }
}

internal fun JsonObject.string(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
