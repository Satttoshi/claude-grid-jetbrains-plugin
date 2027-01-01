# The task board

![The task board beside two panes, with a question from an agent](images/question.png)

Write down ideas and approve them. Agents work on them in the panes, ask you when they need a decision, and show you the result. You accept it or send it back.

- [Show and hide it](#show-and-hide-it)
- [The way of a task](#the-way-of-a-task)
- [Auto mode](#auto-mode)
- [What happens when you accept](#what-happens-when-you-accept)
- [Bring back what you have accepted](#bring-back-what-you-have-accepted)
- [The order of the tasks](#the-order-of-the-tasks)
- [Slides: see and hear what you accept](#slides-see-and-hear-what-you-accept)
- [Writing on the board](#writing-on-the-board)
- [Buttons of your own](#buttons-of-your-own)
- [Keys](#keys)

The tasks are a Markdown file in your project. What is in it, and what else you can set up: [Files of the task board](task-board-files.md).

## Show and hide it

The switch in the title bar of the tool window chooses what you see:

- **Grid**: only the panes.
- **Both**: the board to the right of the panes. Drag the line between them to change its width.
- **Board**: only the board. Agents start and work behind it all the same.

A narrow window has room for one of them, and its title bar leaves out the buttons that every pane has as well.

The board is off in a project until you choose **Both** or **Board** for the first time. **Grid** only hides it: agents go on working, and a notification and a mark on the icon tell you when something waits. To switch it off completely, take the check mark off **Task Board** in the ⋮ menu.

The board needs the IDE's built-in browser (JCEF). Without it the grid works as usual, and the board says why it is not there.

## The way of a task

Each step has the next one as a button.

1. **Ideas**: what you have written down. Nothing happens to it before you approve it. A dashed amber circle shows that this is still to be done.
2. **Approved**: a solid blue circle with its place in the order. **Start** gives the task to an agent in a new pane, with its text, the note of its category and how to work and report.
3. **Working**: a click on the task brings its pane to the front. **Stop** ends the agent; its files stay as they are.
4. **Waits for you**: the agent is done, has a question or is stuck. Answer questions on the board, with a choice or in your own words, or in the pane if you prefer. What Claude wants to be allowed to do is decided in its pane. Then accept the result, or send it back with what is missing.
5. **Sent back**: the task is among the approved ones again, at the top, with your message, and its pane waits in the dock. **Start** sends the message, and the same session goes on. **Take back** puts your text into its field again.

An accepted task moves to the archive and its pane is closed, at once or after its agent has [done the rest](#what-happens-when-you-accept). You can [bring it back](#bring-back-what-you-have-accepted) from there.

**How many agents at once?** The − and + at the top of the board set the limit, from 1 to 8. Lowering it stops nobody who is at work. If all agents are busy, **Start** warns you first, and **Start anyway** goes beyond the limit for this one task; auto mode never does. It is the same limit as in the ⋮ menu under **Sessions Agents Can Run at Once**. Sessions you open yourself do not count.

**All agents share one folder**, unless each task gets [a pull request of its own](#what-happens-when-you-accept). An agent that stops names the files it has changed but not committed, and the next ones are told to leave them alone. Set the limit to 1 if agents should work one after the other.

**Let Agents Control the Grid** can stay off. That switch is only about Claude sessions and external tools that [start sessions by themselves](mcp.md).

## Auto mode

With the switch at the top of the board, approved tasks start by themselves as soon as an agent is free, in [their order](#the-order-of-the-tasks) and up to the limit. What you have sent back goes on first. Auto mode is off until you switch it on, for each project.

- **Only what you have approved starts**, and each approval starts one agent. A task that you stop or put back waits until you start it yourself. It then has a red pause sign and says why, and the others go past it.
- **After a restart or a crash** of the IDE it goes on by itself: the tool window opens if there is something to do, and agents that were interrupted go on in their old session. Without auto mode they wait for you as stuck tasks.
- **If something goes wrong**, for example a usage limit, auto mode switches itself off, and the board says why.

**If you are away**, a question does not hold up the other tasks. After two minutes without an answer, the agent takes the choice it recommends if that is easy to undo, and says so in its report. Otherwise its task is set aside under **Waits for you**, and the next one begins. Your answer still goes to the same agent, before anything new starts. What Claude wants to be allowed is turned down after the same time. While you are typing an answer, or have chosen to answer in the pane, nothing is set aside.

## What happens when you accept

**When you accept**, at the top of the board, says for the whole project what comes after Accept:

| Choice | While an agent works | When you accept |
| --- | --- | --- |
| **Only archive it** | It leaves its changes as the project's own rules say, for example its `CLAUDE.md` | The task goes to the archive, nothing else happens |
| **Commit the changes** | It leaves its changes uncommitted | Its agent commits them |
| **Merge its pull request** | It works in a git worktree of its own (`.claude/worktrees/`), on its own branch, and opens a pull request | Its agent merges that, removes branch and worktree, and updates your folder if that is possible without touching open changes |
| **Your own prompt…** | As with "Only archive it" | Its agent gets your prompt, for example `/submit` |

**Only archive it** is what you get until you choose something else. The agent that has worked on the task does the rest, in the same conversation, and the task stays on the board until that is done. If something is in the way, such as a conflict or a failing check, the task waits for you again. **Archive it anyway** takes it off the board without the rest.

What a task says itself counts more: "commit this directly on main" needs no pull request. The same is true for the instructions of the project, which are the place for how branches are named and how pull requests are merged.

**The link to the pull request**: a task whose agent has opened one links to it, whoever asked for it: the board, the instructions of the project or the task. Click the symbol in its row, or the link in the open task and at the top of its slides. It is there from the first report on, and the task list and the archive have the address as well.

The choice is kept on your computer only, and the board never takes it from a file in the repository. A task that no agent on this computer has worked on only goes to the archive.

## Bring back what you have accepted

Accepted something by mistake, or it is not done after all? **12 done**, at the bottom right of the board, opens the archive, with what you accepted last on top. A click on a task shows all of its text and what its agent said.

**Bring back** puts the task under **Waits for you** again, as it was before you accepted it. Send it back with what is missing, and the same agent goes on with it. If no session on this computer knows the task any more, a new agent gets it, with what was reported before.

Only the task comes back. What its agent has changed, committed or merged stays as it is. The slides are there again if the task is one of the last ten you have accepted.

The board shows the last 100 tasks. All of them are in the [file of the archive](task-board-files.md).

## The order of the tasks

You decide what is important, and Claude finds out what depends on what.

- **Your order**: a task you approve goes to the end. Drag it to where you want it, or move it with `Alt+Up` and `Alt+Down`.
- **After #20**: the task builds on another one, or that one decides something both of them change. Auto mode waits until the other one is reported as done, or, with pull requests, until you have accepted it. If the other one gets stuck, the task waits, and those that do not need it go ahead.
- **Not together with #18**: both change the same part of the same files, so auto mode does not let two agents work on them at the same time.
- **You know better**: the cross removes such a link, and so does dragging a task in front of the one it needs. **Start** always works, whatever a task waits for.

Claude looks for links shortly after you have approved a task, if there are other open ones to compare it with. That is a short run without a pane, with the model Sonnet, that only reads the project. It does not count as an agent, but it uses a little of your Claude limit. If it fails, the board says "Order not checked", and your order counts. To do without it, take the check mark off **Find Tasks That Depend on Each Other** in the ⋮ menu.

The order and the links are kept on your computer only. The task list stays as it is.

## Slides: see and hear what you accept

![A finished task with a picture from before and after the change](images/slides.png)

If there is something to see or hear, the agent adds slides to its report: pictures, sketches, films and sounds, also from before the change. The open task shows them as a row of tiles. A click on one, or **Show the slides**, opens them over the whole tool window, with **Send back** and **Accept** below.

- Two pictures of the same shape lie on top of each other: drag the line between them to compare before and now. Others stand side by side.
- Sounds have a player each, one for before and one for now. Only one plays at a time.

What a report has to show is different in every project. **How Agents Report…** in the ⋮ menu opens a file where you can [write it down](task-board-files.md#what-agents-get).

Pictures can be PNG, JPEG, WebP, GIF and SVG, sounds WAV, MP3, Ogg, Opus and FLAC, films WebM. The IDE's browser cannot play MP4 and AAC. The plugin shows copies of the files, which it keeps outside of the project, on your computer only, and deletes some time after you have sent the task back or accepted ten others after it.

## Writing on the board

**Categories**: the list beside a new idea has an entry to add one, and a cross to remove one together with its tasks. The lines next to the cross open a note: what every agent should know that works on a task of this category, for example where its files are.

**Pictures**: paste a screenshot with `Cmd+V` (`Ctrl+V` on Windows and Linux) into an idea, an edit, a message to an agent or an answer. As in Claude Code, `[Image #1]` stands for it where the cursor was, so you can say which one you mean: "the button in [Image #1] is cut off". The picture appears below the text with the same number. A click enlarges it, the cross removes it. An idea needs a few words as well, since they are its title.

**Skills and commands**: type `/` in any text field to choose from what Claude Code has in this project: the skills and commands of the project, your own in `~/.claude`, those of your plugins, such as `/my-plugin:setup`, and those of your claude.ai account. The ones the board knows are highlighted. Others are not suggested, but you can type them.

**Links**: web addresses in tasks and reports open in your browser.

## Buttons of your own

A finished task can have your own buttons next to **Send back**. **+ Button** asks for a name and a prompt, for example "Submit" and `/submit`. The button then opens a field for anything you want to add, and sends both to the agent that worked on the task. Your buttons belong to the project but are kept on your computer only. The board never takes them from a file in the repository.

## Keys

Rest the pointer on a symbol to read what it means.

| Key | On the board |
| --- | --- |
| `Up` / `Down` | Choose a task |
| `Enter` | Do its next step: approve, start, answer, accept |
| `Alt+Up` / `Alt+Down` | Move an approved task |
| `Escape` | Go back to the pane you came from |

| Key | In the archive |
| --- | --- |
| `Up` / `Down` | Choose a task |
| `Enter` | Show all of it, or less again |
| `Tab` | To its **Bring back** |
| `Escape` | Close it |

| Key | On the slides |
| --- | --- |
| `Left` / `Right`, `Page Up` / `Page Down` | The slide before or after |
| `Space` | Play or stop the first sound |
| `Escape` | Back to the board |
