package dev.claudegrid.board

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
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
}
