package dev.claudegrid.board

/** What the agents of the board are told. */
internal object BoardPrompts {
    /** What a prompt is made of, apart from its task. */
    class Around(
        /** What agents are told about the category of the task. */
        val note: String = "",
        /** What the project tells every agent. */
        val instructions: String = "",
        /** The other tasks an agent is working on right now. */
        val meanwhile: List<ListedTask> = emptyList(),
    )

    /** For a new session. [said] is what the last agent has reported, in full. */
    fun start(task: ListedTask, around: Around, said: String? = null): String = parts(
        "This is task ${task.number} of the project's task list. The user has approved it. It is for \"${task.place}\", a category of that list.",
        around.note.ifBlank { null }?.let { "What the user says about everything in \"${task.place}\":\n\n$it" },
        "<task>\n${task.text}\n</task>",
        task.notes.takeIf { it.isNotEmpty() }?.let { notes ->
            "Somebody has worked on this task before. Look at what is there already (`git log`, and `git status` for what was not " +
                "committed), then go on from the last line:\n\n" + notes.takeLast(MAX_NOTES).joinToString("\n") { "- $it" }
        },
        said?.let { "The last report in full:\n\n${it.take(MAX_SAID)}" },
        around.instructions.ifBlank { null }?.let { "What this project tells every agent that works on a task:\n\n$it" },
        """
        How to work:
        - The instructions of the project (CLAUDE.md) apply.
        - Nobody reads along. Decide small things yourself and mention them in your report.
        - If a decision is the user's and you cannot go on without it, ask with your question tool: the user gets it on the board. Give choices and say which one you recommend.
        - Check your work the way the project does it, and look at the result yourself before you call it done.
        - Commit only if the project's instructions say so, and then only your own changes.
        - Do not change the task list or its archive. The board does that.
        """.trimIndent() + around.meanwhile.takeIf { it.isNotEmpty() }?.let { others ->
            "\n- Other agents work in the same folder right now. Leave their files alone, and do not take their changes for mistakes:\n" +
                others.joinToString("\n") { "  - Task ${it.number} (${it.place}): ${it.title}" }
        }.orEmpty(),
        """
        When you are done or cannot go on, report with the tool report_result. The user reads your summary on the board, in a narrow column, and has not seen your work.
        Write a few short sentences to them: first what is different now, then how to see or try it (what to open, run or click). After that only what they have to know: what you could not check, what you decided for them, your commits.
        No numbers, no headings, nothing about how you worked, and nothing about what there was none of.
        """.trimIndent(),
    )

    /** For the session that has worked on the task before and is still there. */
    fun message(message: String): String = if (message.startsWith("/")) message else "$message\n\n$AGAIN"

    /** For a session that was closed and knows its conversation. */
    fun reopened(message: String): String = if (message.startsWith("/")) message else
        "This session was closed and is open again. Files may have changed since. The user has read your last report and says:\n\n$message\n\n$AGAIN"

    private const val AGAIN = "When that is done, report again with report_result."

    /** The name of the pane. */
    fun title(task: ListedTask): String = "#${task.number} ${task.title.replace(Regex("[`*]"), "")}".let { if (it.length > MAX_TITLE) it.take(MAX_TITLE - 1).trimEnd() + "…" else it }

    /** A report as one line for the list. */
    fun short(text: String): String {
        val line = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (line.length <= MAX_NOTE) line else line.take(MAX_NOTE).substringBeforeLast(' ') + " …"
    }

    private fun parts(vararg all: String?) = all.filterNotNull().joinToString("\n\n")

    private const val MAX_TITLE = 60
    private const val MAX_NOTE = 400
    private const val MAX_NOTES = 20
    private const val MAX_SAID = 8000
}
