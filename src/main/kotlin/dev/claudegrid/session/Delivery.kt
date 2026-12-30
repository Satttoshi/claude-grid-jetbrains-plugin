package dev.claudegrid.session

import dev.claudegrid.api.ApiFiles
import java.text.Normalizer

/**
 * A message for a session that Claude has not confirmed yet. That the terminal has taken the text says nothing: while a dialog, a
 * picker or the transcript is open in the pane, Claude throws away what is typed. It has the message once its `UserPromptSubmit`
 * hook reports a prompt with this text. Until then what the session has said before still counts.
 */
internal class Delivery(
    val text: String,
    /** What Claude gets instead if it has to be started again for this. */
    val again: String = text,
    /** Whether it can be told that Claude has it. A command that Claude Code carries out itself, such as /compact, has no hook. */
    val confirms: Boolean = !text.startsWith("/"),
    val way: Way = Way.TYPED,
) {
    enum class Way {
        /** Typed into the pane. The text may still be in the input line, so it must not be typed again. */
        TYPED,

        /** Given to a claude that was started for it. */
        STARTED,

        /** Left over from a claude that has ended. The one that is there now has never seen it. */
        LEFT,
    }

    /** It may arrive any moment, and the session keeps its place for that. Otherwise it is given up, unless Claude confirms it late. */
    var pending: Boolean = way != Way.LEFT

    /** Whether it can go out again without the user. What did not even get through to a new claude, or may be done already, cannot. */
    val mayRepeat: Boolean get() = !pending && confirms && way != Way.STARTED

    /** Whether this is what Claude has got as its [prompt], and not something the user has typed meanwhile. */
    fun isIn(prompt: String): Boolean {
        val given = plain(prompt)
        val expected = plain(if (way == Way.STARTED) again else text)
        // What was in the input line before is part of the prompt. A few words can be in any other prompt as well.
        return given == expected || expected.length >= DISTINCT && expected in given ||
            way == Way.STARTED && given == plain(ApiFiles.FETCH_TASK_PROMPT)
    }

    private companion object {
        /** In characters, without white space. */
        const val DISTINCT = 40

        /** Claude Code marks what was pasted, if it is long. */
        val MARKS = Regex("</?pasted_content\\b[^>]*>")

        /** What Claude Code may change in a text: line endings, tabs, trailing spaces, invisible characters and how an accent is written. */
        val CHANGED = Regex("[\\s\\p{Z}\\p{Cc}\\p{Cf}]+")

        fun plain(text: String): String = Normalizer.normalize(text.replace(MARKS, ""), Normalizer.Form.NFC).replace(CHANGED, "")
    }
}
