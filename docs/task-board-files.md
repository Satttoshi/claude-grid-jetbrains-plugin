# Files of the task board

Everything the board needs in a project is in the folder `.claude-grid/`. Commit it if you want to share the tasks, or add it to `.gitignore` if they are only for you.

| File | What it is |
| --- | --- |
| `TASKS.md` | The [task list](#the-task-list) |
| `ARCHIVE.md` | What you have accepted. The board can [bring it back](task-board.md#bring-back-what-you-have-accepted) |
| `pictures/` | Pictures you have pasted. One is deleted when no task, message or draft has it any more; what is in the archive stays |
| `instructions.md` | Optional: [what every agent gets](#what-agents-get) with its task |
| `report.md` | Optional: [what a report has to show](#what-agents-get) |
| `board.json` | Optional: [other places and colours](#boardjson) |

## The task list

`TASKS.md` is plain Markdown. You can edit it by hand at any time, also while the board is open:

```markdown
## Garden

> Notes for the agents: the beds are numbered from the gate.

- [ ] An idea
  More about it, in as many lines as you like.
- [!] An approved task <!-- 12 ok=31bca23b -->
```

Every heading is a category, and a quote right below it is its note.

| Marker | Meaning |
| --- | --- |
| `[ ]` | An idea |
| `[!]` | Approved |
| `[~]` | An agent works on it |
| `[?]` | Done, waits for you |
| `[-]` | Stuck |

The comment holds the number of the task and stands for the text that was approved. If the text changes, the task is an idea again.

**A repository cannot start an agent.** An approval only counts on the computer where you gave it. A task that is approved in the file alone, because it came with a `git pull` for example, waits for your approval.

## What agents get

An agent gets the text of its task, the note of its category, and how to work and report. Two files add to that for every task of the project:

- **`.claude-grid/instructions.md`**: what every agent should know or do.
- **`.claude-grid/report.md`**: what a report has to show. **How Agents Report…** in the ⋮ menu opens it, and makes it with a text to start from if it is not there yet. Where it differs from what the plugin says about reports, the file counts. Good things to put there: what you want to see first, how to take a screenshot or record a sound in this project, and what an agent cannot judge itself.

Of course agents also read the `CLAUDE.md` of the project, as every Claude session does.

## board.json

```json
{
  "tasks": "docs/tasks.md",
  "instructions": "docs/for-agents.md",
  "report": "docs/reports.md",
  "colours": { "dark": { "accent": "#aa3377" }, "light": { "accent": "#aa3377" } }
}
```

All of it is optional. The three files have to be in the project.

The colours are `panel`, `ground`, `line`, `text`, `quiet`, `accent`, `on-accent`, `link`, `good`, `bad`, `idea` (what is not approved yet) and `hover`. The ones you leave out come from the theme of the IDE, and text that could not be read is corrected.
