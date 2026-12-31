# The grid

![Four Claude Code sessions in a grid](images/grid.png)

Open it with `Ctrl+Alt+Shift+C`, with Tools → Open Claude Grid, or with its icon on the right side of the IDE.

## Arrange the panes

One session fills the view, two or three sit in columns, four or more form a grid. The buttons in the title bar switch between **Columns**, **Rows** and **Grid**. No session restarts for that.

- **Resize**: drag the line between two panes.
- **Reorder**: drag the header of a pane onto another pane, or move the focused one with the keyboard.
- **Maximize**: the arrows in the header, or `Ctrl+Alt+Shift+M`. The others go on running behind it.

## Names and marks

A pane has the name of Claude's conversation. Double-click the name to change it; an empty name follows Claude again.

- **Done** (the check): this session is resolved. It gets a green check.
- **Favorite** (the star): this session stands out, with a tinted header and a gold border.

Both marks are only for you, and nothing but you changes them. They also stay when a session is reloaded, closed and reopened.

## Minimize to the dock

![A maximized session above the dock with two minimized ones](images/dock.png)

A minimized session goes to the dock below the grid and keeps running. Its chip shows a spinner while Claude works and a dot once it has finished. A click brings it back at once, to its old place. A right-click opens its menu.

## Close, reload, resume

- **Close** ends Claude and puts the session into the list of recently closed ones. One that never had a conversation is dropped.
- **Reopen** the last one with `Ctrl+Alt+Shift+T`. The clock in the title bar shows the newest 20, and **All Closed Sessions** the whole list, where you can type to filter.
- **Resume with Claude's Picker** offers every conversation of the project, also those from outside of the grid.
- **Reload** restarts Claude in the same conversation, for example after you have changed settings or MCP servers.

After a restart of the IDE, sessions, layout and sizes are as they were, and every pane resumes its own conversation. Minimized sessions wait in the dock and resume when you open them.

## Shortcuts

They also work while you are typing in a pane. Change them under Settings → Keymap, search for "Claude".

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
