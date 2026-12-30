# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Claude Grid is an IntelliJ Platform plugin (Kotlin) that hosts several `claude` CLI sessions side by side in a "Claude Grid" sidebar tool window, using the IDE's own terminal widget.

## Commands

```bash
./gradlew buildPlugin    # build; zip lands in build/distributions/claude-grid-*.zip
./gradlew runIde         # launch a sandbox IDE with the plugin installed
./gradlew verifyPlugin   # compatibility check against the target IDE
```

```bash
./gradlew test                                   # all tests (src/test/kotlin)
./gradlew test --tests 'dev.claudegrid.session.ClaudeTitleTest'
```

The page of the board (`board/`) is built by Gradle, which downloads Node itself (`nodeVersion`). To work on the page alone, in a normal browser with invented tasks:

```bash
cd board && npm ci && npm run dev    # ?look=light, ?quiet (nothing happens by itself), ?empty, ?rare (what is seldom there), ?auto (auto mode is on)
```

Tests: plain JUnit 4 for pure functions (`ClaudeTitleTest`), `BasePlatformTestCase` (`TestFrameworkType.Platform`) where the IDE is needed (`ConversationTrackerTest`). Tests never start a real terminal: `ClaudeSessionManager.terminalFactory` can be swapped for `FakeTerminal` (src/test), which records commands and fires title changes / termination.

Working rule: after every change run `./gradlew buildPlugin test`, then ask the user to test via `./gradlew runIde`.

## Commits

Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/): `<type>(<optional scope>): <description>`, with the description in the imperative mood and lower case, e.g. `fix(session): stop claude gracefully before reload`. Common types: `feat`, `fix`, `docs`, `test`, `refactor`, `build`, `ci`, `chore`. Mark breaking changes with `!` after the type/scope or a `BREAKING CHANGE:` footer.

## Versions

The version is `pluginVersion` in `gradle.properties` (`major.minor.patch`). What has changed since the last `chore(release)` commit decides which part goes up:

- **Patch** (1.2.0 → 1.2.1): only fixes and other small changes, nothing new for the user.
- **Minor** (1.2.1 → 1.3.0): at least one new feature. Fixes in the same release do not count extra.
- **Major** (1.3.0 → 2.0.0): only when the user explicitly asks for it, never by your own judgment, not even for a breaking change.

A bump also adds a section for the new version at the top of `changeNotes` in `build.gradle.kts`, written for users. Both go into one commit of their own, `chore(release): <version>`, after the commits with the changes.

**Nothing is distributed without a changelog.** Versions are often bumped without being published, so a release covers every version since the last *published* one (`gh release list`), not only the newest:

- `changeNotes` needs a section for each of these versions; the Marketplace shows it as "What's New".
- The text of the GitHub release has the same sections, one per version, newest first, as Markdown and with every entry. Do not shorten them to a summary.
- Check both before publishing the GitHub release, since that uploads to the Marketplace at once.

## Build environment

- Target: IntelliJ IDEA 2026.2.3 (build 262), `since-build` 262, no `until-build`.
- The 2026.2 platform is Java 25 bytecode, so the Kotlin toolchain is JDK 25 (auto-provisioned via foojay).
- `platformLocalPath` (optional, machine specific, so it lives in `~/.gradle/gradle.properties`, never in the repo) points at a locally installed IDE; without it the build downloads `platformVersion`. `verifyPlugin` uses the same switch (local IDE vs. `recommended()`).
- Marketplace plugin ID is `io.github.satttoshi.claudegrid` (permanent), display name "Grid for Claude Code". Kotlin packages stay `dev.claudegrid`. Signing and publishing read secrets from env vars; `.github/workflows/release.yml` publishes on a GitHub release.
- Kotlin stdlib is provided by the IDE (`kotlin.stdlib.default.dependency=false`).

## Architecture

Package `dev.claudegrid`:

