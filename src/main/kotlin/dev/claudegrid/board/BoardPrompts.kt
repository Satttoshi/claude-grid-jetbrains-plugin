package dev.claudegrid.board

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import dev.claudegrid.api.string
import dev.claudegrid.state.OnAccept

/** What the agents of the board are told. */
internal object BoardPrompts {
    /** What a prompt is made of, apart from its task. */
    class Around(
        /** What agents are told about the category of the task. */
        val note: String = "",
        /** What the project tells every agent. */
        val instructions: String = "",
        /** What the project wants its reports to be like. */
        val report: String = "",
        /** The other tasks an agent is working on right now. */
        val meanwhile: List<ListedTask> = emptyList(),
        /** What the task builds on, reported but not accepted yet. */
        val basis: List<ListedTask> = emptyList(),
        /** Tasks that were begun and wait for the user, with what their agents have said last. */
        val open: List<Pair<ListedTask, String>> = emptyList(),
        /** What happens once the user accepts it, which decides where an agent leaves its changes. */
        val onAccept: OnAccept = OnAccept.ARCHIVE,
    )

    /** For a new session. [said] is what the last agent has reported, in full. */
    fun start(task: ListedTask, around: Around, said: String? = null): String = parts(
        "This is task ${task.number} of the project's task list. The user has approved it. It is for \"${task.place}\", a category of that list.",
        around.note.ifBlank { null }?.let { "What the user says about everything in \"${task.place}\":\n\n$it" },
        "<task>\n${task.text}\n</task>",
        around.basis.takeIf { it.isNotEmpty() }?.let { others ->
            "It probably builds on what other agents have just finished. The user has not looked at that yet, so " +
                (if (around.onAccept == OnAccept.MERGE) "it waits in pull requests that are not merged. If you need it, start your branch from theirs, and say so in your pull request and in your report"
                else "see for yourself what is there (`git log`, `git status`)") + ":\n\n" +
                others.joinToString("\n") { "- Task ${it.number} (${it.place}): ${it.title}" }
        },
        task.notes.takeIf { it.isNotEmpty() }?.let { notes ->
            "Somebody has worked on this task before. Look at what is there already (`git log`, and `git status` for what was not " +
                "committed), then go on from the last line:\n\n" + notes.takeLast(MAX_NOTES).joinToString("\n") { "- $it" }
        },
        said?.let { "The last report in full:\n\n${it.take(MAX_SAID)}" },
        around.open.takeIf { it.isNotEmpty() }?.let { others ->
            "These tasks were begun and wait for the user. Their agents may have left changes in this folder that are not committed. Such changes belong to " +
                "those tasks, not to yours: leave them as they are, do not commit them, and do not take them for mistakes. If you cannot do your task " +
                "without touching them, say so in your report.\n\n" +
                others.takeLast(MAX_OPEN).joinToString("\n") { (task, report) -> "- Task ${task.number} (${task.place}): ${task.title}\n  Its agent says: ${short(report)}" }
        },
        around.instructions.ifBlank { null }?.let { "What this project tells every agent that works on a task:\n\n$it" },
        """
        How to work:
        - The instructions of the project (CLAUDE.md) apply.
        - Nobody reads along. Decide small things yourself and mention them in your report.
        - If a decision is the user's and you cannot go on without it, ask with your question tool: the user gets it on the board. Give choices and say which one you recommend. Ask before you have changed much. If the user is away, Claude Grid turns the question down after a while and tells you how to go on.
        - If the task changes something that can be seen or heard, keep how it was before you change it (a picture, a copy of the sound), outside of the project or where it is ignored. Your report can show both.
        - Check your work the way the project does it, and look at the result yourself before you call it done.
        - Do not change the task list or its archive. The board does that.
        """.trimIndent() + "\n" + handIn(task, around.onAccept) + around.meanwhile.takeIf { it.isNotEmpty() }?.let { others ->
            "\n- Other agents work in the same folder right now. Leave their files alone, and do not take their changes for mistakes:\n" +
                others.joinToString("\n") { "  - Task ${it.number} (${it.place}): ${it.title}" }
        }.orEmpty(),
        """
        When you are done or cannot go on, report with the tool report_result. The user reads your summary on the board, in a narrow column, and has not seen your work.
        Write a few short sentences to them: first what is different now, then how to see or try it (what to open, run or click). After that only what they have to know: what you could not check, what you decided for them, your commits.
        No numbers, no headings, nothing about how you worked, and nothing about what there was none of.
        If there is a pull request with your work, for whatever reason, give its address as `pullRequest` of report_result: the task on the board links to it, so the summary does not need it.

        If there is something to see or hear, show it as well: the `slides` of report_result are a presentation that the user goes through before they accept your work.
        - The first slide has the result where it is seen or heard best. Then one thing per slide, few words, the picture or the sound does the talking.
        - Where something has changed, give `before` too: same view, same size, same moment. A sound that was committed can be taken from git.
        - Show the real thing, as it is after your last change. Look at every picture before you hand it in. What you cannot hear or see yourself, say so.
        - A sketch (SVG) is good for what no picture can show: a sequence, a layout, choices you want a decision about. Its caption says that it is a sketch.
        - Leave the slides out if there would only be text on them.
        """.trimIndent(),
        around.report.ifBlank { null }?.let { "What this project wants its reports to be like. Where it differs from the lines above, it counts:\n\n$it" },
    )

