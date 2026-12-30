package dev.claudegrid.api

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/** A tool call that cannot be carried out; the message goes to the calling agent. A tool that takes longer can fail with it later. */
internal class ToolException(message: String) : Exception(message)

/** The part of the Model Context Protocol the grid needs: stateless JSON-RPC requests that list and call tools. */
internal class McpServer(private val api: GridApi) {
    /** Answers one message; completes with null if it needs no answer (a notification). To be called on the EDT. */
    fun handle(message: JsonElement, caller: Caller): CompletableFuture<JsonObject?> {
        val request = message.takeIf { it.isJsonObject }?.asJsonObject
            ?: return CompletableFuture.completedFuture(error(JsonNull.INSTANCE, INVALID_REQUEST, "Expected a single JSON-RPC request"))
        val id = request.get("id") ?: return CompletableFuture.completedFuture(null)
        val params = request.get("params")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        return when (val method = request.string("method")) {
            "initialize" -> done(id, initialize(params, caller))
            "ping" -> done(id, JsonObject())
            "tools/list" -> done(id, json {
                add("tools", JsonArray().apply { api.toolsFor(caller).forEach { add(it.definition) } })
            })
            "tools/call" -> call(id, params, caller)
            else -> CompletableFuture.completedFuture(error(id, METHOD_NOT_FOUND, "Unknown method: $method"))
        }
    }

    private fun initialize(params: JsonObject, caller: Caller) = json {
        val requested = params.string("protocolVersion")
        addProperty("protocolVersion", requested?.takeIf { it in PROTOCOL_VERSIONS } ?: PROTOCOL_VERSIONS.first())
        add("capabilities", json { add("tools", JsonObject()) })
        add("serverInfo", json {
            addProperty("name", ApiFiles.SERVER_NAME)
            addProperty("version", "1")
        })
        addProperty("instructions", api.instructionsFor(caller))
    }

    private fun call(id: JsonElement, params: JsonObject, caller: Caller): CompletableFuture<JsonObject?> {
        val name = params.string("name")
        val tool = api.toolsFor(caller).find { it.name == name }
            ?: return CompletableFuture.completedFuture(error(id, INVALID_PARAMS, "Unknown tool: $name"))
        val arguments = params.get("arguments")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        val result = try {
            api.checkAllowed(caller)
            tool.run(caller, arguments)
        } catch (e: ToolException) {
            return done(id, text(e.message.orEmpty(), failed = true))
        }
        return result.handle { value, failure ->
            val cause = (failure as? CompletionException)?.cause ?: failure
            when (cause) {
                null -> result(id, text(value.toString(), failed = false).apply { add("structuredContent", value) })
                is ToolException -> result(id, text(cause.message.orEmpty(), failed = true))
                else -> throw CompletionException(cause)
            }
        }
    }

    private fun text(text: String, failed: Boolean) = json {
        add("content", JsonArray().apply {
            add(json {
                addProperty("type", "text")
                addProperty("text", text)
            })
        })
        addProperty("isError", failed)
    }

    private fun done(id: JsonElement, result: JsonObject): CompletableFuture<JsonObject?> =
        CompletableFuture.completedFuture(result(id, result))

    private fun result(id: JsonElement, result: JsonObject): JsonObject? = json {
        addProperty("jsonrpc", "2.0")
        add("id", id)
        add("result", result)
    }

    companion object {
        private val PROTOCOL_VERSIONS = listOf("2025-11-25", "2025-06-18", "2025-03-26")
        private const val INVALID_REQUEST = -32600
        private const val METHOD_NOT_FOUND = -32601
        private const val INVALID_PARAMS = -32602
        const val PARSE_ERROR = -32700

        fun error(id: JsonElement, code: Int, message: String): JsonObject = json {
            addProperty("jsonrpc", "2.0")
            add("id", id)
            add("error", json {
                addProperty("code", code)
                addProperty("message", message)
            })
        }
    }
}
