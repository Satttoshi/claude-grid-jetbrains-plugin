# Getting started

## What you need

- A JetBrains IDE, version 2026.2 (build 262) or newer, with the bundled Terminal plugin.
- The `claude` CLI on your `PATH`. If `claude` runs in the IDE's terminal, you are ready. If not, [install Claude Code](https://docs.claude.com/en/docs/claude-code) first.

## Install

**From the Marketplace:** Settings → Plugins → Marketplace, search for "Grid for Claude Code", Install. Or use the [page on the JetBrains Marketplace](https://plugins.jetbrains.com/plugin/36256-grid-for-claude-code).

**From a file:** download the zip of a [release](https://github.com/Satttoshi/claude-grid-jetbrains-plugin/releases), or [build it yourself](development.md). Then Settings → Plugins → ⚙ → Install Plugin from Disk.

## Your first sessions

1. Open **Claude Grid** on the right side of the IDE, or press `Ctrl+Alt+Shift+C`.
2. Choose **New Claude session**. A pane opens in the root of your project and starts `claude`.
3. Press `+` in the title bar or `Ctrl+Alt+Shift+N` for the next one. The panes share the space by themselves.

Everything else in a pane is Claude Code as you know it from the terminal. More about panes: [The grid](grid.md).

## Your first task

The board is off until you switch it on, for each project.

1. Choose **Both** in the title bar of the tool window. The board appears to the right of the panes.
2. Write what you want into the field at the top and press `Enter`. It is an idea now, and nothing happens to it yet.
3. Press **Approve**, then **Start**. An agent opens in a pane and works on it.
4. When it is done, or has a question, the task is under **Waits for you**. Look at the result, then **Accept** it or send it back with what is missing.

More about it: [The task board](task-board.md).

## Where your data stays

The plugin has no server of its own. It starts the `claude` command you have installed, and that talks to Anthropic as it does in any terminal. What the plugin remembers is in the workspace file of your project and in the system folder of the IDE. It never changes your global Claude settings.
