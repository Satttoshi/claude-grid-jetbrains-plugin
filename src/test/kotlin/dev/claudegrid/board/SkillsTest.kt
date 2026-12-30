package dev.claudegrid.board

import com.google.gson.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText

class SkillsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val repo: Path by lazy { folder.root.toPath().resolve("weather").also { it.resolve(".git").createDirectories() } }
    private val home: Path by lazy { folder.root.toPath().resolve("home/.claude") }

    private fun write(file: Path, text: String) = file.createParentDirectories().writeText(text.trimIndent())
    private fun found(project: Path = repo) = Skills.of(project, home)

    @Test
    fun `a project without skills has none`() = assertEquals(emptyList<Skill>(), found())

    @Test
    fun `a skill is named by its directory or by itself`() {
        write(repo.resolve(".claude/skills/submit/SKILL.md"), """
            ---
            description: Runs the tests and opens a pull request
            argument-hint: [what to look at]
            ---
            Run the tests.
        """)
        write(repo.resolve(".claude/skills/notes/SKILL.md"), "---\nname: release-notes\n---\n\n# Write down what has changed\nMore.")
        assertEquals(
            listOf(
                Skill("release-notes", "Write down what has changed", null, false),
                Skill("submit", "Runs the tests and opens a pull request", "[what to look at]", false),
            ),
            found(),
        )
    }

    @Test
    fun `a description may be quoted or go over several lines`() {
        write(repo.resolve(".claude/skills/a/SKILL.md"), "---\ndescription: \"Say: \\\"hello\\\"\"\n---\n")
        write(repo.resolve(".claude/skills/b/SKILL.md"), "---\ndescription: >-\n  One line\n  and another\nmodel: opus\n---\n")
        write(repo.resolve(".claude/skills/c/SKILL.md"), "---\r\ndescription: 'It''s fine'\r\n---\r\n")
        assertEquals(listOf("Say: \"hello\"", "One line and another", "It's fine"), found().map { it.means })
    }

    @Test
    fun `what only Claude may use is not offered`() {
        write(repo.resolve(".claude/skills/background/SKILL.md"), "---\nuser-invocable: false\n---\nHow the sensors work.")
        assertEquals(emptyList<Skill>(), found())
    }

    @Test
    fun `commands are named by their path`() {
        write(repo.resolve(".claude/commands/fix.md"), "Fix it.")
        write(repo.resolve(".claude/commands/app/screenshots.md"), "Take pictures.")
        write(repo.resolve(".claude/commands/app/picture.png"), "")
        assertEquals(listOf("app:screenshots", "fix"), found().map { it.name })
    }

    @Test
    fun `of one name the skill counts before the command, and the user's before the project's`() {
        write(repo.resolve(".claude/commands/submit.md"), "The command.")
        write(repo.resolve(".claude/skills/submit/SKILL.md"), "The skill.")
        assertEquals(listOf("The skill."), found().map { it.means })
        write(home.resolve("skills/submit/SKILL.md"), "Mine.")
        assertEquals(listOf(Skill("submit", "Mine.", null, true)), found())
    }

    @Test
    fun `a project within a repository has the skills of the directories above it, but not further up`() {
        write(repo.resolve(".claude/skills/submit/SKILL.md"), "Of the repository.")
        write(repo.resolve("apps/web/.claude/skills/preview/SKILL.md"), "Of the page.")
        write(repo.resolveSibling(".claude/skills/other/SKILL.md"), "Of somebody else.")
        assertEquals(listOf("preview", "submit"), found(repo.resolve("apps/web")).map { it.name })
        assertEquals(listOf("submit"), found().map { it.name })
    }

    // Plugins. What is expected here is what Claude Code 2.1.358 offered for the same files.

    private val plugins: Path by lazy { home.resolve("plugins") }
    private val installs = mutableMapOf<String, String>()

    /** Installs a plugin as Claude Code does, for all projects or for one, and returns where its files are. */
    private fun install(name: String, project: Path? = null, manifest: String? = "{\"name\":\"$name\"}", entry: String = ""): Path {
        val at = plugins.resolve("cache/shop/$name/1.0.0").createDirectories()
        manifest?.let { write(at.resolve(".claude-plugin/plugin.json"), it) }
        installs["$name@shop"] = """[{"scope":"x",${project?.let { "\"projectPath\":${quoted(it)}," }.orEmpty()}"installPath":${quoted(at)}${if (entry.isEmpty()) "" else ",\"entryDeclarations\":$entry"}}]"""
        write(plugins.resolve("installed_plugins.json"), installs.entries.joinToString(",", "{\"version\":2,\"plugins\":{", "}}") { "\"${it.key}\":${it.value}" })
        return at
    }

    private fun quoted(path: Path) = JsonPrimitive("$path").toString()
    private fun skill(at: Path, text: String = "Does it.") = write(at.resolve("SKILL.md"), text)
    private fun switch(file: Path, vararg plugins: Pair<String, Boolean>) =
        write(file, plugins.joinToString(",", "{\"enabledPlugins\":{", "}}") { "\"${it.first}\":${it.second}" })
    private fun switchOn(vararg names: String) = switch(home.resolve("settings.json"), *names.map { "$it@shop" to true }.toTypedArray())
    private fun names(project: Path = repo) = found(project).map { it.name }

    @Test
    fun `skills and commands of a plugin have its name before their own, and come after the others`() {
        val kit = install("kit", manifest = "{\"name\":\"map-kit\"}")
        switchOn("kit")
        write(kit.resolve("skills/setup/SKILL.md"), "---\nname: set-it-up\ndescription: Checks the keys\nargument-hint: [which]\n---\n")
        skill(kit.resolve("skills/version 1.2"))
        skill(kit.resolve("skills/only-claude"), "---\nuser-invocable: false\n---\n")
        skill(kit.resolve("skills/group/too-deep"))
        write(kit.resolve("commands/app/deep/pictures.md"), "Take pictures.")
        skill(kit.resolve("commands/like-a-skill"))
        write(kit.resolve("commands/like-a-skill/notes.md"), "Belongs to it.")
        skill(repo.resolve(".claude/skills/submit"))
        assertEquals(listOf("submit", "map-kit:app:deep:pictures", "map-kit:like-a-skill", "map-kit:setup", "map-kit:version-1-2"), names())
        assertEquals(Skill("map-kit:setup", "Checks the keys", "[which]", true), found().single { it.name == "map-kit:setup" })
    }

    @Test
    fun `a plugin counts only where it is installed and switched on`() {
        val other = folder.root.toPath().resolve("other").createDirectories()
        for ((name, project) in listOf("everywhere" to null, "here" to repo, "there" to other, "off" to null)) skill(install(name, project).resolve("skills/a"))
        assertEquals("no settings mention them", emptyList<String>(), names())
        switchOn("everywhere", "off")
        switch(repo.resolve(".claude/settings.json"), "here@shop" to true, "there@shop" to true, "missing@shop" to true)
        switch(repo.resolve(".claude/settings.local.json"), "off@shop" to false)
        assertEquals(listOf("everywhere:a" to true, "here:a" to false), found().map { it.name to it.personal })
    }

    @Test
    fun `in a directory of a repository only the local settings of its root count`() {
        val web = repo.resolve("apps/web").createDirectories()
        for (name in listOf("shared", "local", "own")) skill(install(name, repo).resolve("skills/a"))
        switch(repo.resolve(".claude/settings.json"), "shared@shop" to true)
        switch(repo.resolve(".claude/settings.local.json"), "local@shop" to true)
        switch(web.resolve(".claude/settings.json"), "own@shop" to true)
        assertEquals(listOf("local:a", "own:a"), names(web))
        assertEquals(listOf("local:a", "shared:a"), names())
    }

    @Test
    fun `a plugin may be a single skill`() {
        skill(install("one"), "---\nname: draw\n---\nDraws.")
        skill(install("nameless"))
        val more = install("more")
        skill(more)
        skill(more.resolve("skills/a"))
        switchOn("one", "nameless", "more")
        assertEquals(listOf("more:a", "nameless:1-0-0", "one:draw"), names())
    }

    @Test
    fun `the manifest can name other places`() {
        val at = install("kit", manifest = """{"name":"kit","skills":["./more","./solo","./skills/usual","../../../elsewhere","bare"],"commands":"./tasks"}""")
        switchOn("kit")
        for (place in listOf("more/a", "skills/usual", "bare/b")) skill(at.resolve(place), "---\nname: other\n---\n")
        skill(at.resolve("solo"), "---\nname: alone\n---\n")
        skill(plugins.resolve("cache/elsewhere/secret"))
        write(at.resolve("tasks/do.md"), "Do it.")
        write(at.resolve("commands/not-looked-at.md"), "They are replaced.")
        assertEquals(listOf("kit:a", "kit:alone", "kit:do", "kit:usual"), names())
    }

    @Test
    fun `the manifest can describe commands itself`() {
        val at = install("kit", manifest = """{"name":"kit","commands":{
            "about":{"source":"./docs/about.md","argumentHint":"[what]"},"hello":{"content":"Say hello.","description":"Says hello"},"gone":{"source":"./gone.md"}}}""")
        switchOn("kit")
        write(at.resolve("docs/about.md"), "---\ndescription: Says what it is\n---\n")
        assertEquals(listOf(Skill("kit:about", "Says what it is", "[what]", true), Skill("kit:hello", "Says hello", null, true)), found())
    }

    @Test
    fun `the marketplace can add to a plugin, with or without a manifest`() {
        val extra = """"skills":["./more"],"commands":["./tasks/do.md"]"""
        write(plugins.resolve("known_marketplaces.json"), """{"shop":{"source":{"source":"github"},"installLocation":${quoted(plugins.resolve("marketplaces/shop"))}}}""")
        write(plugins.resolve("marketplaces/shop/.claude-plugin/marketplace.json"), """{"plugins":[{"name":"old","source":"./old",$extra}]}""")
        for (at in listOf(install("bare", manifest = null, entry = "{$extra}"), install("old"))) {
            skill(at.resolve("skills/a"))
            skill(at.resolve("more/b"))
            write(at.resolve("commands/usual.md"), "Usual.")
            write(at.resolve("tasks/do.md"), "Do it.")
        }
        switchOn("bare", "old")
        assertEquals(listOf("bare:a", "bare:b", "bare:do", "bare:usual", "old:a", "old:b", "old:do", "old:usual"), names())
    }

    @Test
    fun `a marketplace on this computer is used as it is, not the copy`() {
        val shop = folder.root.toPath().resolve("shop")
        write(plugins.resolve("known_marketplaces.json"), """{"shop":{"source":{"source":"directory"},"installLocation":${quoted(shop)}}}""")
        skill(install("kit", entry = """{"relativeSource":"./plugins/kit"}""").resolve("skills/old"))
        switchOn("kit")
        assertEquals("it was removed there", listOf("kit:old"), names())
        skill(shop.resolve("plugins/kit/skills/new"))
        assertEquals(listOf("kit:new"), names())
    }

    @Test
    fun `a directory among the skills can be a plugin`() {
        fun plugin(at: Path, manifest: String) {
            write(at.resolve(".claude-plugin/plugin.json"), manifest)
            skill(at.resolve("skills/a"))
        }
        plugin(home.resolve("skills/kit"), """{"name":"mine"}""")
        plugin(home.resolve("skills/sleeping"), """{"name":"sleeping","defaultEnabled":false}""")
        plugin(repo.resolve(".claude/skills/ours"), "{\"name\":\"ours\"}")
        skill(repo.resolve(".claude/skills/ours"))
        plugin(repo.resolve(".claude/skills/off"), "{\"name\":\"off\"}")
        switch(repo.resolve(".claude/settings.json"), "off@skills-dir" to false)
        assertEquals(listOf("ours" to false, "mine:a" to true, "ours:a" to false), found().map { it.name to it.personal })
    }

    @Test
    fun `skills of the claude ai account are offered like those of a plugin, after all others`() {
        skill(install("zoo").resolve("skills/a"))
        switchOn("zoo")
        val all = home.resolve("skills/synced")
        for ((account, skill) in listOf("one" to "old", "two" to "pdf")) {
            write(all.resolve("$account/manifest.json"), "{}")
            skill(all.resolve("$account/$skill"))
        }
        all.resolve("one/manifest.json").setLastModifiedTime(FileTime.fromMillis(1))
        assertEquals(listOf("zoo:a", "anthropic-skills:pdf").map { Skill(it, "Does it.", null, true) }, found())
    }

    @Test
    fun `files that make no sense are left out`() {
        val at = install("kit", manifest = """{"name":["kit"],"skills":{"a":1},"commands":[1,{}]}""")
        skill(at.resolve("skills/a"))
        switchOn("kit", "")
        assertEquals(listOf("kit:a"), names())
        for (file in listOf("installed_plugins.json", "known_marketplaces.json")) write(plugins.resolve(file), "[")
        write(repo.resolve(".claude/settings.json"), "[]")
        assertEquals(emptyList<String>(), names())
    }
}
