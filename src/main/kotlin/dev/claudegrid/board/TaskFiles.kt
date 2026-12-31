package dev.claudegrid.board

import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** The task list and its archive on disk. Not for the EDT. */
class TaskFiles(val list: Path) {
    val archive: Path = list.resolveSibling("ARCHIVE.md")

    fun read() = TaskList(read(list) ?: NEW_LIST)
    fun readArchive() = TaskList(read(archive) ?: NEW_ARCHIVE)

    fun write(changed: TaskList) = write(list, changed)

    /** Moves everything that is done out of [changed] into the archive. That is written first, so that nothing gets lost in between. */
    fun writeAndArchive(changed: TaskList, day: String) {
        val done = changed.tasks.filter { it.state == TaskState.DONE }
        if (done.isNotEmpty()) write(archive, done.fold(readArchive()) { archive, task -> archive.archive(task, day) })
        write(list, done.asReversed().fold(changed) { left, task -> left.remove(task) })
    }

    /** Takes [task] out of the archive. It has to be in the list by then, so that nothing gets lost in between. */
    fun removeArchived(task: ListedTask) {
        val now = readArchive()
        now.tasks.find { it.key == task.key && it.fingerprint == task.fingerprint }?.let { write(archive, now.remove(it)) }
    }

    /** Reads the archive only if it has changed. */
    fun countArchived(): Int = try {
        val modified = Files.getLastModifiedTime(archive).toMillis() to Files.size(archive)
        counted?.takeIf { it.first == archive && it.second == modified }?.third
            ?: readArchive().tasks.size.also { counted = Triple(archive, modified, it) }
    } catch (_: NoSuchFileException) {
        0
    }

    /** The first number no task has ever had. */
    fun nextNumber(now: TaskList): Int = ((now.tasks + readArchive().tasks).maxOfOrNull { it.number ?: 0 } ?: 0) + 1

    private fun read(file: Path): String? = try {
        patiently { Files.readString(file) }.removePrefix(BOM).replace("\r\n", "\n")
    } catch (_: NoSuchFileException) {
        null
    }

    private fun write(file: Path, changed: TaskList) {
        val old = try { patiently { Files.readString(file) } } catch (_: NoSuchFileException) { "" }
        // Otherwise every line of the file would be a changed one.
        val windows = old.count { it == '\n' }.let { it > 0 && old.windowed(2).count { pair -> pair == "\r\n" } * 2 > it }
        val text = (if (old.startsWith(BOM)) BOM else "") + changed.toString().let { if (windows) it.replace("\n", "\r\n") else it }
        if (text == old) return
        Files.createDirectories(file.parent)
        val temporary = file.resolveSibling(".${file.fileName}.tmp")
        try {
            Files.writeString(temporary, text)
            patiently { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING) }
        } catch (e: IOException) {
            throw BoardProblem("${file.fileName} cannot be written, so nothing was changed. (${e.message ?: e.javaClass.simpleName})")
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** Windows refuses to read or replace a file while another program is just using it. */
    private fun <T> patiently(action: () -> T): T {
        repeat(ATTEMPTS) {
            try {
                return action()
            } catch (e: NoSuchFileException) {
                throw e
            } catch (_: FileSystemException) {
                Thread.sleep(PAUSE)
            }
        }
        return action()
    }

    private companion object {
        const val BOM = "\uFEFF"

        /** Of the archive that was counted last: its time and size, and how many tasks are in it. */
        @Volatile
        var counted: Triple<Path, Pair<Long, Long>, Int>? = null
        const val ATTEMPTS = 20

        /** In milliseconds. */
        const val PAUSE = 50L

        val NEW_LIST = """
            |# Tasks
            |
            |What is to be done, by category. Agents work on it through the task board of Claude Grid.
            |
            |To add an idea here instead of on the board, write a line `- [ ] what you want` below its category; more lines are
            |indented by two spaces. Every heading `## name` is a category. A quote (lines that start with `>`) right below a
            |heading is a note that agents get with every task of that category.
            |
            || Marker | Meaning | Next |
            ||---|---|---|
            || `[ ]` | An idea. No agent touches it | You approve it on the board |
            || `[!]` | Approved | You start it on the board |
            || `[~]` | An agent is working on it | |
            || `[?]` | The agent says it is done | You accept it, or send it back |
            || `[-]` | Stuck: blocked, failed or stopped | You answer, or put it back |
            || `[x]` | Done and accepted | The board moves it to `ARCHIVE.md` |
            |
            |The board sets the markers and the numbers in the comments. An approval counts only on the computer where it was
            |given, and only for the text that was approved.
            |
            |## General
            |""".trimMargin()

        val NEW_ARCHIVE = """
            |# Done tasks
            |
            |What was done and accepted, by category, the newest last, with what the agents reported. The task board of Claude Grid
            |moves the tasks here.
            |""".trimMargin()
    }
}
