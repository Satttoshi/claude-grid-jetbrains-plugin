# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Claude Grid is an IntelliJ Platform plugin (Kotlin) that hosts several `claude` CLI sessions side by side in a "Claude Grid" sidebar tool window, using the IDE's own terminal widget.

## Commands

The page of the board (`board/`) is built by Gradle, which downloads Node itself (`nodeVersion`). To work on the page alone, in a normal browser with invented tasks:

```bash
cd board && npm ci && npm run dev    # ?look=light, ?quiet (nothing happens by itself), ?empty, ?rare (what is seldom there), ?auto (auto mode is on)
```

Tests: plain JUnit 4 for pure functions (`ClaudeTitleTest`), `BasePlatformTestCase` (`TestFrameworkType.Platform`) where the IDE is needed (`ConversationTrackerTest`). Tests never start a real terminal: `ClaudeSessionManager.terminalFactory` can be swapped for `FakeTerminal` (src/test), which records commands and fires title changes / termination.

Working rule: after every change run `./gradlew buildPlugin test`, then ask the user to test via `./gradlew runIde`.

## Documentation

`docs/` has the documentation, for users mostly in `grid.md`, `task-board.md`, `task-board-files.md` and `mcp.md`. A change that users notice updates its page in the same pull request. `README.md` only presents the plugin and links there; keep it short. `docs/marketplace/` has the texts and the order of the screenshots for the Marketplace page; `description.html` there is the only place for the plugin's description, the build puts it into `plugin.xml`.

## Commits

