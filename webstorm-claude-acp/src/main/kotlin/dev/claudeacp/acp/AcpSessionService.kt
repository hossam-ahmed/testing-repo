package dev.claudeacp.acp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.EnvironmentUtil
import com.intellij.util.execution.ParametersListUtil
import dev.claudeacp.AcpSettings
import java.io.File
import java.util.concurrent.CompletableFuture

/** Receives events from the agent. All callbacks may arrive on background threads. */
interface ChatListener {
    fun onSessionUpdate(update: JsonObject)
    fun onTurnFinished(stopReason: String?, error: String?)
    fun onStatus(text: String)

    /** Return the chosen `optionId`, or null if the user dismissed the prompt. */
    fun requestPermission(toolTitle: String, options: List<PermissionOption>): CompletableFuture<String?>

    /** Text to put in the input box (used by "Ask Claude About Selection"). */
    fun onDraft(text: String)
}

data class PermissionOption(val id: String, val name: String, val kind: String)

/** One ACP agent process + one session per project. Created lazily on the first prompt. */
@Service(Service.Level.PROJECT)
class AcpSessionService(private val project: Project) : Disposable {

    @Volatile
    var listener: ChatListener? = null

    private val files = IdeFileAccess(project)
    private var client: AcpClient? = null
    private var sessionFuture: CompletableFuture<String>? = null

    @Synchronized
    private fun ensureSession(): CompletableFuture<String> {
        sessionFuture?.let { return it }
        val result = CompletableFuture<String>()
        sessionFuture = result
        try {
            val c = AcpClient(buildCommandLine(), ClientHandler())
            client = c
            listener?.onStatus("Starting agent…")
            c.start()
            val initParams = JsonObject().apply {
                addProperty("protocolVersion", 1)
                add("clientCapabilities", JsonObject().apply {
                    add("fs", JsonObject().apply {
                        addProperty("readTextFile", true)
                        addProperty("writeTextFile", true)
                    })
                })
            }
            c.request("initialize", initParams)
                .thenCompose {
                    val cwd = project.basePath ?: System.getProperty("user.home")
                    c.request("session/new", JsonObject().apply {
                        addProperty("cwd", cwd)
                        add("mcpServers", JsonArray())
                    })
                }
                .whenComplete { r, err ->
                    if (err != null) {
                        resetAfterFailure()
                        result.completeExceptionally(err)
                    } else {
                        listener?.onStatus("Connected")
                        result.complete(r.asJsonObject.get("sessionId").asString)
                    }
                }
        } catch (e: Exception) {
            resetAfterFailure()
            result.completeExceptionally(e)
        }
        return result
    }

    fun sendPrompt(text: String) {
        ensureSession()
            .thenCompose { sid ->
                val params = JsonObject().apply {
                    addProperty("sessionId", sid)
                    add("prompt", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("type", "text")
                            addProperty("text", text)
                        })
                    })
                }
                client!!.request("session/prompt", params)
            }
            .whenComplete { r, err ->
                if (err != null) {
                    listener?.onTurnFinished(null, friendlyError(err))
                } else {
                    listener?.onTurnFinished(r.asJsonObject.get("stopReason")?.asString, null)
                }
            }
    }

    fun cancel() {
        val sid = sessionFuture?.takeIf { it.isDone && !it.isCompletedExceptionally }?.getNow(null) ?: return
        runCatching {
            client?.notify("session/cancel", JsonObject().apply { addProperty("sessionId", sid) })
        }
    }

    /** Drops the agent process; the next prompt starts a fresh session. */
    @Synchronized
    fun reset() {
        client?.dispose()
        client = null
        sessionFuture = null
    }

    @Synchronized
    private fun resetAfterFailure() {
        client?.dispose()
        client = null
        sessionFuture = null
    }

    private fun buildCommandLine(): GeneralCommandLine {
        val parts = ParametersListUtil.parse(AcpSettings.getInstance().state.agentCommand)
        if (parts.isEmpty()) throw IllegalStateException("Agent command is empty (Settings → Tools → Claude Code (ACP))")
        return GeneralCommandLine(parts)
            .withEnvironment(EnvironmentUtil.getEnvironmentMap()) // GUI-launched IDEs often lack the shell PATH
            .withWorkDirectory(project.basePath?.let { File(it) })
            .withRedirectErrorStream(false)
    }

    private fun friendlyError(err: Throwable): String {
        val cause = (err as? java.util.concurrent.CompletionException)?.cause ?: err
        val msg = cause.message ?: cause.javaClass.simpleName
        return if (msg.contains("auth", ignoreCase = true)) {
            "$msg\nSign in first: run `claude` in a terminal and log in with your Claude account, then try again."
        } else msg
    }

    private inner class ClientHandler : AcpClient.Handler {
        override fun onNotification(method: String, params: JsonObject) {
            if (method == "session/update") {
                params.get("update")?.takeIf { it.isJsonObject }?.let { listener?.onSessionUpdate(it.asJsonObject) }
            }
        }

        override fun onRequest(method: String, params: JsonObject): JsonElement = when (method) {
            "session/request_permission" -> handlePermission(params)
            "fs/read_text_file" -> JsonObject().apply {
                addProperty(
                    "content",
                    files.read(
                        params.get("path").asString,
                        params.get("line")?.takeIf { !it.isJsonNull }?.asInt,
                        params.get("limit")?.takeIf { !it.isJsonNull }?.asInt,
                    ),
                )
            }
            "fs/write_text_file" -> {
                files.write(params.get("path").asString, params.get("content").asString)
                JsonObject()
            }
            else -> throw AcpException(-32601, "Method not found: $method")
        }

        override fun onExit(message: String) {
            resetAfterFailure()
            listener?.onStatus("$message — a new session starts with your next message")
            listener?.onTurnFinished(null, message)
        }

        private fun handlePermission(params: JsonObject): JsonElement {
            val title = params.getAsJsonObject("toolCall")?.get("title")?.takeIf { it.isJsonPrimitive }?.asString ?: "Tool call"
            val options = params.getAsJsonArray("options")?.map {
                val o = it.asJsonObject
                PermissionOption(o.get("optionId").asString, o.get("name").asString, o.get("kind")?.asString ?: "")
            } ?: emptyList()
            val chosen = listener?.requestPermission(title, options)?.get()
            return JsonObject().apply {
                add("outcome", JsonObject().apply {
                    if (chosen != null) {
                        addProperty("outcome", "selected")
                        addProperty("optionId", chosen)
                    } else {
                        addProperty("outcome", "cancelled")
                    }
                })
            }
        }
    }

    override fun dispose() = reset()

    companion object {
        fun getInstance(project: Project): AcpSessionService = project.service()
    }
}
