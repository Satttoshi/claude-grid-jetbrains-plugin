package dev.claudegrid.api

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import dev.claudegrid.session.ConversationTracker
import org.jetbrains.ide.BuiltInServerManager
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Who is calling the grid API. */
sealed interface Caller {
    /** The claude running in this pane. */
    data class Pane(val id: String) : Caller

    /** A tool outside the grid that the user connected (see [GridApiAccess.connectExternal]). */
    data object External : Caller
}

/**
 * Knows who may call the grid API of this project. Every pane gets its own token at launch, so a request tells which
 * pane it comes from. Tools outside the grid have no access until the user connects them. Thread-safe: requests are
 * checked on the web server's threads.
 */
@Service(Service.Level.PROJECT)
class GridApiAccess(private val project: Project) {
    /** Token by pane id. */
    private val paneTokens = ConcurrentHashMap<String, String>()

    /** Environment for a pane that is about to start; a token of an earlier launch stops working. */
    fun paneEnv(paneId: String): Map<String, String> {
        val token = newToken()
        paneTokens[paneId] = token
        return mapOf(ApiFiles.URL_ENV to baseUrl(), ApiFiles.TOKEN_ENV to token)
    }

    fun revokePane(paneId: String) {
        paneTokens.remove(paneId)
    }

    fun callerOf(token: String): Caller? {
        if (token.isEmpty()) return null
        paneTokens.entries.find { it.value == token }?.let { return Caller.Pane(it.key) }
        return Caller.External.takeIf { externalToken() == token }
    }

    /**
     * Where an external tool finds the current URL and its token. Only exists once the user connected one; deleting it
     * takes the access away at once.
     */
    val externalFile: Path get() = ConversationTracker.root.resolve("external").resolve("${project.locationHash}.json")

    /** Lets tools outside the grid call the API; returns the MCP configuration for them. The token stays the same. */
    fun connectExternal(): JsonObject {
        val token = externalToken() ?: newToken()
        writeExternal(token)
        return ApiFiles.serverConfig("${baseUrl()}/mcp", token)
    }

    val isExternalConnected: Boolean get() = Files.isRegularFile(externalFile)

    /** Takes the access away at once; connecting again creates a new token. */
    fun disconnectExternal() {
        Files.deleteIfExists(externalFile)
    }

    /** The port of the IDE's web server can differ from run to run. */
    fun refreshExternal() {
        externalToken()?.let(::writeExternal)
    }

    private fun externalToken(): String? = try {
        externalFile.takeIf { Files.isRegularFile(it) }
            ?.let { JsonParser.parseString(Files.readString(it)).asJsonObject.get("token").asString }
            ?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        LOG.warn("Cannot read $externalFile", e)
        null
    }

    private fun writeExternal(token: String) {
        val file = externalFile
        Files.createDirectories(file.parent)
        if (!Files.exists(file) && "posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        }
        Files.writeString(file, GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(json {
            addProperty("project", project.basePath)
            addProperty("url", "${baseUrl()}/mcp")
            addProperty("token", token)
        }))
    }

    private fun newToken() = UUID.randomUUID().toString()

    companion object {
        private val LOG = logger<GridApiAccess>()

        fun baseUrl(): String = "http://127.0.0.1:${BuiltInServerManager.getInstance().port}${GridHttpHandler.PREFIX}"

        fun getInstance(project: Project): GridApiAccess = project.service()
    }
}

/** Keeps the file of a connected external tool up to date, so it can reach the grid before anybody opened it. */
internal class RefreshExternalAccess : ProjectActivity {
    override suspend fun execute(project: Project) {
        BuiltInServerManager.getInstance().waitForStart()
        GridApiAccess.getInstance(project).refreshExternal()
    }
}
