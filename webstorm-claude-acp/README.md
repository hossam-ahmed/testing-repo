# Claude Code (ACP) for WebStorm

A WebStorm / JetBrains IDE plugin that talks to Claude Code over the
[Agent Client Protocol](https://agentclientprotocol.com) (ACP). It launches the
`claude-agent-acp` adapter (`@agentclientprotocol/claude-agent-acp`) as a subprocess and speaks
newline-delimited JSON-RPC over its stdio.

**Auth:** the adapter reuses your Claude Code login, so a Claude Pro/Max subscription works with no API key.
Run `claude` once in a terminal and sign in with your Claude account.

## What it does
- **Claude Code** tool window (right side): streaming chat, plan display, Stop, New chat.
- ACP client capabilities: `fs/read_text_file` / `fs/write_text_file` go through the IDE, so Claude sees
  unsaved editor buffers and its edits are undoable. Writes are restricted to the project directory.
- `session/request_permission` shows a dialog in the IDE.
- Editor context action **Ask Claude About Selection** (`Ctrl+Alt+K`).
- Settings → Tools → Claude Code (ACP): the agent command (default `npx -y @agentclientprotocol/claude-agent-acp`).

## Requirements
- WebStorm 2025.1+ (build 251+), Node.js on the IDE's PATH, Claude Code logged in.

## Build / run
```bash
./gradlew runIde        # sandbox WebStorm with the plugin
./gradlew buildPlugin   # ZIP in build/distributions/ -> Settings > Plugins > Install from disk
```

## Layout
- `acp/AcpClient.kt` – JSON-RPC transport (no IDE UI dependencies).
- `acp/AcpSessionService.kt` – per-project agent process + session lifecycle, ACP method handling.
- `acp/IdeFileAccess.kt` – `fs/*` via IDE documents.
- `ui/ChatPanel.kt` – tool window UI.

## Not yet implemented
Terminal capability (`terminal/*`), image/resource prompt blocks, diff rendering of tool calls, session resume,
markdown rendering in the transcript.
