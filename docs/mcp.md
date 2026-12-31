# Agents and tools (MCP)

Claude can open sessions for you, one per task, and wait for their results. A tool outside the grid, such as a pipeline or a dashboard, can do the same. Both use an MCP server that is built into the plugin.

You do not need this for the [task board](task-board.md), which starts agents only for tasks you have approved.

## Switch it on

Switch on **Let Agents Control the Grid**: the robot button in the title bar of the tool window, green while it is on, or the ⋮ menu. It belongs to the project and is off by default. Sessions that are already open get the tools after a reload. Switching it off takes effect at once.

Then ask Claude in any pane, for example: "Work through TASKS.md with claude-grid, one session per task, and tick off what is done."

## Tools

| Tool | Purpose |
| --- | --- |
| `create_session` | Open a pane that works on a prompt right away (`title`, `prompt`, optional `model`, `permissionMode` and `parallel`) |
| `wait_for_sessions` | Wait until a session is finished, needs input, failed or was closed; returns its report |
| `watch_sessions` | For dashboards: wait for any change since a `revision`, then return all sessions |
| `list_sessions`, `get_session` | Current status, report and Claude's last message; `list_sessions` also returns `parallel` with the `limit`, the `active` sessions and the `free` slots |
| `send_message` | Follow-up prompt for an idle session |
| `list_closed_sessions` | Find closed sessions, optionally by words in their name or report (`query`, `limit`) |
| `reopen_session` | Resume a closed session's conversation and give it a new prompt (`id`, `prompt`, optional `parallel`) |
| `close_session` | Close a session |

## Rules

A session started this way reports `done`, `blocked` or `failed` with a summary, and with the address of its pull request if there is one (`pullRequest`). If it is done, its pane moves to the dock for you to review; otherwise it stays open.

- One task at a time by default: a second session is refused while one is still working or waiting for input, because they share the working copy.
- With `parallel: true` a session starts next to active ones, up to the limit in the ⋮ menu under **Sessions Agents Can Run at Once** (1 to 8, 3 by default, 1 rules out parallel work). It is the same limit as at the top of the [task board](task-board.md). Only you can change it, and that takes effect at once. Follow-up prompts count towards it too, sessions you open yourself do not. Parallel sessions still edit the same files, so use it for tasks that do not overlap.
- Claude asks you before it creates, reopens, messages or closes a session, unless you allow it for good. Reading the status and the closed list needs no confirmation.
- A caller can only message or close sessions that were started through the API, never your own open ones. Sessions started this way cannot start others, and `bypassPermissions` is not available.
- Any closed session of the project can be reopened, including your own. From then on it counts as started by the caller: it reports to the caller, which can message and close it. Reopening is refused if Claude has deleted the conversation in the meantime.

## Status

| Status | Meaning |
| --- | --- |
| `starting` | Claude is starting; for more than a minute: it probably shows its trust or login dialog |
| `working` | Claude is working, or waits for its background tasks |
| `needs_input` | A permission prompt or question is waiting in the pane |
| `idle` | The turn is over; see `report` and `lastMessage` |
| `error` | The turn ended with an API error, see `statusDetail` (e.g. `rate_limit`) |
| `exited`, `closed`, `dormant` | Claude quit; the session was closed; it has not been started since the IDE restarted |

## Connect an external tool

Run **Connect External Tool to Claude Grid…** (in the ⋮ menu of the tool window, or via Find Action). It switches agent control on and copies an MCP configuration for any MCP client. **Disconnect External Tool** in the same menu makes the token invalid. The configuration contains an access token, so do not commit it. The server listens on localhost only and works while the project is open in the IDE.

A script does not need an MCP library, since every request stands on its own. The action also names a file with the current `url` and `token`; read it at every start, because the IDE's port can change.

```python
import json, urllib.request

access = json.load(open(ACCESS_FILE))

def grid(tool, **arguments):
    body = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool, "arguments": arguments}}
    request = urllib.request.Request(access["url"], json.dumps(body).encode(), {"Authorization": "Bearer " + access["token"]})
    result = json.load(urllib.request.urlopen(request))["result"]
    if result["isError"]:
        raise RuntimeError(result["content"][0]["text"])
    return result["structuredContent"]

session = grid("create_session", title="Fix jump", prompt="...")
print(grid("wait_for_sessions", ids=[session["id"]])["sessions"][0])
```
