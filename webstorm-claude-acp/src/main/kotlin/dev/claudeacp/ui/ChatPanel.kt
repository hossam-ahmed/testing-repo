package dev.claudeacp.ui

import com.google.gson.JsonObject
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import dev.claudeacp.acp.AcpSessionService
import dev.claudeacp.acp.ChatListener
import dev.claudeacp.acp.PermissionOption
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.util.concurrent.CompletableFuture
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel

class ChatPanel(private val project: Project) : JPanel(BorderLayout()), ChatListener {

    private val service = AcpSessionService.getInstance(project)
    private val transcript = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        border = JBUI.Borders.empty(6)
    }
    private val input = JBTextArea(3, 40).apply {
        lineWrap = true
        wrapStyleWord = true
    }
    private val sendButton = JButton("Send")
    private val stopButton = JButton("Stop").apply { isEnabled = false }
    private val newChatButton = JButton("New chat")
    private val status = JLabel(" ")

    init {
        val bottom = JPanel(BorderLayout(0, 4)).apply {
            border = JBUI.Borders.empty(6)
            add(status, BorderLayout.NORTH)
            add(JBScrollPane(input), BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                add(newChatButton)
                add(stopButton)
                add(sendButton)
            }, BorderLayout.SOUTH)
        }
        add(JBScrollPane(transcript), BorderLayout.CENTER)
        add(bottom, BorderLayout.SOUTH)

        sendButton.addActionListener { send() }
        stopButton.addActionListener { service.cancel() }
        newChatButton.addActionListener {
            service.reset()
            transcript.text = ""
            setBusy(false)
            status.text = "New chat — the agent starts with your next message"
        }
        // Enter sends, Shift+Enter inserts a newline.
        input.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER && !e.isShiftDown) {
                    e.consume()
                    send()
                }
            }
        })
        service.listener = this
    }

    private fun send() {
        val text = input.text.trim()
        if (text.isEmpty() || !sendButton.isEnabled) return
        input.text = ""
        append("\n› $text\n\n")
        setBusy(true)
        service.sendPrompt(text)
    }

    private fun setBusy(busy: Boolean) {
        sendButton.isEnabled = !busy
        stopButton.isEnabled = busy
    }

    private fun append(text: String) {
        transcript.append(text)
        transcript.caretPosition = transcript.document.length
    }

    private fun ui(block: () -> Unit) = ApplicationManager.getApplication().invokeLater(block)

    // --- ChatListener ---

    override fun onSessionUpdate(update: JsonObject) = ui {
        when (update.get("sessionUpdate")?.asString) {
            "agent_message_chunk" -> append(textOf(update))
            "agent_thought_chunk" -> Unit // hidden; surfaced as status below
            "tool_call" -> append("\n⚙ ${update.get("title")?.asString ?: "tool"}\n")
            "tool_call_update" -> {
                val st = update.get("status")?.asString
                if (st == "failed") append("  ✗ ${update.get("title")?.asString ?: "tool call"} failed\n")
            }
            "plan" -> {
                val entries = update.getAsJsonArray("entries")
                if (entries != null) {
                    append("\nPlan:\n")
                    entries.forEach {
                        val e = it.asJsonObject
                        val mark = if (e.get("status")?.asString == "completed") "☑" else "☐"
                        append("  $mark ${e.get("content")?.asString}\n")
                    }
                }
            }
        }
        if (update.get("sessionUpdate")?.asString == "agent_thought_chunk") status.text = "Thinking…"
    }

    private fun textOf(update: JsonObject): String =
        update.getAsJsonObject("content")?.takeIf { it.get("type")?.asString == "text" }?.get("text")?.asString ?: ""

    override fun onTurnFinished(stopReason: String?, error: String?) = ui {
        setBusy(false)
        if (error != null) append("\n[error] $error\n")
        else if (stopReason == "cancelled") append("\n[stopped]\n")
        status.text = " "
    }

    override fun onStatus(text: String) = ui { status.text = text }

    override fun onDraft(text: String) = ui {
        input.text = text
        input.requestFocusInWindow()
    }

    override fun requestPermission(toolTitle: String, options: List<PermissionOption>): CompletableFuture<String?> {
        val result = CompletableFuture<String?>()
        ui {
            if (options.isEmpty()) {
                result.complete(null)
            } else {
                val idx = Messages.showDialog(
                    project,
                    "Claude wants to run:\n\n$toolTitle",
                    "Claude Code Permission",
                    options.map { it.name }.toTypedArray(),
                    0,
                    Messages.getQuestionIcon(),
                )
                result.complete(options.getOrNull(idx)?.id)
            }
        }
        return result
    }
}
