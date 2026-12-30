package dev.claudegrid.board

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

/** A command that the manifest of a plugin describes: [file] has its text, unless it stands in the manifest itself. */
internal data class NamedCommand(val name: String, val file: Path?, val means: String?, val hint: String?)

/** A plugin that Claude Code loads: where its skills and commands are. */
internal class Plugin(
    /** Stands before the names of its skills: `/name:skill`. */
    val name: String,
    /** It is on because of the user's own settings, so it is there in every project. */
    val personal: Boolean,
    /** Directories full of skills. */
    val skills: List<Path>,
    /** Directories that are a skill themselves. */
    val single: List<Path>,
    /** Files, and directories full of them. */
    val commands: List<Path>,
    val named: List<NamedCommand>,
)

/**
 * Which plugins a session has that starts in a project, from the files in which Claude Code keeps that
 * (https://code.claude.com/docs/en/plugins-reference). Where the documentation is silent, this does what 2.1.358 did when it
 * was tried. Plugins that only managed settings or a flag of the command switch on are missing, and those from claude.ai.
 */
internal object Plugins {
    /** [root] is that of the repository [project] is in, [home] the user's `.claude`, [plugins] where Claude Code installs them. */
    fun of(project: Path, root: Path, home: Path, plugins: Path): List<Plugin> {
        val claude = project.resolve(".claude")
        // The last one that mentions a plugin counts. Only the local settings are also taken from the root of the repository.
        val settings = listOf(home.resolve(SETTINGS), claude.resolve(SETTINGS), root.resolve(".claude").resolve(LOCAL), claude.resolve(LOCAL)).distinct()
        val switched = settings.flatMapIndexed { at, file ->
            json(file).part("enabledPlugins").entrySet().map { (id, on) -> id to Switch(on == JsonPrimitive(true), at == 0) }
        }.toMap()
        val installed = json(plugins.resolve("installed_plugins.json")).part("plugins")
        val marketplaces = json(plugins.resolve("known_marketplaces.json"))
        // One that no settings mention is off.
        return switched.filterValues { it.on }.mapNotNull { (id, switch) ->
            attempt { installed(id, switch.personal, installed[id] as? JsonArray, marketplaces.part(id.substringAfterLast('@')), project, root) }
        } + (amongSkills(home, true, switched) + if (claude == home) emptyList() else amongSkills(claude, false, switched))
    }

    private class Switch(val on: Boolean, val personal: Boolean)

    private fun installed(id: String, personal: Boolean, installs: JsonArray?, marketplace: JsonObject, project: Path, root: Path): Plugin? {
        val all = installs?.filterIsInstance<JsonObject>().orEmpty()
        // What was installed for another project only is not there, even if the settings of this one ask for it.
        fun of(directory: Path) = all.find { install -> install.text("projectPath")?.let { same(Path.of(it), directory) } == true }
        val install = of(project) ?: of(root) ?: all.find { it.text("projectPath") == null } ?: return null
        val source = marketplace.text("installLocation")?.let(Path::of)
        // What the marketplace says about the plugin adds to its manifest. Older installations have no copy of that.
        val entry = install["entryDeclarations"] as? JsonObject ?: source?.let { entry(it, id.substringBeforeLast('@')) } ?: JsonObject()
        // A marketplace that is a directory on this computer is used as it is; the copy may be old.
        val inPlace = source?.takeIf { marketplace.part("source").text("source") == "directory" }
            ?.let { from -> (entry.text("relativeSource") ?: entry.text("source"))?.let { from.resolve(it).normalize() } }?.takeIf { it.isDirectory() }
        val at = inPlace ?: Path.of(install.text("installPath") ?: return null)
        val manifest = json(at.resolve(MANIFEST))
        return plugin(at, manifest.text("name") ?: id.substringBeforeLast('@'), personal, manifest, entry, isSkill = false)
    }

    private fun entry(marketplace: Path, name: String) =
        (json(marketplace.resolve(".claude-plugin/marketplace.json"))["plugins"] as? JsonArray)?.filterIsInstance<JsonObject>()?.find { it.text("name") == name }

    /** A directory among the skills of [claude] that has a manifest is a plugin, and on unless something says otherwise. */
    private fun amongSkills(claude: Path, personal: Boolean, switched: Map<String, Switch>): List<Plugin> =
        attempt { claude.resolve("skills").listDirectoryEntries().sorted() }.orEmpty().filter { it.resolve(MANIFEST).isRegularFile() }.mapNotNull { at ->
            val manifest = json(at.resolve(MANIFEST))
            val name = manifest.text("name") ?: at.name
            val on = switched["$name@skills-dir"]?.on ?: (manifest["defaultEnabled"] != JsonPrimitive(false))
            if (on) plugin(at, name, personal, manifest, JsonObject(), isSkill = true) else null
        }

    /** [isSkill] if its directory counts as a skill of its own anyway. */
    private fun plugin(at: Path, name: String, personal: Boolean, manifest: JsonObject, entry: JsonObject, isSkill: Boolean): Plugin {
        val usual = at.resolve("skills")
        // Skills that are named add to the usual directory, but commands take its place, unless it is the marketplace that names them.
        val (single, skills) = (listOf(usual) + paths(at, manifest["skills"]) + paths(at, entry["skills"])).distinct().partition { it.resolve(SKILL).isRegularFile() }
        val only = at.takeIf { !isSkill && manifest["skills"] == null && !usual.isDirectory() && it.resolve(SKILL).isRegularFile() }
        val usualCommands = if (manifest["commands"] == null) listOf(at.resolve("commands")) else emptyList()
        return Plugin(
            name, personal, skills, (single + listOfNotNull(only)).distinct(),
            usualCommands + paths(at, manifest["commands"]) + paths(at, entry["commands"]),
            listOf(manifest, entry).flatMap { named(at, it["commands"]) },
        )
    }

    /** One path or several, which have to start with a dot and must not lead out of the plugin. */
    private fun paths(at: Path, value: JsonElement?): List<Path> = (value as? JsonArray ?: listOfNotNull(value)).mapNotNull { path(at, it) }

    private fun path(at: Path, value: JsonElement?): Path? {
        val path = (value as? JsonPrimitive)?.asString?.takeIf { it.startsWith(".") } ?: return null
        return attempt { at.resolve(path).normalize().takeIf { it.startsWith(at.normalize()) } }
    }

    private fun named(at: Path, value: JsonElement?) = (value as? JsonObject)?.entrySet().orEmpty().mapNotNull { (name, about) ->
        (about as? JsonObject)?.let { NamedCommand(name, path(at, it["source"]), it.text("description"), it.text("argumentHint")) }
    }

    /** Also if one of them is written in another case or leads there by a link. */
    private fun same(one: Path, other: Path) = one == other || attempt { Files.isSameFile(one, other) } == true

    private fun json(file: Path): JsonObject =
        attempt { if (file.fileSize() > MAX_SIZE) null else JsonParser.parseString(file.readText().removePrefix("\uFEFF")) as? JsonObject } ?: JsonObject()

    private fun JsonObject.part(name: String) = this[name] as? JsonObject ?: JsonObject()
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.asString

    /** What is not there, or cannot be read, is left out. */
    private fun <T> attempt(read: () -> T): T? = runCatching(read).getOrNull()

    private const val SETTINGS = "settings.json"
    private const val LOCAL = "settings.local.json"
    private const val MANIFEST = ".claude-plugin/plugin.json"
    private const val SKILL = "SKILL.md"
    private const val MAX_SIZE = 10_000_000
}
