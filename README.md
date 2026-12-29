# Grid for Claude Code

A JetBrains IDE plugin that shows several [Claude Code](https://docs.claude.com/en/docs/claude-code) terminal sessions side by side, tiled in columns, rows, or a grid, in a "Claude Grid" sidebar tool window.

## Features

- Automatic tiling: 1 session fills the view, 2 to 3 sit in columns, 4 or more form a grid. Layout can be switched between Columns, Rows, and Grid without restarting sessions.
- Resizable panes, maximize/restore of a single pane, focus next/previous pane.
- Reorder panes by dragging a pane's header onto another pane, or move the focused pane with the keyboard. The order is kept across restarts.
- Sessions are named after Claude's conversation title automatically; double-click a pane's name to rename it.
- Per-project persistence: sessions, layout, and splitter proportions are restored after an IDE restart, and each pane resumes its own Claude conversation.
- Minimize sessions to a dock below the grid: they keep running and come back instantly (no resume). A chip shows a spinner while Claude works and a dot once it finished.
- Mark a session as done (check button in the pane header, or the dock chip's context menu) to see at a glance which sessions are resolved. The mark is kept across restarts, reloads and close/reopen.
- Star a session as a favorite (star button in the pane header, or the dock chip's context menu) to make it stand out: the pane gets a highlighted header and border, and the star shows on the pane, its dock chip and its entry in the closed lists, and is kept like the done mark.
- Let Claude or your own tools start sessions and follow their status through an MCP server, if you switch it on (see [below](#let-agents-and-tools-run-sessions-mcp)).
- A task board beside the panes, if you switch it on (see [below](#task-board)). Preview: its tasks are still invented.
- Reopen recently closed sessions, or resume any conversation through Claude's own picker.

## Requirements

- IntelliJ-based IDE, build 262 (2026.2) or newer, with the bundled Terminal plugin.
- The `claude` CLI on your `PATH`.
- JDK 25 and Node.js for building (both provisioned automatically by Gradle).

## Install

From the JetBrains Marketplace: Settings → Plugins → Marketplace → search "Grid for Claude Code".

From a zip (a GitHub release, or your own build):

1. `./gradlew buildPlugin`
2. In the IDE: Settings → Plugins → ⚙ → Install Plugin from Disk → `build/distributions/claude-grid-*.zip`

By default the build downloads IntelliJ IDEA `platformVersion`. To build against a locally installed IDE instead, set `platformLocalPath=/path/to/IDE.app` in `~/.gradle/gradle.properties`.

## Usage

Open the grid via Tools → Open Claude Grid or the "Claude Grid" tool window on the right.

| Action | Shortcut |
| --- | --- |
| Open Claude Grid | `Ctrl+Alt+Shift+C` |
| New Claude Session | `Ctrl+Alt+Shift+N` |
| Maximize / Restore Pane | `Ctrl+Alt+Shift+M` |
| Minimize Session | `Ctrl+Alt+Shift+H` |
| Mark Session as Done / Not Done | `Ctrl+Alt+Shift+D` |
| Add Session to / Remove from Favorites | `Ctrl+Alt+Shift+F` |
| Focus Next / Previous Pane | `Ctrl+Alt+Shift+]` / `Ctrl+Alt+Shift+[` |
| Move Pane Forward / Backward | `Ctrl+Alt+Shift+.` / `Ctrl+Alt+Shift+,` |
| Reopen Closed Session | `Ctrl+Alt+Shift+T` |
| Show / Hide Task Board (if it is switched on) | `Ctrl+Alt+Shift+B` |

## Task board

Switch on "Task Board" in the ⋮ menu of the tool window. The setting belongs to the project and is off by default. A switch in the title bar of the tool window then chooses what it shows: **Grid** (only the panes), **Both** (the board to the right of the panes; drag the line between them to change its width) or **Board** (only the board). A narrow window has room for one of them, and its title bar leaves out the buttons that every pane has as well.

The board needs no other switch. "Let Agents Control the Grid" is only about Claude sessions and external tools starting sessions by themselves; it can stay off. The board only starts agents for tasks you have approved, up to the limit in the ⋮ menu under "Sessions Agents Can Run at Once".

This is a preview of how it looks and feels: the tasks are invented, no agent is started and nothing is saved except what you have typed, which task is open and your own buttons.

| Key | On the board |
| --- | --- |
| `Up` / `Down` | Choose a task |
| `Enter` | Do its next step: approve, start, answer, accept |
| `Escape` | Go back to the pane you came from |

Rest the pointer on a symbol to read what it means. The list of categories beside a new idea has an entry to add one, and a cross to remove one together with its tasks.

A finished task can have buttons of your own next to "Send back": "+ Button" asks for a name and a prompt, for example "Submit" and `/submit`. The button then opens a field for anything you want to add, and sends both to the agent that worked on the task. Your buttons belong to the project but are kept on your computer only; the board never takes them from a file in the repository.

Type `/` in any text field of the board to choose from the skills and commands Claude Code has in this project: those in `.claude/skills` and `.claude/commands`, from the project directory up to the root of the repository, and your own in `~/.claude`. The ones it knows are highlighted. Skills of plugins and of directories below the project are not suggested, but you can type them. Web addresses in tasks and reports open in your browser.

The board needs the IDE's built-in browser (JCEF). Without it the grid works as before, and the board says why it is not there.

## Let agents and tools run sessions (MCP)

Switch on "Let Agents Control the Grid": the robot button in the tool window's toolbar, green while it is on, or the ⋮ menu. The setting belongs to the project and is off by default. Sessions that are already open get the tools after a reload; switching it off takes effect at once.

Every session in the grid then gets the `claude-grid` MCP server, so Claude can open sessions for you: "Work through TASKS.md with claude-grid, one session per task, and tick off what is done." A tool outside the grid, such as a pipeline or a dashboard, can use the same server.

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

A session started this way reports `done`, `blocked` or `failed` with a summary. If it is done, its pane moves to the dock for you to review; otherwise it stays open. The rules:

- One task at a time by default: a second session is refused while one is still working or waiting for input, because they share the working copy.
- With `parallel: true` a session starts next to active ones, up to the limit in the ⋮ menu under "Sessions Agents Can Run at Once" (1 to 8, 3 by default, 1 rules out parallel work). It can be set while "Let Agents Control the Grid" or the task board is on, and sessions you open yourself do not count. Only you can change the limit, which takes effect at once; follow-up prompts count towards it too. Parallel sessions still edit the same files, so use it for tasks that do not overlap.
- Claude asks you before it creates, reopens, messages or closes a session, unless you allow it for good. Reading the status and the closed list needs no confirmation.
- A caller can only message or close sessions that were started through the API, never your own open ones. Sessions started this way cannot start others, and `bypassPermissions` is not available.
- Any closed session of the project can be reopened, including your own. From then on it counts as started by the caller: it reports to the caller, which can message and close it. Reopening is refused if Claude has deleted the conversation in the meantime.

### Status

| Status | Meaning |
| --- | --- |
| `starting` | Claude is starting; for more than a minute: it probably shows its trust or login dialog |
| `working` | Claude is working, or waits for its background tasks |
| `needs_input` | A permission prompt or question is waiting in the pane |
| `idle` | The turn is over; see `report` and `lastMessage` |
| `error` | The turn ended with an API error, see `statusDetail` (e.g. `rate_limit`) |
| `exited`, `closed`, `dormant` | Claude quit; the session was closed; it has not been started since the IDE restarted |

### Connect an external tool

Run "Connect External Tool to Claude Grid…" (in the ⋮ menu of the tool window, or via Find Action). It switches agent control on and copies an MCP configuration for any MCP client. "Disconnect External Tool" in the same menu makes the token invalid. The configuration contains an access token, so do not commit it. The server listens on localhost only and works while the project is open in the IDE.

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

## Development

```bash
./gradlew runIde         # sandbox IDE with the plugin
./gradlew verifyPlugin   # compatibility check
```

## Releasing

1. Bump `pluginVersion` in `gradle.properties` and add change notes in `build.gradle.kts`.
2. Commit, push, and publish a GitHub release (tag `vX.Y.Z`).
3. The `Release` workflow signs the plugin, uploads it to the Marketplace, and attaches the signed zip to the release. It needs the repository secrets `CERTIFICATE_CHAIN`, `PRIVATE_KEY`, `PRIVATE_KEY_PASSWORD`, and `PUBLISH_TOKEN`.

## License

[MIT](LICENSE)

Community plugin, not affiliated with or endorsed by Anthropic. Claude is a trademark of Anthropic.
