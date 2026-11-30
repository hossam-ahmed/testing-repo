package dev.claudeacp

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel

@Service(Service.Level.APP)
@State(name = "ClaudeAcpSettings", storages = [Storage("claudeAcp.xml")])
class AcpSettings : PersistentStateComponent<AcpSettings.State> {
    data class State(
        var agentCommand: String = DEFAULT_COMMAND,
    )

    private var state = State()
    override fun getState() = state
    override fun loadState(state: State) {
        this.state = state
    }

    companion object {
        const val DEFAULT_COMMAND = "npx -y @agentclientprotocol/claude-agent-acp"
        fun getInstance(): AcpSettings = service()
    }
}

class AcpConfigurable : BoundConfigurable("Claude Code (ACP)") {
    override fun createPanel(): DialogPanel {
        val state = AcpSettings.getInstance().state
        return panel {
            row("Agent command:") {
                textField()
                    .columns(48)
                    .bindText(state::agentCommand)
                    .comment(
                        "Command that starts an ACP agent on stdio. Uses your existing Claude login " +
                            "(run <code>claude</code> once in a terminal and sign in with your Pro/Max account). " +
                            "Changes apply to the next chat session."
                    )
            }
        }
    }
}
