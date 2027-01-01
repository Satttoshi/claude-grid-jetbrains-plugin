package dev.claudegrid.session

import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** The command typed into a pane's shell is spelled for that shell. */
class LaunchCommandTest : BasePlatformTestCase() {
    private lateinit var manager: ClaudeSessionManager
    private val terminals = mutableListOf<FakeTerminal>()
    private var shellPath: String? = "/bin/zsh"
    private var shellKnown = true

    override fun setUp() {
        super.setUp()
        manager = ClaudeSessionManager.getInstance(project)
        manager.terminalFactory = { _, workDir, name, env, seen -> FakeTerminal(workDir, name, env, shellPath, shellKnown, seen).also { terminals += it } }
    }

    override fun tearDown() {
        try {
            manager.sessions.toList().forEach { ConversationTracker.forget(it.id); manager.close(it) }
            manager.clearClosed()
        } finally {
            super.tearDown()
        }
    }

    /** The command a reloaded (i.e. resumed) session runs in a terminal with the given shell. */
    private fun resumeCommand(shell: String): String {
        shellPath = shell
        manager.reload(manager.createSession())
        return terminals.last().commands.single()
    }

    fun `test resume in a posix shell falls back with the or operator`() {
        val id = Regex("--resume (\\S+)").find(resumeCommand("/bin/zsh"))!!.groupValues[1]
        val settings = "'" + ConversationTracker.settingsFile + "'"
        assertEquals(
            "claude --settings $settings --resume $id || claude --settings $settings --session-id $id",
            terminals.last().commands.single(),
        )
    }

    fun `test resume in Windows PowerShell does not use the or operator`() {
        val command = resumeCommand("powershell.exe")
        val id = Regex("--resume (\\S+?);").find(command)!!.groupValues[1]
        val settings = "'" + ConversationTracker.settingsFile + "'"
        assertEquals(
            "claude --settings $settings --resume $id; if (-not \$?) { claude --settings $settings --session-id $id }",
            command,
        )
    }

    fun `test the command waits until the terminal reports its shell`() {
        shellKnown = false
        shellPath = "powershell.exe"
        val session = manager.createSession()
        assertEmpty(terminals.last().commands)

        terminals.last().reportShell()
        assertEquals(
            "claude --settings '${ConversationTracker.settingsFile}' --session-id ${session.id}",
            terminals.last().commands.single(),
        )
    }

    fun `test a session closed before its shell is known runs nothing`() {
        shellKnown = false
        val session = manager.createSession()
        manager.close(session)
        terminals.last().reportShell()
        assertEmpty(terminals.last().commands)
    }

    fun `test resume in cmd quotes with double quotes`() {
        val command = resumeCommand("cmd.exe")
        assertTrue(command, command.startsWith("claude --settings \"${ConversationTracker.settingsFile}\" --resume "))
        assertTrue(command, " || " in command)
    }
}
