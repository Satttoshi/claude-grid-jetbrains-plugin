package dev.claudegrid.api

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.intellij.openapi.util.SystemInfo
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.ConversationTracker
import java.nio.file.Files
import java.nio.file.Path

/**
 * What every pane's `claude` is started with to take part in the grid API: the MCP server (`--mcp-config`) and the
 * hooks and permissions that go into the `--settings` file of [ConversationTracker]. The files hold no secrets and no
 * port; both come from the pane's environment (see [GridApiAccess.paneEnv]).
 */
object ApiFiles {
    const val SERVER_NAME = "claude-grid"
    const val URL_ENV = "CLAUDE_GRID_API"
    const val TOKEN_ENV = "CLAUDE_GRID_TOKEN"

    /** The first prompt in shells that cannot pass the real one as an argument. */
    const val FETCH_TASK_PROMPT = "Call the $SERVER_NAME tool ${GridApi.GET_TASK} and do what it says."

    /** Claude Code gives up on a call after this; longer than the longest wait a caller can ask for. */
    const val CALL_TIMEOUT_MS = (GridApi.MAX_WAIT_SECONDS + 60) * 1000

    /** Null if an administrator deployed a fixed set of MCP servers: claude does not accept others next to it. */
    val mcpConfig: Path? by lazy {
        if (Files.exists(managedMcp())) return@lazy null
        ConversationTracker.root.resolve("mcp.json").also {
            Files.createDirectories(it.parent)
            Files.writeString(it, serverConfig("\${$URL_ENV}/mcp", "\${$TOKEN_ENV}").toString())
        }
    }

    /** The configuration of the grid's MCP server in the format of `.mcp.json`. */
    fun serverConfig(url: String, token: String): JsonObject = json {
        add("mcpServers", json {
            add(SERVER_NAME, json {
                addProperty("type", "http")
                addProperty("url", url)
                addProperty("timeout", CALL_TIMEOUT_MS)
                add("headers", json { addProperty("Authorization", "Bearer $token") })
            })
        })
    }

    private fun managedMcp(): Path = Path.of(
        when {
            SystemInfo.isMac -> "/Library/Application Support/ClaudeCode/managed-mcp.json"
            SystemInfo.isWindows -> "C:\\Program Files\\ClaudeCode\\managed-mcp.json"
            else -> "/etc/claude-code/managed-mcp.json"
        }
    )

    /**
     * Forwards what Claude does to [GridHttpHandler]. A command with curl rather than an `http` hook: that one goes
     * through the Bash sandbox's network rules, and it reports every failure to the user. Only events that old
     * versions know as well, because claude warns about unknown ones at every start.
     */
    fun statusHooks(): JsonObject {
        fun command(seconds: Long) = "if [ -n \"\$$URL_ENV\" ]; then curl -sf -m $seconds --noproxy '*' -H \"Authorization: Bearer \$$TOKEN_ENV\" " +
            "-H 'Content-Type: application/json' --data-binary @- \"\$$URL_ENV/hook\" 2>/dev/null; fi; true"
        return json {
            for (event in HookEvents.EVENTS) {
                val all = getAsJsonArray(event.name) ?: JsonArray().also { add(event.name, it) }
                // Each limit is a bit longer than the one before it, so that the board gives a question back before curl gives up.
                val waiting = ClaudeSessionManager.QUESTION_SECONDS + 30
                all.addAll(if (event.waits) commandHook(command(waiting), event.matcher, waiting + 30) else commandHook(command(5), event.matcher))
            }
        }
    }

    /** [timeout] in seconds; without one, Claude Code decides. */
    fun commandHook(command: String, matcher: String? = null, timeout: Long? = null): JsonArray = JsonArray().apply {
        add(json {
            matcher?.let { addProperty("matcher", it) }
            add("hooks", JsonArray().apply {
                add(json {
                    addProperty("type", "command")
                    addProperty("command", command)
                    timeout?.let { addProperty("timeout", it) }
                })
            })
        })
    }

    /** Tools that only read or report need no confirmation; starting, messaging and closing sessions is up to the user. */
    fun permissions(): JsonObject = json {
        add("allow", JsonArray().apply { GridApi.HARMLESS_TOOLS.forEach { add("mcp__${SERVER_NAME}__$it") } })
    }
}

internal fun json(build: JsonObject.() -> Unit): JsonObject = JsonObject().apply(build)
