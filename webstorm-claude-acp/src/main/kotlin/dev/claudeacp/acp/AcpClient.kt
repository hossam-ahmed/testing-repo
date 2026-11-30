package dev.claudeacp.acp

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import java.io.BufferedWriter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class AcpException(val code: Int, message: String) : RuntimeException(message)

/**
 * Minimal Agent Client Protocol client: newline-delimited JSON-RPC 2.0 over the
 * agent process's stdin/stdout.
 */
class AcpClient(
    private val commandLine: GeneralCommandLine,
    private val handler: Handler,
) : Disposable {

    interface Handler {
        /** Notification from the agent (e.g. `session/update`). Called on the reader thread. */
        fun onNotification(method: String, params: JsonObject)

        /**
         * Request from the agent (e.g. `session/request_permission`, `fs/read_text_file`).
         * Called on a pooled thread, may block. Return the JSON-RPC `result`; throw [AcpException] to reply with an error.
         */
        fun onRequest(method: String, params: JsonObject): JsonElement

        fun onExit(message: String)
    }

    private val log = Logger.getInstance(AcpClient::class.java)
    private val gson: Gson = GsonBuilder().serializeNulls().create()
    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonElement>>()
    private val writeLock = Any()

    private lateinit var process: Process
    private lateinit var writer: BufferedWriter

    @Volatile
    private var closed = false

    fun start() {
        process = commandLine.createProcess()
        writer = process.outputStream.bufferedWriter(Charsets.UTF_8)
        Thread(::readLoop, "acp-stdout").apply { isDaemon = true }.start()
        Thread({
            process.errorStream.bufferedReader(Charsets.UTF_8).forEachLine { log.info("[agent] $it") }
        }, "acp-stderr").apply { isDaemon = true }.start()
    }

    fun request(method: String, params: JsonElement): CompletableFuture<JsonElement> {
        val id = nextId.getAndIncrement()
        val future = CompletableFuture<JsonElement>()
        pending[id] = future
        val msg = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", id)
            addProperty("method", method)
            add("params", params)
        }
        try {
            send(msg)
        } catch (e: Exception) {
            pending.remove(id)
            future.completeExceptionally(e)
        }
        return future
    }

    fun notify(method: String, params: JsonElement) {
        send(JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("method", method)
            add("params", params)
        })
    }

    private fun send(msg: JsonObject) {
        val line = gson.toJson(msg)
        synchronized(writeLock) {
            writer.write(line)
            writer.write("\n")
            writer.flush()
        }
    }

    private fun readLoop() {
        try {
            process.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                val msg = try {
                    JsonParser.parseString(line).asJsonObject
                } catch (e: Exception) {
                    log.warn("Non-JSON line from agent: $line")
                    return@forEachLine
                }
                dispatch(msg)
            }
        } catch (e: Exception) {
            if (!closed) log.warn("ACP reader failed", e)
        }
        val reason = if (closed) "closed" else "Agent process exited"
        pending.values.forEach { it.completeExceptionally(AcpException(-32000, reason)) }
        pending.clear()
        if (!closed) handler.onExit(reason)
    }

    private fun dispatch(msg: JsonObject) {
        val method = msg.get("method")?.takeIf { it.isJsonPrimitive }?.asString
        val id = msg.get("id")
        val params = msg.get("params")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        when {
            method != null && id != null && !id.isJsonNull -> respondAsync(id, method, params)
            method != null -> runCatching { handler.onNotification(method, params) }
                .onFailure { log.warn("Notification handler failed: $method", it) }
            id != null && id.isJsonPrimitive -> completeResponse(id.asLong, msg)
        }
    }

    private fun completeResponse(id: Long, msg: JsonObject) {
        val future = pending.remove(id) ?: return
        val error = msg.get("error")?.takeIf { it.isJsonObject }?.asJsonObject
        if (error != null) {
            val code = error.get("code")?.asInt ?: -32603
            val message = error.get("message")?.asString ?: "Unknown error"
            future.completeExceptionally(AcpException(code, message))
        } else {
            future.complete(msg.get("result") ?: JsonObject())
        }
    }

    private fun respondAsync(id: JsonElement, method: String, params: JsonObject) {
        Thread({
            val reply = JsonObject().apply {
                addProperty("jsonrpc", "2.0")
                add("id", id)
            }
            try {
                reply.add("result", handler.onRequest(method, params))
            } catch (e: AcpException) {
                reply.add("error", errorObject(e.code, e.message ?: "error"))
            } catch (e: Throwable) {
                log.warn("Request handler failed: $method", e)
                reply.add("error", errorObject(-32603, e.message ?: e.javaClass.simpleName))
            }
            runCatching { send(reply) }.onFailure { log.warn("Failed to send response", it) }
        }, "acp-request-$method").apply { isDaemon = true }.start()
    }

    private fun errorObject(code: Int, message: String) = JsonObject().apply {
        addProperty("code", code)
        addProperty("message", message)
    }

    override fun dispose() {
        closed = true
        if (::process.isInitialized) process.destroy()
    }
}
