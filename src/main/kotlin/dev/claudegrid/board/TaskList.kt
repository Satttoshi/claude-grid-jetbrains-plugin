package dev.claudegrid.board

import java.security.MessageDigest

/** Something the user has to know, in one sentence. The board shows it where it was asked. */
class BoardProblem(message: String) : Exception(message)

enum class TaskState(val marker: Char) { IDEA(' '), READY('!'), WORKING('~'), CHECK('?'), STUCK('-'), DONE('x') }

/** A task as it stands in the list. [start] and [end] are its lines there. */
data class ListedTask(
    val place: String,
    val state: TaskState,
    /** The first line is the title. */
    val text: String,
    val number: Int? = null,
    /** The fingerprint of the text that was approved. */
    val approved: String? = null,
    /** What was reported or sent back, the newest last. In the archive the last one says when it was accepted. */
    val notes: List<String> = emptyList(),
    /** Its number, or for a new idea something made of its text. */
    val key: String = "",
    /** It was approved, but its text is another one now, so that does not count. */
    val changed: Boolean = false,
    val start: Int = 0,
    val end: Int = 0,
) {
    val title: String get() = text.substringBefore('\n')
    val fingerprint: String get() = TaskList.fingerprint(text)

    /** The day it was accepted, if it is in the archive. */
    val acceptedOn: String? get() = notes.lastOrNull()?.let(TaskList.ACCEPTED::matchEntire)?.groupValues?.get(1)

    /** As it was before it was accepted. */
    fun notAccepted() = copy(state = TaskState.CHECK, notes = if (acceptedOn != null) notes.dropLast(1) else notes)

    fun approve(number: Int) = copy(state = TaskState.READY, number = this.number ?: number, approved = fingerprint)

    internal fun toLines(): List<String> {
        val lines = text.split('\n')
        val comment = number?.let { " <!-- $it${approved?.let { ok -> " ok=$ok" }.orEmpty()} -->" }.orEmpty()
        return listOf("- [${state.marker}] ${lines.first()}$comment") +
            lines.drop(1).map { if (it.isBlank()) "" else "  $it" } + notes.map { "  > $it" }
    }
}

/** A category: a heading and the lines below it, up to the next one. */
data class Place(
    val name: String,
    /** What agents are told with every task of this category. */
    val note: String,
    /** Stands for the content, to see whether somebody has changed it. */
    val seen: String,
    val start: Int,
    val end: Int,
)

/**
 * The Markdown file with the tasks. The file belongs to whoever edits it, so a change touches only the lines it is about.
 *
 * Every heading of the second level is a category. A task is a list item below it, further lines are indented:
 *
 *     ## Garden
 *
 *     > The beds are numbered from the gate, see plan.md.
 *
 *     - [!] Water the roses <!-- 12 ok=3fa91c02 -->
 *       Only in the evening.
 *       > 2026-12-28, done: what the agent said about it
 *
 * The comment holds the number of the task and, once it is approved, the fingerprint of the text that was approved. A quote
 * right below the heading is the note of the category. The archive has the same form.
 */
class TaskList private constructor(private val lines: List<String>) {
    constructor(text: String) : this(text.split('\n'))

    /** In the order of the file. One that stands there twice is two sections with one name. */
    val sections: List<Place> by lazy(::findSections)

    /** Every category once. */
    val places: List<Place> get() = sections.distinctBy { it.name.lowercase() }

    val tasks: List<ListedTask> by lazy(::findTasks)

    override fun toString(): String = lines.joinToString("\n").trimEnd('\n') + "\n"

    // --- Changes. Each gives a new list. ---

    /** Puts [task] at the end of its category. */
    fun add(task: ListedTask): TaskList {
        val place = sections.first { it.name == task.place }
        var last = place.end
        while (last > place.start + 1 && lines[last - 1].isBlank()) last--
        val before = if (last == place.start + 1 || lines[last - 1].startsWith(">")) listOf("") else emptyList()
        val after = if (place.end < lines.size) listOf("") else emptyList()
        return TaskList(lines.take(last) + before + task.toLines() + after + lines.drop(place.end))
    }

    /** Takes a task out, and one of the two empty lines that would be left where it stood alone. */
    fun remove(task: ListedTask): TaskList {
        val alone = task.end < lines.size && lines[task.end].isBlank() && lines[task.start - 1].isBlank()
        return TaskList(lines.take(task.start) + lines.drop(if (alone) task.end + 1 else task.end))
    }

