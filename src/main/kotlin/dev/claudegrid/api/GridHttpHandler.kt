package dev.claudegrid.api

import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonParser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import dev.claudegrid.board.BoardTasks
import dev.claudegrid.session.ClaudeSessionManager
import dev.claudegrid.session.SlideFiles
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.DefaultHttpHeaders
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaderValues
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.QueryStringDecoder
import org.jetbrains.ide.HttpRequestHandler
import org.jetbrains.io.FileResponses
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture

/**
 * The grid API on the IDE's built-in web server (loopback only): `<PREFIX>/mcp` is the MCP server, `<PREFIX>/hook`
 * takes what Claude's hooks report. The token of a request says which project and which pane it belongs to.
 *
 * `<PREFIX>/slides` has the files of [SlideFiles] for the page of the board, `<PREFIX>/pictures` what the user has pasted
 * there. A picture cannot send a token, so there the address itself is the secret.
 */
internal class GridHttpHandler : HttpRequestHandler() {
    override fun isSupported(request: FullHttpRequest): Boolean = checkPrefix(request.uri(), PREFIX.removePrefix("/"))

    override fun process(urlDecoder: QueryStringDecoder, request: FullHttpRequest, context: ChannelHandlerContext): Boolean {
        val channel = context.channel()
        val keepAlive = HttpUtil.isKeepAlive(request)
        fun reply(status: HttpResponseStatus, body: JsonElement? = null) = send(channel, keepAlive, status, body)

        val path = urlDecoder.path().removePrefix(PREFIX)
        // No web page has any business here; agents and tools do not send an origin.
        if (request.headers().contains(HttpHeaderNames.ORIGIN)) return reply(HttpResponseStatus.FORBIDDEN)
        if (path.startsWith(SLIDES) || path.startsWith(PICTURES)) {
            if (request.method() != HttpMethod.GET) return reply(HttpResponseStatus.METHOD_NOT_ALLOWED)
            val file = (if (path.startsWith(SLIDES)) SlideFiles.find(path.removePrefix(SLIDES)) else picture(path.removePrefix(PICTURES)))
                ?: return reply(HttpResponseStatus.NOT_FOUND)
            // It answers requests for a part of a file as well, but does not say so. The browser only lets somebody jump to
            // another place in a sound if it knows.
            FileResponses.sendFile(request, channel, file, DefaultHttpHeaders().add(HttpHeaderNames.ACCEPT_RANGES, HttpHeaderValues.BYTES))
            return true
        }
        if (path != "/mcp" && path != "/hook") return reply(HttpResponseStatus.NOT_FOUND)
        if (request.method() != HttpMethod.POST) return reply(HttpResponseStatus.METHOD_NOT_ALLOWED)
        val token = request.headers().get(HttpHeaderNames.AUTHORIZATION).orEmpty().removePrefix("Bearer ").trim()
        val (project, caller) = authenticate(token) ?: return reply(HttpResponseStatus.UNAUTHORIZED)
        val message = try {
            JsonParser.parseString(request.content().toString(Charsets.UTF_8))
        } catch (_: Exception) {
            return reply(HttpResponseStatus.BAD_REQUEST, McpServer.error(JsonNull.INSTANCE, McpServer.PARSE_ERROR, "Invalid JSON"))
        }

        // Sessions live on the EDT. A status has to arrive even while a dialog is open; tools may change the UI and wait.
        val hook = path == "/hook"
        val modality = if (hook) ModalityState.any() else ModalityState.nonModal()
        ApplicationManager.getApplication().invokeLater({
            val answer: CompletableFuture<out JsonElement?> = try {
                if (hook) {
                    val event = message.takeIf { it.isJsonObject }?.asJsonObject
                    if (event != null && caller is Caller.Pane) {
                        HookEvents(ClaudeSessionManager.getInstance(project)).handle(caller.id, event).also { answer ->
                            // Claude does not wait for the answer any more.
                            if (!answer.isDone) channel.closeFuture().addListener { answer.cancel(false) }
                        }
                    } else CompletableFuture.completedFuture(null)
                } else {
                    GridApi.getInstance(project).mcp.handle(message, caller)
                }
            } catch (e: Exception) {
                CompletableFuture.failedFuture(e)
            }
            answer.whenComplete { body, failure ->
                if (failure is CancellationException) {
                    // Nobody is there any more to hear it.
                } else if (failure != null) {
                    LOG.warn("Grid API request failed", failure)
                    reply(HttpResponseStatus.INTERNAL_SERVER_ERROR)
                } else {
                    // A notification has no answer (202); a hook without one simply lets Claude go on (200).
                    reply(if (body == null && !hook) HttpResponseStatus.ACCEPTED else HttpResponseStatus.OK, body)
                }
            }
        }, modality, project.disposed)
        return true
    }

    private fun picture(place: String): Path? =
        ProjectManager.getInstance().openProjects.firstNotNullOfOrNull { if (it.isDisposed) null else it.serviceIfCreated<BoardTasks>()?.pictureAt(place) }

    private fun authenticate(token: String): Pair<Project, Caller>? =
        ProjectManager.getInstance().openProjects.firstNotNullOfOrNull { project ->
            if (project.isDisposed) null else GridApiAccess.getInstance(project).callerOf(token)?.let { project to it }
        }

    private fun send(channel: Channel, keepAlive: Boolean, status: HttpResponseStatus, body: JsonElement?): Boolean {
        val content = body?.toString()?.toByteArray().let { if (it == null) Unpooled.EMPTY_BUFFER else Unpooled.wrappedBuffer(it) }
        val response = DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, content)
        if (body != null) response.headers().set(HttpHeaderNames.CONTENT_TYPE, "application/json")
        HttpUtil.setContentLength(response, content.readableBytes().toLong())
        HttpUtil.setKeepAlive(response, keepAlive)
        val written = channel.writeAndFlush(response)
        if (!keepAlive) written.addListener(ChannelFutureListener.CLOSE)
        return true
    }

    companion object {
        const val PREFIX = "/api/claude-grid"
        const val SLIDES = "/slides/"
        const val PICTURES = "/pictures/"
        private val LOG = logger<GridHttpHandler>()
    }
}