    /** Where an agent leaves its changes for the user to look at. */
    private fun handIn(task: ListedTask, onAccept: OnAccept): String = when (onAccept) {
        OnAccept.COMMIT ->
            "- Do not commit: once the user has accepted your work, you are asked to. Until then keep in mind which changes are yours, since others may work in the same files. " +
                "Only if the task itself says something else about commits, that counts."
        OnAccept.MERGE -> """
            - Hand your work in as a pull request of its own, which is merged once the user has accepted it. They have asked for that, so you may push its branch and open it without asking again:
              - Do not switch the branch of this folder and change nothing in it, since the user and other agents use it. Fetch, then make a worktree with a new branch that starts from the remote's main branch: `git worktree add .claude/worktrees/task-${task.number} -b <branch> origin/main`, with the names this project uses. If git does not ignore `.claude/worktrees/`, add it to `.git/info/exclude`. Work and test only there.
              - Commit there, push the branch and open the pull request before you report that you are done. When the task is sent back, go on in the same one.
              - Say in your report how to try the result from the worktree.
              - Do not merge. You are asked to once the user has accepted it.
              - If the task or the project's instructions want it differently, for example a commit right on the main branch, that counts. Without changes to files there is no pull request.
        """.trimIndent()
        OnAccept.ARCHIVE, OnAccept.OWN -> "- Commit only if the project's instructions say so, and then only your own changes."
    }

    /** What the agent of a task gets once the user has accepted it; null if nothing is left to do. [own] is the prompt of the user. */
    fun accepted(onAccept: OnAccept, own: String): String? = when (onAccept) {
        OnAccept.ARCHIVE -> null
        OnAccept.COMMIT -> """
            The user has accepted your work. Commit it now, on the branch it is on, by the project's rules for commits.

            - Only your own changes. Others may have changed the same files since: leave theirs out, and if the two cannot be told apart, commit nothing and report blocked.
            - Do not push, unless the project's instructions say so.
            - If all of it is committed already, there is nothing left to do.
        """.trimIndent()
        OnAccept.MERGE -> """
            The user has accepted your work. Merge its pull request now; this is their permission for it.

            - If there is none yet, bring your own changes into one first. If your work is on the main branch already, there is nothing left to do.
            - Bring it up to date with the branch it goes into if it has to be, and wait until its checks have passed. Solve a conflict if it is clear what both sides want, and check your work again after that. Otherwise, or if a check fails and you cannot put that right, do not merge and report blocked.
            - Merge it the way the project's instructions say. If they say nothing, squash it into one commit.
            - Then tidy up: delete its branch, there and here, and remove your worktree, unless something in it is not committed. If the project folder is on the branch it went into, bring that up to date with `git pull --ff-only`, but only if git does it without touching changes that are not committed.
        """.trimIndent()
        OnAccept.OWN -> own.ifBlank { null }?.let { if (it.startsWith("/")) it else "The user has accepted your work. What they want you to do now:\n\n$it" }
    }

