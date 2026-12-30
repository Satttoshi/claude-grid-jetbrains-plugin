---
paths:
  - "src/main/kotlin/dev/claudegrid/api/**"
  - "src/test/kotlin/dev/claudegrid/api/**"
  - "src/main/kotlin/dev/claudegrid/session/ClaudeSessionManager.kt"
---

# Grid API (package `api/`)

An MCP server in the plugin lets agents and external tools start sessions and follow their status. **Controllers** (a normal pane or a connected external tool) start **workers** (`ClaudeSession.owner != null`); workers only get `report_result` and `get_task`.

- **Switch**: `ClaudeSessionManager.agentControl` (persisted per project, off by default, `ClaudeGrid.ToggleAgentControl` in the toolbar and the ⋮ menu). While it is off, panes start without `--mcp-config` and `GridApi.checkAllowed` refuses every controller, so switching it off works at once; a running worker may still report. The status hooks are always active.
- **`GridHttpHandler`**: endpoint on the IDE's built-in web server, `/api/claude-grid/mcp` (stateless JSON-RPC, `McpServer`) and `/api/claude-grid/hook`. The bearer token tells project and caller: `GridApiAccess` issues one per pane launch (env `CLAUDE_GRID_TOKEN`, next to `CLAUDE_GRID_API`), the external one exists only after `ClaudeGrid.ConnectExternalTool`, in `<system dir>/claude-grid/external/<project>.json`.
- **`ApiFiles`**: what each launch passes to claude: `mcp.json` (`--mcp-config`, skipped if a `managed-mcp.json` is deployed) plus status hooks and pre-approved read-only tools in `hook-settings.json`. `--mcp-config` takes any number of values, so another option must follow it. Only use hook events that old Claude Code versions know; unknown ones make claude show a warning at every start.
- **`GridApi`**: the tools, their descriptions and the server instructions (the context agents get; keep each below 2048 characters, older versions cut there). Waiting calls are completed from `ClaudeGridListener` events, so every status change has to publish one. Claude Code moves long calls to the background and wakes Claude with the result.
- **`HookEvents`**: maps hooks to `SessionStatus`. The title glyph is only a fallback: it is idle during permission prompts and in the moment before a first prompt is accepted. An interrupted turn has no hook (the `Interrupt` event is too new) and is detected by the title. A worker that ends its turn without a report is reminded once by the `Stop` hook.
- One worker is active at a time, since workers share the working copy, unless the caller passes `parallel: true` to `create_session`. `ClaudeSessionManager.maxParallel` (persisted per project, `ClaudeGrid.ParallelLimit` in the ⋮ menu, greyed out while agent control and the board are off, default 3) caps the active workers, not the sessions the user opens, and its wording has to say so; only the user changes it, and `send_message` respects it as well. It is read on every call and shown as `parallel` in `list_sessions` / `watch_sessions`; never put the number into tool descriptions or instructions, which a running claude does not fetch again. Do not mention the flag in the refusal, or agents use it to get past every one.
- A worker that reported `done` is minimized unless the user is in its pane; changes made through the API must not take the focus (`focusNext = false`). The done mark stays the user's.
- The first prompt goes through `<pane id>.prompt` and `"$(cat ...)"`; shells that cannot do that make the worker call `get_task`.
- `reopen_session` (`ClaudeSessionManager.reopenAsWorker`) resumes any closed session, also the user's, with a new prompt and makes it a worker of the caller. The prompt replaces the content of `<pane id>.prompt` and goes with `--resume` only for that launch (`newPrompt`); a later reload or restart must not send it again. It is refused when the conversation is unknown, open in another pane or deleted by Claude. `list_closed_sessions` finds the ids.
