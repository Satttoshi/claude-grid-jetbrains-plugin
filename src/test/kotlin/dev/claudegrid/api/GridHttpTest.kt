package dev.claudegrid.api

import com.google.gson.JsonParser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.PlatformTestUtil
import dev.claudegrid.board.BoardTasks
import dev.claudegrid.session.ConversationTracker
import dev.claudegrid.session.SessionStatus
import dev.claudegrid.session.SlideFiles
import org.jetbrains.ide.BuiltInServerManager
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Future

/** Requests through the IDE's real web server. */
class GridHttpTest : GridApiTestCase() {
    private val list = """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"${GridApi.LIST_SESSIONS}"}}"""

    override fun setUp() {
        super.setUp()
        await(background { BuiltInServerManager.getInstance().waitForStart() })
    }

    private fun <T> background(action: () -> T): Future<T> = ApplicationManager.getApplication().executeOnPooledThread(Callable { action() })

    /** Lets the EDT work meanwhile, since requests are answered there. */
    private fun <T> await(future: Future<T>): T {
        PlatformTestUtil.waitWithEventsDispatching("no answer", { future.isDone }, 20)
        return future.get()
    }

    private fun send(path: String, token: String?, body: String, vararg headers: String, method: String = "POST"): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI(GridApiAccess.baseUrl() + path)).method(method, HttpRequest.BodyPublishers.ofString(body))
        token?.let { request.header("Authorization", "Bearer $it") }
        if (headers.isNotEmpty()) request.headers(*headers)
        return await(background { HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString()) })
    }

    private fun token(terminal: Int = terminals.lastIndex) = terminals[terminal].env.getValue(ApiFiles.TOKEN_ENV)

    fun `test a pane calls the API with the token from its environment`() {
        val session = manager.createSession()
        assertEquals(GridApiAccess.baseUrl(), terminals.last().env[ApiFiles.URL_ENV])
        val response = send("/mcp", token(), list)
        assertEquals(200, response.statusCode())
        val answer = JsonParser.parseString(response.body()).asJsonObject
        assertEquals(7, answer.get("id").asInt)
        assertTrue(session.id in answer.toString())
        assertEquals(202, send("/mcp", token(), """{"jsonrpc":"2.0","method":"notifications/initialized"}""").statusCode())
    }

    fun `test requests without a valid token, from web pages or of the wrong kind are refused`() {
        manager.createSession()
        assertEquals(401, send("/mcp", null, list).statusCode())
        assertEquals(401, send("/mcp", "wrong", list).statusCode())
        assertEquals(403, send("/mcp", token(), list, "Origin", "http://localhost:3000").statusCode())
        assertEquals(405, send("/mcp", token(), "", method = "GET").statusCode())
        assertEquals(400, send("/mcp", token(), "{").statusCode())
        assertEquals(404, send("/other", token(), list).statusCode())
    }

    fun `test a token ends with its launch`() {
        manager.reload(manager.createSession())
        assertEquals(401, send("/mcp", token(0), list).statusCode())
        assertEquals(200, send("/mcp", token(1), list).statusCode())
        manager.close(manager.sessions.single())
        assertEquals(401, send("/mcp", token(1), list).statusCode())
    }

    fun `test external tools have access only after the user connected one`() {
        val access = GridApiAccess.getInstance(project)
        access.refreshExternal()
        assertFalse(Files.exists(access.externalFile))

        val server = access.connectExternal().getAsJsonObject("mcpServers").getAsJsonObject(ApiFiles.SERVER_NAME)
        val token = server.getAsJsonObject("headers").string("Authorization")!!.removePrefix("Bearer ")
        assertEquals(200, send("/mcp", token, list).statusCode())
        val saved = JsonParser.parseString(Files.readString(access.externalFile)).asJsonObject
        assertEquals(token, saved.string("token"))
        assertEquals(server.string("url"), saved.string("url"))
        if (!SystemInfo.isWindows) assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(access.externalFile)))
        assertEquals(server, access.connectExternal().getAsJsonObject("mcpServers").getAsJsonObject(ApiFiles.SERVER_NAME))

        assertTrue(access.isExternalConnected)
        access.disconnectExternal()
        assertEquals(401, send("/mcp", token, list).statusCode())
    }

    fun `test the page of the board gets the files of slides, also a part of one`() {
        val picture = Files.writeString(Files.createTempFile("claude-grid", ".png"), "0123456789")
        val slides = SlideFiles.take(parse("""[{"title":"A","show":[{"file":"$picture"}]}]"""), picture.parent, SlideFiles.placeOf(project))
        Files.delete(picture)
        val path = "/slides/${slides.folder}/0.png"
        send(path, null, "", method = "GET").let {
            assertEquals(200 to "0123456789", it.statusCode() to it.body())
            assertEquals("image/png" to "bytes", it.headers().firstValue("Content-Type").get() to it.headers().firstValue("Accept-Ranges").get())
        }
        send(path, null, "", "Range", "bytes=4-6", method = "GET").let { assertEquals(206 to "456", it.statusCode() to it.body()) }
        assertEquals("not for web pages", 403, send(path, null, "", "Origin", "http://localhost:3000", method = "GET").statusCode())
        assertEquals(405, send(path, null, "").statusCode())
        for (elsewhere in listOf("/slides/${slides.folder}/1.png", "/slides/${slides.folder}", "/slides/${slides.folder}/..%2F..%2F..%2Fmcp.json", "/slides/..%2Fmcp.json")) {
            assertEquals(elsewhere, 404, send(elsewhere, null, "", method = "GET").statusCode())
        }
        SlideFiles.sweep(SlideFiles.placeOf(project), emptySet(), System.currentTimeMillis() + 3_600_000)
    }

    fun `test the page of the board gets the pictures the user has pasted`() {
        val root = Files.createTempDirectory("claude-grid-pictures")
        val tasks = BoardTasks.getInstance(project)
        val before = tasks.root
        try {
            tasks.root = root
            Files.writeString(Files.createDirectories(root.resolve(".claude-grid")).resolve("TASKS.md"), "- [ ] Water the roses\n")
            var name: String? = null
            tasks.refresh()
            tasks.addPicture(Base64.getEncoder().encodeToString(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x0A))) { it, _ -> name = it }
            PlatformTestUtil.waitWithEventsDispatching("no answer", { name != null && tasks.picture() != null }, 20)
            val folder = tasks.picture()!!.string("pictures")!!.removePrefix(GridApiAccess.baseUrl())
            send(folder + name, null, "", method = "GET").let { assertEquals(200 to "image/png", it.statusCode() to it.headers().firstValue("Content-Type").get()) }
            assertEquals("not for web pages", 403, send(folder + name, null, "", "Origin", "http://localhost:3000", method = "GET").statusCode())
            assertEquals(405, send(folder + name, null, "").statusCode())
            for (elsewhere in listOf("/pictures/$name", "/pictures/guessed/$name", folder, "$folder..%2FTASKS.md")) assertEquals(elsewhere, 404, send(elsewhere, null, "", method = "GET").statusCode())
        } finally {
            tasks.root = before
            root.toFile().deleteRecursively()
        }
    }

    /** Runs the real hook command in a shell, the way Claude Code would. */
    fun `test the hook command reports to the pane's session and returns the answer`() {
        if (SystemInfo.isWindows) return
        val worker = createWorker()
        val hooks = JsonParser.parseString(Files.readString(ConversationTracker.settingsFile)).asJsonObject.getAsJsonObject("hooks")
        fun run(event: String, environment: Map<String, String> = terminals.last().env): String {
            val command = hooks.getAsJsonArray(event)[0].asJsonObject.getAsJsonArray("hooks")[0].asJsonObject.string("command")
            return await(background {
                val process = ProcessBuilder("/bin/sh", "-c", command).apply {
                    environment().keys.removeAll { it.startsWith("CLAUDE_GRID") }
                    environment().putAll(environment)
                }.start()
                process.outputStream.use { it.write("""{"hook_event_name":"$event"}""".toByteArray()) }
                val output = process.inputStream.readBytes().decodeToString()
                assertEquals(0, process.waitFor())
                output
            })
        }
        assertEquals("", run("UserPromptSubmit"))
        assertEquals(SessionStatus.WORKING, worker.status)
        assertEquals("block", JsonParser.parseString(run("Stop")).asJsonObject.string("decision"))
        // Neither a refused request nor a claude outside the grid may disturb Claude.
        assertEquals("", run("Stop", terminals.last().env + (ApiFiles.TOKEN_ENV to "wrong")))
        assertEquals("", run("Stop", emptyMap()))
    }
}