- **`session/ClaudeSessionManager`**: project service and owner of all sessions (create, close, rename, reopen, restore). It publishes changes on the project-level `ClaudeGridListener.TOPIC` (`structureChanged`, `sessionUpdated`, `focusRequested`); the UI only reacts to these events. Sessions outlive the grid UI and are terminated only when closed explicitly or when the project closes.
- **`session/ClaudeSession`**: one session (UUID pane id, `conversationId`, name, workDir, `autoName`) owning its terminal; disposed via `Disposer`.
- **`session/ConversationTracker`**: learns each pane's current conversation id from a `SessionStart` hook (see below).
- **`ui/GridPanel`**: builds nested `JBSplitter`s from the session list and `LayoutMode`. A rebuild creates new splitters only and **re-parents existing `SessionPane`s**; never recreate or dispose a terminal widget to change layout, because that kills the running `claude` process. Maximize hides other panes without disposing them. Also tracks the focused pane via the AWT focus owner. Reordering: dragging a pane header onto another pane calls `ClaudeSessionManager.move` (plain mouse listeners on the header, no Swing DnD); the order of `sessions` is the grid order and is persisted.
- **`ui/SessionPane`**: header (name, favorite, done, reload, minimize, maximize, close; double-click to rename, drag to reorder) plus the embedded terminal component.
- **`ui/SessionDock`**: strip below the grid with a chip per minimized session (click restores, right-click for Restore/Rename/Close).
- **`ui/ClaudeGridToolWindowFactory`**: the only grid host (its content is `GridWithBoard`, the grid with the board beside it). Only one host may exist at a time since hosts re-parent the same terminal components (the earlier editor-tab host was removed, see commit 7f286aa).
- **`state/ClaudeGridState`**: `SimplePersistentStateComponent` stored in the workspace file: open sessions, recently closed sessions (with grid position, capped at `MAX_CLOSED`), layout, splitter proportions keyed by `"<layout>:<count>:<path>"`, and the claude command. Restore happens lazily when the grid is first opened, not at IDE startup.
- **`actions/ClaudeGridActions.kt`**: all actions, registered in `plugin.xml` (toolbar group `ClaudeGrid.Toolbar`).
- **`board/`**: the task board beside the panes, see below.
- **`compat/TerminalCompat.kt`**: the **only** place that touches the terminal plugin API. Keep all experimental/internal terminal API usage isolated here. `EmbeddedTerminal` is an interface; `ReworkedTerminal` is the real implementation.

### Minimize vs. close

- **Minimized**: the session stays in the manager's list with `minimized = true`; `GridPanel` tiles only `visibleSessions` and keeps the pane (and the running terminal) for when it is restored to its old slot. Focus Next/Previous skips minimized sessions.
- After an IDE restart a minimized session is restored **dormant** (`ClaudeSession.terminal == null`) and only runs `claude --resume` when first restored. Visible sessions always have a terminal.
- The dock chip reflects Claude's title glyph: a spinner while working (`busy`), a dot when Claude finished while minimized (`needsAttention`).
- **Closed**: terminated and parked in "Recently closed" (resume via `--resume`). A session with nothing to come back to is dropped instead (`ClaudeSessionManager.worthKeeping`): it is kept only if the user named or marked it, Claude is working in it, or its transcript (the `transcript_path` of the hook input, see `ConversationTracker.hasMessages`) contains an answer. Claude Code writes no transcript before the first prompt, and after `/clear` only the command itself. Entries parked by versions up to 0.5.1 are cleaned once the grid opens (`pruneEmptyClosed`): only unmarked ones still named `CLAUDE <n>` whose transcript is known to be empty; named entries stay even if Claude has deleted their transcript.

### Done mark

`ClaudeSession.done` is a manual, purely visual flag ("this session is resolved"): a green check next to the pane name and on the dock chip, toggled via the header button, the chip's context menu or `ClaudeGrid.ToggleDone`. Only the user changes it (Claude's activity never clears it); it is persisted and survives restart, reload and close/reopen.

### Favorite mark

