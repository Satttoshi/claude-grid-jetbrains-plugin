package dev.claudegrid.session

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.logger
import dev.claudegrid.api.ApiFiles
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Learns which conversation each pane's `claude` is actually in. The id a pane starts with is not enough to resume it:
 * resuming another conversation inside the pane (`/resume`, Claude's picker) or `/clear` switches Claude to a
 * different conversation id.
 *
 * Every pane starts claude with `--settings <[settingsFile]>`, which adds a `SessionStart` hook (fired on startup,
 * resume, clear and compact). The hook writes Claude's hook input, which contains `session_id`, to
 * `<[dir]>/<pane id>.json`, and the pid of the `claude` process (the hook shell's parent) to `<pane id>.pid`.
 * Only that one claude launch is affected; no settings file of the user is changed.
 *
 * The same settings file forwards Claude's activity to the grid API (see [ApiFiles.statusHooks]).
 */
object ConversationTracker {
    /** Env vars the hook reads; set in each pane's terminal. */
    const val PANE_ENV = "CLAUDE_GRID_SESSION"
    const val DIR_ENV = "CLAUDE_GRID_DIR"

    private val LOG = logger<ConversationTracker>()
    private val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val SESSION_ID = Regex("\"session_id\"\\s*:\\s*\"([^\"]+)\"")
    private val ASSISTANT_ENTRY = Regex("\"type\"\\s*:\\s*\"assistant\"")

    /** Transcripts above this size are not searched for an answer; they hold a conversation for sure. */
    private const val MAX_SCANNED_TRANSCRIPT = 256 * 1024L

    internal val root: Path by lazy { PathManager.getSystemDir().resolve("claude-grid") }
    val dir: Path by lazy { root.resolve("conversations").also { Files.createDirectories(it) } }

    /** Rewritten once per IDE run, so a plugin update can change the hook. */
    val settingsFile: Path by lazy {
        dir // make sure the hook's target directory exists
        root.resolve("hook-settings.json").also { Files.writeString(it, hookSettings()) }
    }

    private class Cached(val modified: Long, val conversationId: String?)
    private val cache = ConcurrentHashMap<String, Cached>()

    /** The conversation the pane's claude reported last, or null if it never reported one. Cheap when nothing changed. */
    fun conversationId(paneId: String): String? {
        val file = dir.resolve("$paneId.json")
        return try {
            if (!Files.isRegularFile(file)) return null
            val modified = Files.getLastModifiedTime(file).toMillis()
            cache[paneId]?.takeIf { it.modified == modified }?.let { return it.conversationId }
            val id = SESSION_ID.find(Files.readString(file))?.groupValues?.get(1)?.takeIf { UUID.matches(it) }
            cache[paneId] = Cached(modified, id)
            id
        } catch (e: Exception) {
            LOG.debug("Cannot read conversation id of pane $paneId", e)
            null
        }
    }

    /**
     * Whether the conversation the pane's claude reported last holds anything to come back to, or null if that is
     * unknown (claude has not reported yet, or its transcript location cannot be read).
     *
     * Claude Code creates a conversation's transcript only with the first prompt, so a pane that was merely opened has
     * none. After `/clear` the new transcript exists but holds only bookkeeping and the command itself, so a
     * conversation counts as started once it contains an answer of Claude.
     */
    fun hasMessages(paneId: String): Boolean? {
        val file = dir.resolve("$paneId.json")
        return try {
            if (!Files.isRegularFile(file)) return null
            val reported = JsonParser.parseString(Files.readString(file)).asJsonObject.get("transcript_path")
            val transcript = Path.of(reported?.takeIf { it.isJsonPrimitive }?.asString ?: return null)
            when {
                Files.isRegularFile(transcript) ->
                    Files.size(transcript) > MAX_SCANNED_TRANSCRIPT ||
                        Files.lines(transcript).use { lines -> lines.anyMatch { ASSISTANT_ENTRY.containsMatchIn(it) } }
                // No transcript in a known place: nothing was written. An unknown place may just be a path we cannot follow.
                transcript.parent?.let { Files.isDirectory(it) } == true -> false
                else -> null
            }
        } catch (e: Exception) {
            LOG.debug("Cannot read transcript of pane $paneId", e)
            null
        }
    }

    /**
     * The pane's running `claude` process, as reported by its SessionStart hook, or null if unknown or gone.
     * Only a live process named like claude that started before the report counts, so a reused pid is never returned.
     */
    fun claudeProcess(paneId: String): ProcessHandle? {
        val file = dir.resolve("$paneId.pid")
        return try {
            if (!Files.isRegularFile(file)) return null
            val reported = Files.getLastModifiedTime(file).toInstant()
            val pid = Files.readString(file).trim().toLongOrNull() ?: return null
            ProcessHandle.of(pid).orElse(null)?.takeIf { process ->
                process.isAlive && isClaude(process.info()) &&
                    process.info().startInstant().map { !it.isAfter(reported) }.orElse(false)
            }
        } catch (e: Exception) {
            LOG.debug("Cannot read claude pid of pane $paneId", e)
            null
        }
    }

    /**
     * The native build lives in `.../claude/versions/<version>` or is called `claude`; the npm package runs as
     * `node .../@anthropic-ai/claude-code/cli.js`. Only the executable and the script are checked, not the whole
     * command line, which may mention "claude" for other reasons (e.g. a classpath).
     */
    private fun isClaude(info: ProcessHandle.Info): Boolean {
        val exe = info.command().orElse("")
        if (exe.split('/', '\\').any { it.equals("claude", ignoreCase = true) || it.startsWith("claude.", ignoreCase = true) }) return true
        val script = info.arguments().orElse(emptyArray()).firstOrNull() ?: return false
        return script.contains("claude-code", ignoreCase = true)
    }

    /** Deletes what the hook wrote for a pane that is gone for good. */
    fun forget(paneId: String) {
        cache.remove(paneId)
        try {
            Files.deleteIfExists(dir.resolve("$paneId.json"))
            Files.deleteIfExists(dir.resolve("$paneId.pid"))
            Files.deleteIfExists(promptFile(paneId))
        } catch (e: Exception) {
            LOG.debug("Cannot delete conversation file of pane $paneId", e)
        }
    }

    /** The first prompt of a pane started through the grid API; the launch command reads it from here. */
    fun promptFile(paneId: String): Path = dir.resolve("$paneId.prompt")

    /** Only ids we produced or validated end up in shell commands. */
    fun isValidId(id: String?): Boolean = id != null && UUID.matches(id)

    private fun hookSettings(): String {
        val target = "\"\$$DIR_ENV/\$$PANE_ENV.json\""
        val pidFile = "\"\$$DIR_ENV/\$$PANE_ENV.pid\""
        // Write via a temp file so the IDE never reads a half-written file; always exit 0 so Claude reports no hook error.
        // The hook's shell is a child of claude, so $PPID is claude's pid (lets a reload stop claude gracefully).
        val command = "if [ -n \"\$$PANE_ENV\" ] && [ -d \"\$$DIR_ENV\" ]; then " +
            "cat > $target.tmp && mv -f $target.tmp $target; echo \"\$PPID\" > $pidFile; fi; true"
        val hooks = ApiFiles.statusHooks()
        hooks.add("SessionStart", ApiFiles.commandHook(command).apply { addAll(hooks.getAsJsonArray("SessionStart")) })
        return JsonObject().apply {
            add("hooks", hooks)
            add("permissions", ApiFiles.permissions())
        }.toString()
    }
}
