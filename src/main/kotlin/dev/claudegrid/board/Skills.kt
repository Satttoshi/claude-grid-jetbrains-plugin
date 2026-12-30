package dev.claudegrid.board

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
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
 * them, by its rules for names (https://code.claude.com/docs/en/skills). Those in a directory below are missing, since it only
 * learns them once it works there. The files are only read; what stands in them is shown as text.
 */
object Skills {
    /** The user's `.claude`. */
    val home: Path get() = System.getenv("CLAUDE_CONFIG_DIR")?.let(Path::of) ?: Path.of(System.getProperty("user.home"), ".claude")

    /**
     * From [project] up to the root of its repository, from [home], the user's `.claude`, and from [plugins]. In the order in
     * which they are suggested: first the user's and the project's own, since there may be many others.
     */
    fun of(project: Path, home: Path, plugins: Path = System.getenv("CLAUDE_CODE_PLUGIN_CACHE_DIR")?.let(Path::of) ?: home.resolve("plugins")): List<Skill> {
        val root = generateSequence(project) { it.parent }.firstOrNull { it.resolve(".git").exists() } ?: project
        val projects = generateSequence(project) { it.parent.takeIf { _ -> it != root } }.map { it.resolve(".claude") }.filter { it != home }.toList()
        // The first one of a name counts: a skill before a command, one of the user before one of the project.
        val own = skills(home, true) + projects.flatMap { skills(it, false) } + commands(home.resolve("commands"), true) + projects.flatMap { commands(it.resolve("commands"), false) }
        val ofPlugins = Plugins.of(project, root, home, plugins).flatMap(::ofPlugin)
        return listOf(own, ofPlugins, fromAccount(home)).flatMap { some -> some.sortedBy { it.name } }.distinctBy { it.name }
    }

    private fun skills(claude: Path, personal: Boolean): List<Skill> = attempt {
        claude.resolve("skills").listDirectoryEntries().mapNotNull { read(it.resolve(SKILL), it.name, personal) }
    }

    /** With [named] a file can say itself what it is called. */
    private fun commands(all: Path, personal: Boolean, named: Boolean = true): List<Skill> = attempt {
        val files = Files.walk(all, DEPTH).use { files -> files.filter { it.name.endsWith(".md") }.toList() }
        // A directory may be a skill here as well, and what else is in it belongs to that.
        val skills = files.filter { it.name == SKILL }.map { it.parent }.toSet()
        files.filter { it.name == SKILL || it.parent !in skills }.mapNotNull {
            read(it, it.relativeTo(all).invariantSeparatorsPathString.removeSuffix("/$SKILL").removeSuffix(".md").replace('/', ':'), personal, named)
        }
    }

    /**
     * Those of a plugin have its name before their own, which is that of their directory. What they call themselves is only
     * another way to type them, unless the plugin consists of a single skill or names this one in its manifest.
     */
    private fun ofPlugin(plugin: Plugin): List<Skill> {
        val found = plugin.skills.flatMap { attempt { it.listDirectoryEntries() } }
        val skills = found.mapNotNull { read(it.resolve(SKILL), plain(it.name), plugin.personal, named = false) } +
            (plugin.single - found.toSet()).mapNotNull { read(it.resolve(SKILL), plain(it.name), plugin.personal) }
        val commands = plugin.commands.flatMap { place ->
            if (place.isRegularFile()) listOfNotNull(read(place, place.name.removeSuffix(".md"), plugin.personal, named = false))
            else commands(place, plugin.personal, named = false)
        }
        val named = plugin.named.mapNotNull { command ->
            val read = command.file?.let { read(it, command.name, plugin.personal, named = false) ?: return@mapNotNull null }
            Skill(command.name, (command.means ?: read?.means).orEmpty().take(MAX_TEXT), command.hint ?: read?.hint, plugin.personal)
        }
        return (skills + commands + named).map { it.copy(name = "${plugin.name}:${it.name}") }
    }

    /** The skills of the user's claude.ai account, which Claude Code offers like those of a plugin. Of several accounts the one used last counts. */
    private fun fromAccount(home: Path): List<Skill> = attempt {
        val account = home.resolve("skills/synced").listDirectoryEntries().filter { it.resolve("manifest.json").isRegularFile() }
            .maxByOrNull { it.resolve("manifest.json").getLastModifiedTime() }
        account?.listDirectoryEntries().orEmpty().mapNotNull { read(it.resolve(SKILL), "$ACCOUNT:${plain(it.name)}", true, named = false) }
    }

    /** Claude Code writes the name of a directory like this if it is that of a plugin's skill. */
    private fun plain(name: String) = name.replace(Regex("""[^\w-]"""), "-")

    /** Null if it is none, or if only Claude may use it. */
    private fun read(file: Path, defaultName: String, personal: Boolean, named: Boolean = true): Skill? = runCatching {
        if (!file.isRegularFile() || file.fileSize() > MAX_SIZE) return null
        val lines = file.readText().removePrefix("\uFEFF").lines()
        val end = if (lines.first().trim() == "---") lines.drop(1).indexOfFirst { it.trim() == "---" } + 1 else 0
        val about = fields(lines.subList(0, end).drop(1))
        if (about["user-invocable"]?.lowercase() == "false") return null
        val name = about["name"]?.takeIf { named && NAME.matches(it) } ?: defaultName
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

    /** A directory that is not there, or that cannot be read, has nothing. */
    private fun <T> attempt(read: () -> List<T>): List<T> = runCatching(read).getOrDefault(emptyList())

    private val NAME = Regex("""[\w:./-]+""")
    private val FIELD = Regex("""([\w-]+):(?:\s+(.*?))?\s*""")

    /** `>` and `|` only say that the text comes in the next lines. */
    private val BLOCK = Regex("""[>|][+-]?""")
    private const val SKILL = "SKILL.md"
    private const val ACCOUNT = "anthropic-skills"
    private const val DEPTH = 5
    private const val MAX_SIZE = 1_000_000
    private const val MAX_TEXT = 300
}
