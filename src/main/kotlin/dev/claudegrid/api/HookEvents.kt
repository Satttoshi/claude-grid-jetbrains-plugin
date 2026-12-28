package dev.claudegrid.api

import com.google.gson.JsonObject
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.SessionStatus

/** Turns the events Claude's hooks report into the session's status. */
internal class HookEvents(private val manager: ClaudeSessionManager) {
    /** Handles the hook input [event] of pane [paneId]; returns the hook's answer to Claude, if any. */
    fun handle(paneId: String, event: JsonObject): JsonObject? {
        val session = manager.sessions.find { it.id == paneId } ?: return null
        when (event.string("hook_event_name")) {
            // Claude is up. After an exit as well: a resume without a conversation ends right away, and the launch
            // command starts claude again. In other states it only switched or compacted its conversation.
            "SessionStart" -> if (session.status == SessionStatus.STARTING || session.status == SessionStatus.EXITED) {
                manager.setStatus(session, if (session.awaitingPrompt) SessionStatus.STARTING else SessionStatus.IDLE)
            }
            "UserPromptSubmit" -> {
                session.awaitingPrompt = false
                working(session)
            }
            // Both ask the user something without a permission request being involved.
            "PreToolUse" -> needsInput(session, if (event.string("tool_name") == "ExitPlanMode") "plan approval" else "question")
            "PermissionRequest" -> needsInput(session, "permission for ${event.string("tool_name") ?: "a tool"}")
            // Comes seconds after a permission request, which said more precisely what it is about.
            "Notification" -> if (session.status != SessionStatus.NEEDS_INPUT) needsInput(session, event.string("message") ?: "waiting for input")
            // The tool ran, so whatever it was waiting for has been answered.
            "PostToolUse" -> if (session.status == SessionStatus.NEEDS_INPUT) working(session)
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

    private fun needsInput(session: ClaudeSession, detail: String) = manager.setStatus(session, SessionStatus.NEEDS_INPUT, detail)

    private fun stopped(session: ClaudeSession, event: JsonObject): JsonObject? {
        session.lastMessage = event.string("last_assistant_message") ?: session.lastMessage
        val unreported = session.isWorker && session.report == null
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

    companion object {
        /** The events to forward, with the matcher for each. */
        val EVENTS: Map<String, String?> = mapOf(
            "SessionStart" to null,
            "UserPromptSubmit" to null,
            "PreToolUse" to "AskUserQuestion|ExitPlanMode",
            "PermissionRequest" to null,
            "PostToolUse" to null,
            "Notification" to "permission_prompt|elicitation_dialog",
            "Stop" to null,
            "StopFailure" to null,
            "SessionEnd" to null,
        )

        const val REMINDER = "You have not reported the result of your task yet. If it is finished, or you cannot go on " +
            "without help, call the ${ApiFiles.SERVER_NAME} tool ${GridApi.REPORT_RESULT} now. If you are only waiting for " +
            "a background task, just end your turn again."
    }
}

internal fun JsonObject.string(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