    fun replace(old: ListedTask, new: ListedTask): TaskList =
        if (old.place != new.place) remove(old).add(new) else TaskList(lines.take(old.start) + new.toLines() + lines.drop(old.end))

    fun addPlace(wanted: String): TaskList {
        val name = wanted.words().joinToString(" ")
        if (name.isEmpty() || name.length > MAX_NAME || "<!--" in name || name.trim('#').trim() != name) {
            throw BoardProblem("A category needs a name of up to $MAX_NAME letters, without # at its ends.")
        }
        place(name)?.let { throw BoardProblem("There is already a category called ${it.name}.") }
        return addHeading(name)
    }

    /** Removes a category and what is in it. */
    fun removePlace(place: Place): TaskList {
        if (tasks.any { it.start > place.start && it.start < place.end && it.state in WORKED_ON }) {
            throw BoardProblem("An agent has worked on a task in ${place.name}. Accept it or put it back first.")
        }
        if (places.size < 2) throw BoardProblem("One category has to stay.")
        return TaskList(lines.take(place.start) + lines.drop(place.end))
    }

    /** Changes what agents are told about a category; an empty [note] takes it away. */
    fun note(place: Place, note: String): TaskList {
        val quoted = note.replace("\r\n", "\n").trim().let { if (it.isEmpty()) emptyList() else it.split('\n').map { line -> "> $line".trimEnd() } }
        val old = noteLines(place)
        if (old == null) {
            if (quoted.isEmpty()) return this
            val next = place.start + 1
            val after = if (next < lines.size && lines[next].isNotBlank()) listOf("") else emptyList()
            return TaskList(lines.take(next) + "" + quoted + after + lines.drop(next))
        }
        val gap = quoted.isEmpty() && old.last + 1 < lines.size && lines[old.last + 1].isBlank() && lines[old.first - 1].isBlank()
        return TaskList(lines.take(old.first) + quoted + lines.drop(if (gap) old.last + 2 else old.last + 1))
    }

    fun place(name: String): Place? = sections.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** Adds what was accepted on [day], in an archive. A task that is there already is not doubled. */
    fun archive(task: ListedTask, day: String): TaskList {
        val there = tasks.firstOrNull { it.number == task.number && it.fingerprint == task.fingerprint }
        val without = if (there != null) remove(there) else this
        return without.addWithPlace(task.copy(state = TaskState.DONE, notes = task.notes + "$day, accepted"))
    }

    /** Adds a [task] of the archive, which waits for the user again as if it had never been accepted. */
    fun bringBack(task: ListedTask): TaskList = addWithPlace(task.notAccepted())

    /** Adds [task], and its category if that is not there. */
    private fun addWithPlace(task: ListedTask): TaskList {
        val ready = if (place(task.place) != null) this else addHeading(task.place)
        return ready.add(task.copy(place = ready.place(task.place)!!.name))
    }

    private fun addHeading(name: String) = TaskList(lines.dropLastWhile { it.isBlank() } + listOf("", "## $name"))

    // --- Reading ---

    private fun findSections(): List<Place> {
        val starts = mutableListOf<Pair<Int, String?>>()
        var fenced = false
        lines.forEachIndexed { index, line ->
            if (FENCE.containsMatchIn(line)) fenced = !fenced
            if (!fenced && ANY_HEADING.containsMatchIn(line)) starts += index to HEADING.matchEntire(line)?.groupValues?.get(1)
        }
        return starts.mapIndexedNotNull { at, (start, name) ->
            if (name == null) return@mapIndexedNotNull null
            val end = starts.getOrNull(at + 1)?.first ?: lines.size
            val place = Place(name, "", fingerprint(lines.subList(start, end).joinToString("\n")), start, end)
            place.copy(note = noteLines(place)?.joinToString("\n") { lines[it].removePrefix(">").removePrefix(" ") }.orEmpty())
        }
    }

    private fun noteLines(place: Place): IntRange? {
        val first = (place.start + 1 until place.end).firstOrNull { lines[it].isNotBlank() } ?: return null
        if (!lines[first].startsWith(">")) return null
        return first..(first until place.end).last { index -> (first..index).all { lines[it].startsWith(">") } }
    }

