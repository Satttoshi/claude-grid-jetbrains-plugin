package dev.claudegrid.board

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * The pictures the user has pasted into a text of the board. They lie in a folder beside the [list], and the text names them as
 * Markdown does: `![Image #1](pictures/3fa91c02d5e6b7a8.png)`. So a picture goes wherever its text goes. Its name is made of its
 * content: whoever approves the text approves the picture as well. Where the words mean it, they say `[Image #1]`, as in Claude Code.
 */
internal class Pictures(list: Path) {
    private val folder: Path = list.resolveSibling(FOLDER)

    /** Keeps a picture and returns its name. */
    fun add(data: ByteArray): String {
        val ending = endingOf(data) ?: throw BoardProblem("That is no picture the board can use.")
        val name = "${MessageDigest.getInstance("SHA-256").digest(data).take(8).joinToString("") { "%02x".format(it) }}.$ending"
        Files.createDirectories(folder)
        // The folder may have come with the project.
        if (!folder.toRealPath().startsWith(folder.parent.toRealPath())) throw BoardProblem("The folder $FOLDER leads out of the project.")
        if (find(name) != null) return name
        val temporary = folder.resolve(".$name.tmp")
        try {
            Files.write(temporary, data)
            Files.move(temporary, folder.resolve(name), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        return name
    }

    /** The file of the picture called [name], or null if there is none. */
    fun find(name: String): Path? =
        if (NAME.matches(name)) folder.resolve(name).takeIf { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) } else null

    fun delete(name: String) {
        // One that somebody is just looking at stays. That does no harm.
        runCatching { find(name)?.let(Files::deleteIfExists) }
    }

    /**
     * What an agent is told instead of [text]: the whole path, since it may work in another folder, and what it is. The number
     * stays, because the words name the picture by it.
     */
    fun forAgent(text: String): String = REFERENCE.replace(text) { reference ->
        val (number, name) = reference.destructured
        val what = if (number.isEmpty()) "A picture from the user" else "Image #$number, a picture from the user"
        find(name)?.let { "[$what, look at it with the Read tool: `$it`]" } ?: "[$what that is missing on this computer. Say so in your report.]"
    }

    companion object {
        private const val FOLDER = "pictures"

        /** As `PICTURE` and `MENTION` in board/src/bridge.ts. */
        internal const val PATTERN = """!\[(?:Image #(\d{1,3})|[^\]\n]*)\]\(pictures\/([0-9a-f]{16}\.(?:png|jpg))\)"""
        internal const val MENTION_PATTERN = """\[Image #(\d{1,3})\]"""
        private val REFERENCE = Regex(PATTERN)
        private val MENTION = Regex(MENTION_PATTERN)
        private val NAME = Regex("""[0-9a-f]{16}\.(?:png|jpg)""")

        /** The names of the pictures in [text]. */
        fun named(text: String): Set<String> = REFERENCE.findAll(text).mapTo(mutableSetOf()) { it.groupValues[2] }

        /** The highest number that a picture has in [text], or 0. */
        fun last(text: String): Int = MENTION.findAll(text).maxOfOrNull { it.groupValues[1].toInt() } ?: 0

        /** The words of [text], without the pictures and what stands for them. */
        fun without(text: String): String = MENTION.replace(REFERENCE.replace(text, ""), "")

        private fun endingOf(data: ByteArray): String? {
            fun starts(vararg bytes: Int) = data.size > bytes.size && bytes.indices.all { data[it] == bytes[it].toByte() }
            return when {
                starts(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "png"
                starts(0xFF, 0xD8, 0xFF) -> "jpg"
                else -> null
            }
        }
    }
}
