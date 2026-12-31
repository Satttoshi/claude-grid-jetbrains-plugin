# Grid for Claude Code

[![Version](https://img.shields.io/jetbrains/plugin/v/36256?label=Marketplace)](https://plugins.jetbrains.com/plugin/36256-grid-for-claude-code) [![Downloads](https://img.shields.io/jetbrains/plugin/d/36256?label=Downloads)](https://plugins.jetbrains.com/plugin/36256-grid-for-claude-code)

Run several [Claude Code](https://docs.claude.com/en/docs/claude-code) sessions side by side in your JetBrains IDE, and give them work from a task board.

![Four Claude Code sessions in a grid, with the dock below](docs/images/grid.png)

- **All sessions in view**: panes arrange themselves in columns, rows or a grid. Minimized ones go on running in a dock.
- **Nothing gets lost**: after a restart of the IDE every pane resumes its own conversation.
- **A task board, if you want it**: write down ideas and approve them. Agents work on them in the panes, ask you on the board, and show you the result before you accept it.
- **Auto mode**: approved tasks start by themselves, in your order and up to a limit you set.
- **Open for tools**: Claude and your own scripts can start and follow sessions through a built-in MCP server.

![Two sessions beside the task board](docs/images/board.png)

## Get started

You need a JetBrains IDE from version 2026.2 and the `claude` CLI on your `PATH`.

1. Install it: Settings → Plugins → Marketplace, search for "Grid for Claude Code".
2. Open **Claude Grid** on the right side of the IDE, or press `Ctrl+Alt+Shift+C`.
3. Choose **New Claude session**. For the task board, choose **Both** in the title bar.

## Documentation

[Getting started](docs/getting-started.md) · [The grid](docs/grid.md) · [The task board](docs/task-board.md) · [Files of the task board](docs/task-board-files.md) · [Agents and tools (MCP)](docs/mcp.md) · [Development](docs/development.md)

## License

[MIT](LICENSE)

Community plugin, not affiliated with or endorsed by Anthropic. Claude is a trademark of Anthropic.