    private fun findTasks(): List<ListedTask> {
        val places = arrayOfNulls<String>(lines.size)
        for (place in sections) places.fill(place.name, place.start + 1, place.end)
        val found = mutableListOf<ListedTask>()
        var fenced = false
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            if (FENCE.containsMatchIn(line)) fenced = !fenced
            val place = places[index]
            val item = if (place != null && !fenced) ITEM.matchEntire(line) else null
            if (item == null || item.groupValues[2].isBlank()) {
                index++
                continue
            }
            var end = index + 1
            for (ahead in index + 1 until lines.size) {
                if (lines[ahead].isBlank()) continue
                if (!lines[ahead].startsWith("  ") && !lines[ahead].startsWith("\t")) break
                end = ahead + 1
            }
            found += read(place!!, item, index, end)
            index = end
        }
        return named(found)
    }

    private fun read(place: String, item: MatchResult, start: Int, end: Int): ListedTask {
        val comment = COMMENT.find(item.groupValues[2])
        val first = if (comment == null) item.groupValues[2] else item.groupValues[2].substring(0, comment.range.first)
        val more = lines.subList(start + 1, end).map { if (it.startsWith("\t")) it.drop(1) else it.drop(2) }
        val (notes, body) = more.partition { it.trimStart().startsWith(">") }
        val marker = item.groupValues[1].lowercase().firstOrNull() ?: ' '
        val task = ListedTask(
            place = place,
            // A marker nobody knows is a typing mistake, and so the safe reading is an idea.
            state = TaskState.entries.find { it.marker == marker } ?: TaskState.IDEA,
            text = (listOf(first.trim()) + body.map { it.trimEnd() }).joinToString("\n").trim(),
            number = comment?.groupValues?.get(1)?.toInt(),
            approved = comment?.groupValues?.get(2)?.takeIf { it.isNotEmpty() },
            notes = notes.map { it.trimStart().drop(1).trim() },
            start = start, end = end,
        )
        val stale = task.state == TaskState.READY && task.approved != task.fingerprint
        return if (stale) task.copy(state = TaskState.IDEA, changed = true) else task
    }

    /** Gives every task a key it can be called by. */
    private fun named(found: List<ListedTask>): List<ListedTask> {
        val seen = mutableSetOf<String>()
        return found.map { task ->
            // A line that was copied together with its comment is a new idea.
            val copied = task.number != null && task.number.toString() in seen
            val own = if (!copied) task else task.copy(number = null, approved = null, state = if (task.state == TaskState.DONE) TaskState.DONE else TaskState.IDEA)
            val name = own.number?.toString() ?: "new-${fingerprint(own.place + own.text)}"
            val key = generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name.$it" }.first { it !in seen }
            seen += key
            own.copy(key = key)
        }
    }

    companion object {
        const val MAX_NAME = 40
        private val WORKED_ON = setOf(TaskState.WORKING, TaskState.CHECK, TaskState.STUCK)
        private val ANY_HEADING = Regex("^#{1,2}\\s")
        private val HEADING = Regex("(?s)##\\s+(.+?)\\s*#*\\s*")
        private val ITEM = Regex("(?s)[-*] (?:\\[(.)](?:\\s+|$))?(.*)")
        private val COMMENT = Regex("\\s*<!--\\s*(\\d{1,9})(?:\\s+ok=([0-9a-f]+))?\\s*-->\\s*\\z")
        private val FENCE = Regex("^(```|~~~)")
        private val QUOTE = Regex("^(\\s*)>")
        internal val ACCEPTED = Regex("(\\d{4}-\\d{2}-\\d{2}), accepted")

        /** The same for every way to break the lines of a text. */
        fun fingerprint(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.words().joinToString(" ").toByteArray()).take(4).joinToString("") { "%02x".format(it) }

        /** A text of the user as a task holds it: no blank ends, and nothing that would end the task early. */
        fun clean(text: String): String {
            // A quote below a task is a note, and the comment belongs to the board.
            val lines = text.replace("\r\n", "\n").replace('\r', '\n').trim().split('\n')
                .map { it.trimEnd().replace(QUOTE, "$1\\\\>").replace("<!--", "<!- -") }
            if (lines.first().isEmpty()) throw BoardProblem("The task has no text.")
            return lines.joinToString("\n")
        }

        private fun String.words(): List<String> = split { it.isWhitespace() || it == '\u0085' }

        private inline fun String.split(isGap: (Char) -> Boolean): List<String> {
            val words = mutableListOf<String>()
            var from = -1
            forEachIndexed { at, char ->
                if (isGap(char)) { if (from >= 0) words += substring(from, at); from = -1 } else if (from < 0) from = at
            }
            if (from >= 0) words += substring(from)
            return words
        }
    }
}