`ClaudeSession.favorite` works like the done mark and is independent of it: a manual, purely visual star to make a session stand out (its pane gets a tinted header and a gold border unless it has the focus border, its dock chip a gold border), toggled via the header button, the chip's context menu or `ClaudeGrid.ToggleFavorite`, persisted and kept across restart, reload and close/reopen. `SessionPane.markIcon` combines star and check wherever a session has a single icon slot (pane name, resume menu, closed lists); on a dock chip the star sits next to the status icon.

### Terminal API (Reworked Terminal, `@ApiStatus.Experimental`)

Create a tab via `TerminalToolWindowTabsManager.createTabBuilder()...createTab()`, then `detachTab(tab)` and embed `tab.view.component`; send commands with `tab.view.createSendTextBuilder().shouldExecute().send(..)`; watch `tab.view.sessionState` for `Terminated`; dispose via `Disposer.dispose(tab.content)`. The internal fallback `shouldAddToToolWindow(false)` exists but should only be used if detaching misbehaves. Chosen over the classic `TerminalToolWindowManager` / `ShellTerminalWidget` path because Reworked is the default engine in 2026.2.

### Session identity and naming

- A pane has a stable UUID `id` (exported as `CLAUDE_GRID_SESSION`) and a `conversationId`. A new pane starts `claude --session-id <id>`, so both are equal at first; restore, reload and reopen run `claude --resume <conversationId> || claude --session-id <conversationId>` (not `--continue`, which would make all sessions in one directory resume the same conversation).
- The launch command is typed into the user's shell, so `session/ShellSyntax` spells it per shell (detected from the terminal's shell path setting, read in `compat/`; the platform getter blocks, so `EmbeddedTerminal.withShellPath` reads it off the EDT and the launch command is sent from its callback): POSIX shells and cmd use `a || b`, PowerShell uses `a; if (-not $?) { b }` because Windows PowerShell 5.1 has no `||`; quoting differs too. On Windows the hook runs in Git Bash, where `$PPID` is not a Windows pid, so there is no graceful SIGINT stop: a reload disposes the terminal right away.
- The conversation id changes when the user resumes another conversation inside a pane (`/resume`, Claude's picker) or runs `/clear`. To follow it, every launch passes `--settings <system dir>/claude-grid/hook-settings.json`, a `SessionStart` hook that writes Claude's hook input (with `session_id`) to `$CLAUDE_GRID_DIR/$CLAUDE_GRID_SESSION.json`. `ConversationTracker` reads it on terminal title changes, before close/reload and at project close. The hook also writes claude's pid (`$PPID`) to `$CLAUDE_GRID_SESSION.pid`: a reload first sends that process SIGINT (Claude Code exits cleanly with status 0, so the `||` fallback does not run) and waits up to 5 s before disposing the terminal. A hard kill skips Claude's shutdown, which left Remote Control bound to the dead process. `--settings` only affects that launch; no settings file of the user is touched. A pane whose conversation is unknown (`conversationId == null`, started via the picker and not reported yet) resumes with a bare `claude --resume`.
- New sessions are named `CLAUDE <n>` (lowest free n) and then follow Claude Code's terminal title (OSC 0, read via `TerminalView.title.applicationTitle` in `compat/`). A manual rename pins the name (`autoName = false`); renaming to empty switches back to automatic. When the conversation id changes (`/clear`, `/resume`), an auto-named pane falls back to `CLAUDE <n>` and ignores the old title (`outdatedTitle`) until Claude reports a different one.

### Grid API (package `api/`)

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

### Board (package `board/`, page in `board/`)

A task board to the right of the panes, off by default and per project (`GridState.board`). The switch in the title bar is always there, and choosing Both or Board (or the shortcut) switches the board on (`GridWithBoard.showBoard`). Grid only hides it; `ClaudeGrid.EnableBoard` in the ⋮ menu switches it off completely. While it is off there is no browser, no mark and no notification, and nothing reads the list.

- **The list** is `.claude-grid/TASKS.md` in the project (another file with `.claude-grid/board.json`, `BoardSettings`). `TaskList` changes only the lines of the one task and keeps everything else as it is, `TaskFiles` reads and writes. The format is also used by another tool, so markers, comments and fingerprints must stay as they are; `TaskListTest` holds a fingerprint of that tool.
- **`BoardTasks`** does what the page asks for, one after the other on a thread of its own, since that needs the file. It reads the list again before every change and goes to the EDT for the sessions; the EDT never waits for it. What the page shows (`picture`) is the list as read last plus what the sessions are doing now. It follows events (`ClaudeGridListener`, `VFS_CHANGES`), it does not poll.
- **Before reading**, unsaved text of the editor is saved, and `awaitSaved` waits until it is on disk: since 2026.2 the IDE writes a document only after `saveDocument` has returned and empties the file first. Without waiting, the board wrote back an old list.
- **An approval counts only on this computer**: `GridState.boardTasks` keeps the fingerprint of what the user approved. The marker in the file alone starts nothing, because it may come from the repository.
- **Auto mode** (`GridState.boardAuto`, off by default) starts approved tasks by themselves (`BoardTasks.startByItself`, after every `refresh`). It takes an approval only once: `BoardTaskState.started` keeps the fingerprint after a task was stopped or put back, and only `approve` clears it, so neither Stop nor a changed marker in the file starts it again. It leaves alone a task whose text is being changed, counts an agent that was just interrupted as busy, and does nothing while the project closes or before the panes are restored. A failed start or an agent stopped by an error switches it off (`stopAuto`), since every other task would run into the same.
- **Order** (`BoardQueue`, `GridState.boardQueue`): the approved tasks start in the order of the user, not in that of the file. Approving puts a task at the end, putting it back at the front, `move` anywhere. A task pulls up what it needs (`inOrder`); what the user wanted is kept, so removing a link undoes that. The order and the links are only on this computer; the file is never sorted.
- **Links** (`LinkFinder`, `GridState.boardLinks`): Claude never sorts, since what is important is the user's. It only says which tasks are to come `after` another one (holds until that is reported, not accepted) or stay `apart` (not at work at the same time). A link counts only for the two texts that were compared (fingerprints), and one the user has removed is kept as `removed`, so that it is not found again. `ties` says what holds a task up; only auto mode respects it, "Start" does not.
- **Asking for links**: `uncompared` are the approved tasks without `BoardTaskState.compared`. `compareSoon` waits a moment for further approvals, `compare` asks once for all of them, and auto mode (`next`) starts nothing until there is an answer. After a failure (`notCompared`) it goes on without, and looks again with the next approval, when auto mode is switched on or when the user asks for it. The run is `claude -p` with reading tools only and without hooks, settings and MCP servers of the project, because `-p` does not ask whether the folder can be trusted. Tests replace `BoardTasks.askClaude`; no test asks the real Claude.
- **Sent back** (`reply`): no agent hears of it before the user starts the task, or auto mode does. The message is kept in `BoardTaskState.message`, the task is shown as `SENT` among the approved ones, and the list still says `[?]` or `[-]`. `start` sends the message to the session that knows the task. In auto mode `sendWaiting` does that after every `refresh`, before `startByItself`, oldest message first; `next` starts nothing new while one could go out. If that fails, auto mode is switched off and the message stays. A message is never dropped silently: a task that is put back, on the page or in the file, gets it as a note.
- **Set aside** (auto mode): a question or permission of a board agent that nobody answers within `awayTime` (two minutes) is turned down, so that it does not hold up all other tasks. The agent takes its own recommendation if that is easy to undo, or reports `blocked` (`BoardPrompts.AWAY_QUESTION`, `AWAY_PERMISSION`), which frees its place in the limit; a waiting agent itself goes on counting, since two agents would share the working copy once it is answered. The question stays in `ClaudeSession.setAside` (saved, also for a closed session) and on the board with its choices; `answer` then sends it like any other message (`SENT`), which auto mode does before it starts anything new. Going to the pane from the board (`answerInPane`) means there is no limit any more; typing an answer (`attend`) or being at work in the pane (`userIsIn`) starts the time anew.
- **Whose changes are there**: all agents work in one folder, and nothing is stashed (files would vanish under an open editor, and changes of others with them). Instead an agent that stops names its files that are not committed, and every start prompt lists the tasks that are stuck with what their agents said (`Around.open`).
- **After a restart in auto mode** the agents that were at work go on: `SessionState.atWork` is saved with every change of a worker's status, and `restoreIfNeeded` starts those with `BoardPrompts.INTERRUPTED` as a new prompt (or with their old one, if Claude never got or never answered it). `BoardSigns` opens the tool window for that if `BoardTasks.hasWork`. Once the project closes, nothing about sessions is saved or noted any more, since every claude ends then.
- **Saving**: the IDE saves the state only when the user pauses or leaves, so changes that have to survive a crash call `ClaudeGridState.saveSoon`. A list in the state counts as changed only if it is not equal to the old one: replace its entries by copies, never change them in place.
- **Agents** are workers with the owner `BOARD_OWNER`; no other caller may message or close them. `BoardPrompts` has what they are told: the task, the note of its category, the instructions of the project and how to report. `NO_REPORT_TIME` and `START_TIME` decide when an agent without a sign of life waits for the user; before a trusted folder there is no hook at all.
- **Questions**: the hook for `AskUserQuestion` waits for agents of the board while it is seen (`questionsAnsweredOnBoard`). It goes back to the pane when the board is hidden, after `QUESTION_SECONDS`, or if the user wants to answer there. Permissions are only shown and decided in the pane. The `PermissionRequest` hook waits as well, but only for agents of the board in auto mode (`takeRequest`), so that it can say no if nobody is there. All other hooks have to stay fast.
- **How `PermissionRequest` behaves** (tried with Claude Code 2.1.358): the pane shows its dialog at once while the hook waits, and whatever comes first counts. After the user has decided, Claude neither ends the hook nor cares about its late answer, not even while the allowed command is still running. A question that is asked in the pane fires it too, with `AskUserQuestion` as the tool.
- **`ui/BoardSigns`**: the mark on the icon of the tool window and the notifications, only while the board is not seen. The dot on the switch is counted by `GridWithBoard`.

- **Slides** (`session/Slides.kt`, `board/src/Slides.tsx`): `report_result` takes `slides` from agents of the board, other workers are refused. `SlideFiles.take` checks everything, names all problems at once (nothing is reported then) and copies the files to `<system dir>/claude-grid/slides/<project>/<uuid>`, since agents change or delete theirs. It blocks, so it runs off the EDT and the call is answered later. The page loads the copies from `GridHttpHandler` (`/slides/`), where the uuid is the secret; its answer has to say `Accept-Ranges`, or nobody can jump within a sound. `dropSlides` forgets them when a task is accepted, `SlideFiles.sweep` deletes folders that no session refers to. The IDE's browser has no H.264 and no AAC (tried in 2026.3.2), so films are WebM.
- **`ReportGuide`**: `.claude-grid/report.md` (`BoardSettings.report`) is what a project wants its reports to be like. It is the last part of every start prompt; when a task is sent back, only its path is named.
- **While slides are shown** (`present` from the page) `GridWithBoard.presenting` gives the board the whole tool window. That is not what the user has chosen, so it is never saved, and whatever shows the panes ends it.
- **The page** is TypeScript, React and Vite, built into one HTML file that ships in the plugin (`/board/index.html`). It must not load anything but the files of slides: `BoardPage` adds a content security policy and the IDE's own fonts, which the browser cannot find by itself. Texts of tasks and agents are data: show them as text, never as HTML.
- **Dragging** (`board/src/drag.ts`): while a row is dragged only transforms change, the order of the rows changes once it is dropped (`flushSync`), so that `Glide` goes on from where they are seen. The page shows its own order (`moved`) until the plugin has answered.
- **`board/src/standin.ts`** plays the plugin with invented tasks where the page runs alone (`npm run dev`, or `vite build --mode alone`). The page that ships does not contain it.
- **`board/src/bridge.ts`** is the contract between page and plugin, with one version number that `BoardPage.VERSION` has to match. What the page needs for its first picture (look, drafts, open task) is written into the HTML, so nothing flashes or jumps.
- **`compat/JcefCompat.kt`** is the only place that touches JCEF. It is the application service `BoardBrowsers`, registered in `claude-grid-jcef.xml`, which is only loaded with the optional plugin `com.intellij.modules.jcef`. Without it, or if JCEF is not supported, `BoardPanel` says why in one line. Tests replace the service with `FakeBrowsers`; no test starts a browser. While the IDE is busy it loses parts of what the browser draws, so `BoardPanel` asks for all of it again (`redraw`) once a change has settled.
- **`ui/GridWithBoard`** is the content of the tool window: `GridPanel`, a divider and `BoardPanel`, which is created when it is seen for the first time. The board keeps its width in pixels. `ViewSwitch` (Grid, Both, Board) sits in the title bar as a tab action (`ViewSwitchAction`), so there is only one bar, and chooses what is shown, kept as `boardShown` and `boardAlone`; in a narrow window there is no Both and one of the two is in front. The grid is only hidden for that, never moved to another parent. A pane that is asked for (`focusRequested`) always comes back from behind the board.
- **Title bar**: the switch comes first. Where room is short it shows only its icons, and the buttons that every pane has as well, then those for the layout, leave (`showsPaneButtons`, `showsGridButtons`); while the panes are hidden both are gone. In a very narrow one the part for Both (`ViewSwitch.tight`) and the robot button (`showsAgentButton`) go too, so that the title bar never cuts off Board. The IDE empties the title bar of a window that is not in use, so `DONT_HIDE_TOOLBAR_IN_HEADER` prevents that, and light themes lay a veil over it, which `ViewSwitch.underVeil` makes up for.
- **Agent control**: the board does not need it. `ClaudeSessionManager.agentControl` is only about sessions and external tools that start others by themselves. For the board, switching it on and approving a task is the permission. The limit (`maxParallel`) counts for both and can be set if one of them is on.
- **Focus**: the board never takes it by itself. `ClaudeGrid.ToggleBoard` works like the IDE's tool window shortcuts (show and focus, focus, hide and go back); a click on the switch leaves the focus alone unless it hides what has it. Escape belongs to the page (`BoardPanel.processKeyBinding`), otherwise the tool window would go to the editor. Actions on the focused pane extend `FocusedPaneAction` and are off while the board has the focus or hides the panes.
- **Own buttons** (`OwnButton`, on finished tasks) send a prompt of the user to the agent. They are kept in the workspace state and must never be read from a project file: nothing in a repository may start an agent or a command.
- **Skills** (`Skills.kt`): the page suggests what can be typed as `/name` and marks it (`Field.tsx`). The files are read off the EDT when the page is ready and each time somebody starts a command, by the rules for places and names in Claude Code's documentation.
- **Links**: the page never navigates. It shows `http(s)` addresses as links and asks the plugin to open them (`browse`), which accepts nothing else, since the text comes from agents. Tests replace `BoardManager.browse`; `BrowserLauncher` itself changes between IDE versions.
- **Tooltips** on the page are its own (`Tips.tsx`, `{...tip(name, meaning)}`), because the browser in the IDE does not show `title`. Every symbol without a text beside it needs one.
- **Look**: `BoardColours` takes the colours of the theme and corrects those that cannot be read (contrast 4.5) or told apart. JCEF draws in the zoom of the IDE by itself, so the font size is passed unscaled. The page follows "reduce motion" of the system and tells the plugin (`still`), so that the switch does the same.
- Colours, texts and movement of the page are checked with pictures at 360, 420 and 700 px in both themes before a change is done.

### Shortcuts inside the terminal

The terminal swallows IDE shortcuts ("Override IDE shortcuts"). Any action that must work while a terminal has focus has to be listed in `ClaudeGridTerminalAllowedActions` (`compat/TerminalCompat.kt`), registered via the terminal's `allowedActionsProvider` extension point.

## Constraints

- Never modify the user's global `~/.claude/settings.json`; planned Claude Code hooks go into the project's `.claude/settings.local.json`, merged after showing a diff.
- Avoid deprecated APIs when a supported alternative exists in the target version.
