package dev.claudegrid.board

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.relativeTo

/** What can be typed as `/name` in a session (`Skill` in board/src/bridge.ts). */
data class Skill(val name: String, val means: String, val hint: String?, val personal: Boolean)

/**
 * The skills and commands that Claude Code offers in a session that starts in the project: from the files where it looks for
 * them, by its rules for names (https://code.claude.com/docs/en/skills). Those of plugins are missing, and those in a
 * directory below, which it only learns once it works there. The files are only read; what stands in them is shown as text.
 */
object Skills {
    /** The user's `.claude`. */
    val home: Path get() = System.getenv("CLAUDE_CONFIG_DIR")?.let(Path::of) ?: Path.of(System.getProperty("user.home"), ".claude")

    /** From [project] up to the root of its repository, and from [home], the user's `.claude`. */
    fun of(project: Path, home: Path): List<Skill> {
        val root = generateSequence(project) { it.parent }.firstOrNull { it.resolve(".git").exists() } ?: project
        val projects = generateSequence(project) { it.parent.takeIf { _ -> it != root } }.map { it.resolve(".claude") }.filter { it != home }.toList()
        // The first one of a name counts: a skill before a command, one of the user before one of the project.
        return (skills(home, true) + projects.flatMap { skills(it, false) } + commands(home, true) + projects.flatMap { commands(it, false) })
            .distinctBy { it.name }.sortedBy { it.name }
    }

    private fun skills(claude: Path, personal: Boolean): List<Skill> = attempt {
        claude.resolve("skills").listDirectoryEntries().mapNotNull { read(it.resolve("SKILL.md"), it.name, personal) }
    }

    private fun commands(claude: Path, personal: Boolean): List<Skill> = attempt {
        val all = claude.resolve("commands")
        Files.walk(all, DEPTH).use { files ->
            files.filter { it.name.endsWith(".md") }.toList()
        }.mapNotNull { read(it, it.relativeTo(all).invariantSeparatorsPathString.removeSuffix(".md").replace('/', ':'), personal) }
    }

    /** Null if it is none, or if only Claude may use it. */
    private fun read(file: Path, defaultName: String, personal: Boolean): Skill? = runCatching {
        if (!file.isRegularFile() || file.fileSize() > MAX_SIZE) return null
        val lines = file.readText().removePrefix("\uFEFF").lines()
        val end = if (lines.first().trim() == "---") lines.drop(1).indexOfFirst { it.trim() == "---" } + 1 else 0
        val about = fields(lines.subList(0, end).drop(1))
        if (about["user-invocable"]?.lowercase() == "false") return null
        val name = about["name"]?.takeIf { NAME.matches(it) } ?: defaultName
        val means = about["description"] ?: lines.drop(if (end > 0) end + 1 else 0).firstOrNull { it.isNotBlank() }?.trim()?.trimStart('#', ' ')
        Skill(name, means.orEmpty().take(MAX_TEXT), about["argument-hint"], personal)
    }.getOrNull()

    /** The simple values of the YAML at the top of the file; one may go on in the lines that are indented below it. */
    private fun fields(lines: List<String>): Map<String, String> {
        val found = LinkedHashMap<String, MutableList<String>>()
        var last: MutableList<String>? = null
        for (line in lines) {
            val start = FIELD.matchEntire(line)
            if (start != null) last = mutableListOf(start.groupValues[2]).also { found[start.groupValues[1]] = it }
            else if (line.isBlank() || line.first().isWhitespace()) last?.add(line)
        }
        return found.mapValues { (_, value) ->
            val text = value.filterIndexed { at, line -> at > 0 || !BLOCK.matches(line.trim()) }.joinToString(" ") { it.trim() }.trim()
            val quote = text.firstOrNull()?.takeIf { text.length > 1 && it in "\"'" && text.last() == it }
            if (quote == null) text else text.substring(1, text.length - 1).replace("\\\"", "\"").replace("''", "'")
        }.filterValues { it.isNotEmpty() }
    }

    /** A directory that is not there, or that cannot be read, has none. */
    private fun attempt(read: () -> List<Skill>): List<Skill> = runCatching(read).getOrDefault(emptyList())

    private val NAME = Regex("""[\w:./-]+""")
    private val FIELD = Regex("""([\w-]+):(?:\s+(.*?))?\s*""")

    /** `>` and `|` only say that the text comes in the next lines. */
    private val BLOCK = Regex("""[>|][+-]?""")
    private const val DEPTH = 5
    private const val MAX_SIZE = 1_000_000
    private const val MAX_TEXT = 300
}