    /** The same in a few words, for the list. */
    fun finishing(onAccept: OnAccept, own: String): String = "finishing: " + when (onAccept) {
        OnAccept.COMMIT -> "its agent commits the changes"
        OnAccept.MERGE -> "its agent merges the pull request"
        OnAccept.ARCHIVE, OnAccept.OWN -> short(own)
    }

    /** Around a [message] to an agent whose work was accepted. */
    fun lastSteps(message: String, reopened: Boolean): String = if (message.startsWith("/")) message else
        "${if (reopened) "This session was closed and is open again. Files may have changed since.\n\n" else ""}$message\n\n" +
            "When that is done, report again with report_result: in one or two sentences what you have done, without slides. The task goes to the archive then, " +
            "and the user does not look at it again. So if something did not work, or the result is no longer what they have accepted, report blocked and say what you need from them."

    /**
     * For the session that has worked on the task before and is still there. [report] is the file with what the project wants its
     * reports to be like, if there is one.
     */
    fun message(message: String, report: String? = null): String = if (message.startsWith("/")) message else
        "$message\n\nOther agents may have worked in this folder since your report: look at what is there (`git status`, `git log`), and leave alone what is not yours. ${again(report)}"

    /** For a session that was closed and knows its conversation. */
    fun reopened(message: String, report: String? = null): String = if (message.startsWith("/")) message else
        "This session was closed and is open again. Files may have changed since. The user has read your last report and says:\n\n$message\n\n${again(report)}"

    /** How an agent leaves its task to be continued later. */
    private const val STOP = "Leave the project in a state in which others can work on: finish what is half done or take it back, but only what is yours. Then call " +
        "report_result with the outcome blocked. Say there what you need from the user, and name the files with changes of yours that are not committed, since " +
        "the next agent works in the same folder. The user answers later, and then you go on with this task."

    /** For an agent whose question nobody has answered in time. */
    const val AWAY_QUESTION = "The user is away and has not answered. This comes from Claude Grid, which sets the task aside so that others can go on. Do not ask " +
        "again now. If the choice you recommend is easy to undo, take it and go on, and say in your report what you have asked and what you have decided. " +
        "Otherwise stop here. $STOP"

    /** For an agent that waits to be allowed something, and nobody has decided about that in time. */
    const val AWAY_PERMISSION = "The user is away and could not allow this. This comes from Claude Grid, which sets the task aside so that others can go on. Do not " +
        "try the same again, and do not work around what the permission protects. If your task can be done without it, go on that way. Otherwise stop here. $STOP"

    /** What the user has [answered], by question, once the agent has reported that it is blocked. */
    fun answers(asked: JsonObject, answered: Map<String, String>): String? =
        (asked["questions"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.string("question") }
            ?.map { question -> "$question\n${answered[question]?.ifBlank { null } ?: return null}" }?.takeIf { it.isNotEmpty() }?.joinToString("\n\n")

    /** For a session that was working when the IDE was closed or has crashed. It knows its conversation. */
    const val INTERRUPTED = "The IDE was closed while you were working on your task, and this session is open again. Go on where you " +
        "stopped. Look at what is there first (`git status`, `git log`): your last step may be half done, and commands that ran in the " +
        "background have ended. If you had asked the user something and got no answer, ask again. When you are done or cannot go on, " +
        "report with report_result."

    private fun again(report: String?) = "When that is done, report again with report_result. If there is something to see or hear, give it slides " +
        "that show how it is now; the old ones are gone." + report?.let { " What this project wants its reports to be like is in $it." }.orEmpty()

    /** The name of the pane. */
    fun title(task: ListedTask): String = "#${task.number} ${task.title.replace(Regex("[`*]"), "")}".let { if (it.length > MAX_TITLE) it.take(MAX_TITLE - 1).trimEnd() + "…" else it }

    fun line(text: String): String = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /** A report as one line for the list. */
    fun short(text: String): String {
        val line = line(text)
        return if (line.length <= MAX_NOTE) line else line.take(MAX_NOTE).substringBeforeLast(' ') + " …"
    }

    private fun parts(vararg all: String?) = all.filterNotNull().joinToString("\n\n")

    private const val MAX_TITLE = 60
    private const val MAX_NOTE = 400
    private const val MAX_NOTES = 20
    private const val MAX_SAID = 8000
    private const val MAX_OPEN = 10
}