Commit messages follow [Conventional Commits](https://www.conventionalcommits.org/): `<type>(<optional scope>): <description>`, with the description in the imperative mood and lower case, e.g. `fix(session): stop claude gracefully before reload`. Common types: `feat`, `fix`, `docs`, `test`, `refactor`, `build`, `ci`, `chore`. Mark breaking changes with `!` after the type/scope or a `BREAKING CHANGE:` footer.

## Pull requests

**Every change gets a pull request of its own into `main`**, one per task of the board, so that it can be looked at and merged by itself. Only if the task or the user says so, it is committed directly on `main`.

- Work in a git worktree of its own (`.claude/worktrees/<name>`, ignored by git) on a branch that starts from `origin/main`, named like the commit it is for, e.g. `fix/reload-stops-claude`. The project folder stays on `main`, because the user and other agents use it.
- The title is a commit message by the rules above. The text says what is different for users and how to try it.
- Merge only once the user has accepted it: on the board, or in words. Merge with `gh pr merge --rebase`, so that `main` keeps the single commits, then delete the branch and the worktree.
- The version bump is the last commit of a pull request and is made right before it is merged, on top of the newest `main`. Two open pull requests would take the same number otherwise.

## Versions

**Every push to `main` gets a new version**, so also every pull request that is merged. Bump once before, for all commits since the last `chore(release)` commit, also if they are only docs, tests or build changes. If the user has said not to bump, tell them before the push that a version is due.

The version is `pluginVersion` in `gradle.properties` (`major.minor.patch`). What has changed since the last `chore(release)` commit decides which part goes up:

- **Patch** (1.2.0 → 1.2.1): everything without a new feature: fixes, docs, tests, build and other small changes.
- **Minor** (1.2.1 → 1.3.0): at least one new feature. Fixes in the same release do not count extra.
- **Major** (1.3.0 → 2.0.0): only when the user explicitly asks for it, never by your own judgment, not even for a breaking change.

A bump also adds a section for the new version at the top of `changeNotes` in `build.gradle.kts`, written for users. If nothing has changed for them, one line says so. Both go into one commit of their own, `chore(release): <version>`, after the commits with the changes.

**Nothing is distributed without a changelog.** Versions are often bumped without being published, so a release covers every version since the last *published* one (`gh release list`), not only the newest:

- `changeNotes` needs a section for each of these versions; the Marketplace shows it as "What's New".
- The text of the GitHub release has the same sections, one per version, newest first, as Markdown and with every entry. Do not shorten them to a summary.
- Check both before publishing the GitHub release, since that uploads to the Marketplace at once.

## Build environment

- The 2026.2 platform is Java 25 bytecode, so the Kotlin toolchain is JDK 25 (auto-provisioned via foojay).
- `platformLocalPath` (optional, machine specific, so it lives in `~/.gradle/gradle.properties`, never in the repo) points at a locally installed IDE; without it the build downloads `platformVersion`. `verifyPlugin` uses the same switch (local IDE vs. `recommended()`).
- Marketplace plugin ID is `io.github.satttoshi.claudegrid` (permanent), display name "Grid for Claude Code". Kotlin packages stay `dev.claudegrid`. Signing and publishing read secrets from env vars; `.github/workflows/release.yml` publishes on a GitHub release.

## Architecture

Package `dev.claudegrid`:

- **`session/ClaudeSessionManager`**: project service and owner of all sessions (create, close, rename, reopen, restore). It publishes changes on the project-level `ClaudeGridListener.TOPIC` (`structureChanged`, `sessionUpdated`, `focusRequested`); the UI only reacts to these events. Sessions outlive the grid UI and are terminated only when closed explicitly or when the project closes.
- **`session/ConversationTracker`**: learns each pane's current conversation id from a `SessionStart` hook (see below).
- **`ui/GridPanel`**: builds nested `JBSplitter`s from the session list and `LayoutMode`. A rebuild creates new splitters only and **re-parents existing `SessionPane`s**; never recreate or dispose a terminal widget to change layout, because that kills the running `claude` process. Maximize hides other panes without disposing them. Also tracks the focused pane via the AWT focus owner. Reordering: dragging a pane header onto another pane calls `ClaudeSessionManager.move` (plain mouse listeners on the header, no Swing DnD); the order of `sessions` is the grid order and is persisted.
- **`ui/SessionPane`**: header (name, favorite, done, reload, minimize, maximize, close; double-click to rename, drag to reorder) plus the embedded terminal component.
- **`ui/ClaudeGridToolWindowFactory`**: the only grid host (its content is `GridWithBoard`, the grid with the board beside it). Only one host may exist at a time since hosts re-parent the same terminal components (the earlier editor-tab host was removed, see commit 7f286aa).
- **`state/ClaudeGridState`**: `SimplePersistentStateComponent` stored in the workspace file: open sessions, recently closed sessions (with grid position, capped at `MAX_CLOSED`), layout, splitter proportions keyed by `"<layout>:<count>:<path>"`, and the claude command. Restore happens lazily when the grid is first opened, not at IDE startup.
- **`board/`**: the task board beside the panes, see `.claude/rules/board.md`.
- **`api/`**: the MCP server that lets agents and external tools start sessions, see `.claude/rules/grid-api.md`.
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

Create a tab via `TerminalToolWindowTabsManager.createTabBuilder()...createTab()`, then `detachTab(tab)` and embed `tab.view.component`; send commands with `tab.view.createSendTextBuilder().shouldExecute().send(..)`; watch `tab.view.sessionState` for `Terminated`; dispose via `Disposer.dispose(tab.content)`. By default the platform starts the shell only once the terminal is seen, with the size of its pane. Where nobody sees the panes (`ClaudeSessionManager.panesSeen`: behind the board, tool window closed) it must not wait (`deferSessionStartUntilUiShown(false)`), or the agent never starts; it begins with 80 x 20 then, and since the platform forgets a resize that comes before the shell is there, `tellSizeOnceRunning` repeats it. The internal fallback `shouldAddToToolWindow(false)` exists but should only be used if detaching misbehaves. Chosen over the classic `TerminalToolWindowManager` / `ShellTerminalWidget` path because Reworked is the default engine in 2026.2.

### Session identity and naming

- A pane has a stable UUID `id` (exported as `CLAUDE_GRID_SESSION`) and a `conversationId`. A new pane starts `claude --session-id <id>`, so both are equal at first; restore, reload and reopen run `claude --resume <conversationId> || claude --session-id <conversationId>` (not `--continue`, which would make all sessions in one directory resume the same conversation).
- The launch command is typed into the user's shell, so `session/ShellSyntax` spells it per shell (detected from the terminal's shell path setting, read in `compat/`; the platform getter blocks, so `EmbeddedTerminal.withShellPath` reads it off the EDT and the launch command is sent from its callback): POSIX shells and cmd use `a || b`, PowerShell uses `a; if (-not $?) { b }` because Windows PowerShell 5.1 has no `||`; quoting differs too. On Windows the hook runs in Git Bash, where `$PPID` is not a Windows pid, so there is no graceful SIGINT stop: a reload disposes the terminal right away.
- The conversation id changes when the user resumes another conversation inside a pane (`/resume`, Claude's picker) or runs `/clear`. To follow it, every launch passes `--settings <system dir>/claude-grid/hook-settings.json`, a `SessionStart` hook that writes Claude's hook input (with `session_id`) to `$CLAUDE_GRID_DIR/$CLAUDE_GRID_SESSION.json`. `ConversationTracker` reads it on terminal title changes, before close/reload and at project close. The hook also writes claude's pid (`$PPID`) to `$CLAUDE_GRID_SESSION.pid`: a reload first sends that process SIGINT (Claude Code exits cleanly with status 0, so the `||` fallback does not run) and waits up to 5 s before disposing the terminal. A hard kill skips Claude's shutdown, which left Remote Control bound to the dead process. `--settings` only affects that launch; no settings file of the user is touched. A pane whose conversation is unknown (`conversationId == null`, started via the picker and not reported yet) resumes with a bare `claude --resume`.
- New sessions are named `CLAUDE <n>` (lowest free n) and then follow Claude Code's terminal title (OSC 0, read via `TerminalView.title.applicationTitle` in `compat/`). A manual rename pins the name (`autoName = false`); renaming to empty switches back to automatic. When the conversation id changes (`/clear`, `/resume`), an auto-named pane falls back to `CLAUDE <n>` and ignores the old title (`outdatedTitle`) until Claude reports a different one.

### Board and Grid API: what always holds

The details are in `.claude/rules/board.md` and `.claude/rules/grid-api.md`, which load by themselves with the files they are about. Read them before you change how the board or the API behaves from anywhere else.

- Nothing in a repository may start an agent or a command: approvals count only on this computer, and the user's own buttons and what happens after Accept are never read from a project file.
- Texts of tasks and agents are data: show them as text, never as HTML. The page of the board loads nothing but the files of slides and the pictures the user has pasted, and never navigates.
- Changes made through the API must not take the focus, and the board never takes it by itself.
- JCEF is touched only in `compat/JcefCompat.kt`.
- No test starts a browser or asks the real Claude.

### Shortcuts inside the terminal

The terminal swallows IDE shortcuts ("Override IDE shortcuts"). Any action that must work while a terminal has focus has to be listed in `ClaudeGridTerminalAllowedActions` (`compat/TerminalCompat.kt`), registered via the terminal's `allowedActionsProvider` extension point.

## Constraints

- Never modify the user's global `~/.claude/settings.json`.
- Avoid deprecated APIs when a supported alternative exists in the target version.
