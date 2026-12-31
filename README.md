# Grid for Claude Code

**[Get it on the JetBrains Marketplace](https://plugins.jetbrains.com/plugin/36256-grid-for-claude-code)**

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
- A task board beside the panes, if you want it (see [below](#task-board)): write down ideas, approve them, and agents work on them in the panes and show you the result as slides, with pictures and sounds before and after.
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
| Show / Hide Task Board | `Ctrl+Alt+Shift+B` |

## Task board

A switch in the title bar of the tool window chooses what it shows: **Grid** (only the panes), **Both** (the board to the right of the panes; drag the line between them to change its width) or **Board** (only the board). A narrow window has room for one of them, and its title bar leaves out the buttons that every pane has as well.

The board is off in a project until you choose **Both** or **Board** for the first time. **Grid** only hides it: agents go on working, and you are still told when something waits. To switch it off completely, take the check mark off "Task Board" in the ⋮ menu.

The board needs no other switch. "Let Agents Control the Grid" is only about Claude sessions and external tools starting sessions by themselves; it can stay off. The board only starts agents for tasks you have approved, up to the number at the top of the board: − and + beside it change how many may work at the same time, from 1 to 8. Lowering it stops nobody who is at work. It is the same limit as in the ⋮ menu under "Sessions Agents Can Run at Once".

A task goes through these steps, each with its next step as a button:

1. **Ideas**: what you have written down. Nothing happens to it before you approve it. A dashed amber circle and an amber "Approve" show that this is still to be done, and while auto mode is on, the heading says that it does not start these.
2. **Approved**: a solid circle, blue with its place in the order. "Start" gives it to an agent in a new pane, with its text, the note of its category and how to work and report. Tasks you have sent back wait here as well, at the top. The others are [in the order in which they are to start](#the-order-of-the-tasks).
3. **Working**: a click on the task brings its pane to the front. "Stop" ends the agent; its files stay as they are.
4. **Waits for you**: the agent is done, has a question or is stuck. Questions are answered on the board, with a choice or in your own words, or in the pane if you prefer. What Claude wants to be allowed to do is decided in its pane. Accept the result, or send it back with what is missing. That starts nothing yet.
5. **Sent back**: the task is among the approved ones again, with your message, and so is a stuck one you have answered. Its pane waits in the dock. "Start" sends the message, the pane comes back and the same session goes on. "Take back" puts your text into its field again.

With **Auto mode**, the switch at the top of the board, approved tasks start by themselves as soon as an agent is free, in [their order](#the-order-of-the-tasks) and up to the same limit. What you have sent back goes on first, in the order in which you sent it. It is off until you switch it on, per project. After a restart of the IDE, or a crash, it goes on by itself: the tool window opens if there is something to do, and agents that were interrupted go on in their old session. Without auto mode they wait for you as stuck tasks. The agents share the files of the project, so set the limit to 1 if they should work one after the other. Each approval starts one agent: a task that you stop or put back waits until you start it yourself. It then has a red pause sign instead of its number, and says why, and the others go past it. If a task cannot be started or an error stops an agent, for example a usage limit, auto mode switches itself off and the board says why.

**If you are away in auto mode**, a question does not hold up the other tasks. After two minutes without an answer, the agent takes the choice it recommends if that is easy to undo, and says so in its report. Otherwise it stops, its task is set aside under "Waits for you", and the next one begins. You can still answer there: your answer goes to the same agent as soon as one may work, before anything new starts. What Claude wants to be allowed is turned down after the same time. As long as you are typing an answer, or have chosen to answer in the pane, nothing is set aside.

All agents work in the same folder, unless each task gets [a pull request of its own](#what-happens-when-you-accept). An agent that stops names the files it has changed but not committed, and the next ones are told to leave them alone.

An accepted task moves to the archive and its pane is closed, at once or after its agent has [done the rest](#what-happens-when-you-accept). While the board is not in sight, a notification tells you when something waits, and the icon of the tool window and the switch have a mark.

| Key | On the board |
| --- | --- |
| `Up` / `Down` | Choose a task |
| `Enter` | Do its next step: approve, start, answer, accept |
| `Alt+Up` / `Alt+Down` | Move an approved task |
| `Escape` | Go back to the pane you came from |

Rest the pointer on a symbol to read what it means. The list of categories beside a new idea has an entry to add one, and a cross to remove one together with its tasks. The lines next to the cross open a note: what every agent should know that works on a task of this category, for example where its files are.

A finished task can have buttons of your own next to "Send back": "+ Button" asks for a name and a prompt, for example "Submit" and `/submit`. The button then opens a field for anything you want to add, and sends both to the agent that worked on the task. Your buttons belong to the project but are kept on your computer only; the board never takes them from a file in the repository.

Paste a screenshot with `Cmd+V` (`Ctrl+V` on Windows and Linux) into a new idea, an edit, a message to an agent or an answer. As in Claude Code, `[Image #1]` stands for it where the cursor was, so you can say which picture you mean: "the button in [Image #1] is cut off". The picture itself appears below the text with the same number; a click enlarges it, and the cross removes it together with what stands for it. The agent is told to look at it, and which number it has. In later messages about the same task the numbers go on. An idea needs a few words as well, since they are its title. The pictures are files in `.claude-grid/pictures/`, beside the task list, and the text names them. A picture is deleted when no task, message or draft has it any more; what is in the archive stays.

Type `/` in any text field of the board to choose from the skills and commands Claude Code has in this project: those in `.claude/skills` and `.claude/commands`, from the project directory up to the root of the repository, and your own in `~/.claude`. After them come those of the plugins that are installed and switched on for this project, by their full name such as `/my-plugin:setup`, and those of your claude.ai account (`/anthropic-skills:pdf`). The ones it knows are highlighted. Skills of directories below the project and of plugins you have switched on at claude.ai are not suggested, but you can type them. Web addresses in tasks and reports open in your browser.

### What happens when you accept

**When you accept**, at the top of the board, says for the whole project what comes after Accept:

| Choice | While an agent works | When you accept |
| --- | --- | --- |
| **Only archive it** | It leaves its changes as the project's own rules say, for example its `CLAUDE.md` | The task goes to the archive, nothing else happens |
| **Commit the changes** | It leaves its changes uncommitted | Its agent commits them |
| **Merge its pull request** | It works in a git worktree of its own (`.claude/worktrees/`), on its own branch, and opens a pull request | Its agent merges that, removes branch and worktree, and updates your folder if that is possible without touching open changes |
| **Your own prompt…** | As with "Only archive it" | Its agent gets your prompt, for example `/submit` |

"Only archive it" is what you get until you choose something else. The agent that has worked on the task does the rest, in the same conversation. The task stays on the board until that is reported as done. If something is in the way, such as a conflict or a failing check, the task waits for you again; "Archive it anyway" takes it off the board without the rest. If all agents are busy, an accepted task waits like one you have sent back, with its pane in the dock.

What a task says itself counts more: "commit this directly on main" needs no pull request. The same is true for the instructions of the project, which is the place for how branches are named and how pull requests are merged. With pull requests, a task that builds on another one waits until you have accepted that, because only then its changes are there.

A task whose agent has opened a pull request links to it, whether this choice, the project's instructions or the task asked for one: click the symbol in its row, open or not, or the link in the open task and at the top of its slides. It opens in your browser. The link is there from the first report on, also while the task is sent back or worked on again, and the task list and the archive have the address as well.

The choice belongs to the project but is kept on your computer only, and the board never takes it from a file in the repository. A task no agent on this computer has worked on only goes to the archive.

### The order of the tasks

You decide what is important, and Claude finds out what depends on what.

- **Your order**: a task you approve goes to the end. Drag it to where you want it, or move it with `Alt+Up` and `Alt+Down`. The number in its circle is its place.
- **"After #20"**: the task builds on another one, or that one decides something both of them change. The other task moves in front of it, and auto mode waits until it is reported as done. It does not wait for you to accept it, except [with pull requests](#what-happens-when-you-accept). If the other one gets stuck or you send it back, the task waits, and those that do not need it go ahead.
- **"Not together with #18"**: both change the same part of the same files, so auto mode does not let two agents work on them at the same time.
- **You know better**: the cross removes such a link, and so does dragging a task in front of the one it needs. Claude does not find it again unless one of the two texts changes. "Start" always works, whatever a task waits for.

Claude looks for links shortly after you have approved a task, if there are other open ones to compare it with. That is a short run without a pane, with the model Sonnet, that only reads the project; it does not count as an agent, but it uses a little of your Claude limit. Auto mode waits for it, 3 minutes at most. If it fails, the board says "Order not checked", and your order counts. To do without it, take the check mark off "Find Tasks That Depend on Each Other" in the ⋮ menu.

The order and the links are kept on your computer only, like your approvals. The task list stays as it is.

### Slides: see and hear what you accept

If there is something to see or hear, the agent adds slides to its report: pictures, sketches, films and sounds, also from before the change. The open task shows them as a row of tiles. A click on one, or "Show the slides", opens them over the whole tool window, with "Send back" and "Accept" below.

- Two pictures of the same shape lie on top of each other: drag the line between them to compare before and now. Others stand side by side.
- Sounds have a player each, one for before and one for now. Only one plays at a time.

| Key | On the slides |
| --- | --- |
| `Left` / `Right`, `Page Up` / `Page Down` | The slide before or after |
| `Space` | Play or stop the first sound |
| `Escape` | Back to the board |

What a report has to show is different in every project, so you can write it down: **How Agents Report…** in the ⋮ menu opens `.claude-grid/report.md`, and makes it with a text to start from if it is not there yet. Every agent of the board gets this file with its task, and where it differs from what Claude Grid says about reports, the file counts. Good things to put there are what you want to see first, how to take a screenshot or record a sound in this project, and what an agent cannot judge itself.

Pictures can be PNG, JPEG, WebP, GIF and SVG, sounds WAV, MP3, Ogg, Opus and FLAC, films WebM. The IDE's browser cannot play MP4 and AAC. Claude Grid shows copies of the files, which it keeps outside of the project, on your computer only, and deletes by itself some time after you have accepted the task or sent it back.

### The task list

The tasks are a Markdown file in the project, `.claude-grid/TASKS.md`, with the archive `ARCHIVE.md` beside it. You can edit it by hand at any time, also while the board is open:

```markdown
## Garden

> Notes for the agents: the beds are numbered from the gate.

- [ ] An idea
  More about it, in as many lines as you like.
- [!] An approved task <!-- 12 ok=31bca23b -->
```

`~` is a task somebody works on, `?` one that is done and waits for you, `-` one that is stuck. The comment holds the number and stands for the text that was approved: if the text changes, the task is an idea again.

An approval only counts on the computer where you gave it. A task that is approved in the file alone, because it came with a `git pull` for example, waits for your approval, so a repository cannot start an agent.

`.claude-grid/board.json` is optional:

```json
{
  "tasks": "docs/tasks.md",
  "instructions": "docs/for-agents.md",
  "report": "docs/reports.md",
  "colours": { "dark": { "accent": "#aa3377" }, "light": { "accent": "#aa3377" } }
}
```

`instructions` is a Markdown file that every agent gets with its task (`.claude-grid/instructions.md` if nothing else is said), and `report` the one about [its report](#slides-see-and-hear-what-you-accept) (`.claude-grid/report.md`). All three files have to be in the project. The colours are `panel`, `ground`, `line`, `text`, `quiet`, `accent`, `on-accent`, `link`, `good`, `bad`, `idea` (what is not approved yet) and `hover`; the others come from the theme, and text that could not be read is corrected.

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

A session started this way reports `done`, `blocked` or `failed` with a summary, and with the address of its pull request if there is one (`pullRequest`). If it is done, its pane moves to the dock for you to review; otherwise it stays open. The rules:

- One task at a time by default: a second session is refused while one is still working or waiting for input, because they share the working copy.
- With `parallel: true` a session starts next to active ones, up to the limit in the ⋮ menu under "Sessions Agents Can Run at Once" (1 to 8, 3 by default, 1 rules out parallel work), which the task board shows at its top as well. It can be set while "Let Agents Control the Grid" or the task board is on, and sessions you open yourself do not count. Only you can change the limit, which takes effect at once; follow-up prompts count towards it too. Parallel sessions still edit the same files, so use it for tasks that do not overlap.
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
2. Commit, push, and publish a GitHub release (tag `vX.Y.Z`). Its text is the full changelog: the change notes of every version since the last published one.
3. The `Release` workflow signs the plugin, uploads it to the Marketplace, and attaches the signed zip to the release. It needs the repository secrets `CERTIFICATE_CHAIN`, `PRIVATE_KEY`, `PRIVATE_KEY_PASSWORD`, and `PUBLISH_TOKEN`.

## License

[MIT](LICENSE)

Community plugin, not affiliated with or endorsed by Anthropic. Claude is a trademark of Anthropic.
