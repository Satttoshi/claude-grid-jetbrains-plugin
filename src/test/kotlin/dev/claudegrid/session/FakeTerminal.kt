package dev.claudegrid.session

import dev.claudegrid.compat.EmbeddedTerminal
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Stands in for the real terminal: records commands and lets tests fire title changes and termination.
 * With [shellKnown] false the shell is reported only by [reportShell], like the real terminal does it a moment later.
 */
class FakeTerminal(
    val workDir: String, val name: String, val env: Map<String, String>, val shellPath: String? = "/bin/zsh",
    private val shellKnown: Boolean = true,
    /** The real terminal waits for its pane then. */
    val seen: Boolean = true,
) : EmbeddedTerminal {
    override val component: JComponent = JPanel()
    override val preferredFocusableComponent: JComponent get() = component

    val commands = mutableListOf<String>()
    var disposed = false
        private set

    private val shellCallbacks = mutableListOf<(String?) -> Unit>()
    private val titleCallbacks = mutableListOf<(String?) -> Unit>()
    private val terminatedCallbacks = mutableListOf<() -> Unit>()

    override fun withShellPath(action: (String?) -> Unit) {
        if (shellKnown) action(shellPath) else shellCallbacks += action
    }

    /** Simulates the shell lookup finishing; like the real terminal, a disposed one never reports. */
    fun reportShell() {
        val pending = shellCallbacks.toList()
        shellCallbacks.clear()
        if (!disposed) pending.forEach { it(shellPath) }
    }

    override fun executeCommand(command: String) {
        commands += command
    }

    /** Prompts pasted into the running claude; refused while [acceptsPrompts] is false. */
    val prompts = mutableListOf<String>()
    var acceptsPrompts = true

    /** The terminal takes a prompt, but Claude never gets it, for example because a dialog is open in the pane. */
    var losesPrompts = false

    /** Called with every prompt that Claude gets. */
    var onPrompt: (String) -> Unit = {}

    override fun sendPrompt(text: String): Boolean {
        if (!acceptsPrompts) return false
        prompts += text
        if (!losesPrompts) onPrompt(text)
        return true
    }

    override fun onTerminated(callback: () -> Unit) {
        terminatedCallbacks += callback
    }

    override fun onApplicationTitleChanged(callback: (String?) -> Unit) {
        titleCallbacks += callback
    }

    /** Simulates Claude Code setting the terminal title (OSC 0). */
    fun setTitle(title: String?) {
        if (!disposed) titleCallbacks.toList().forEach { it(title) }
    }

    /** Simulates the shell exiting by itself. */
    fun terminate() {
        if (!disposed) terminatedCallbacks.toList().forEach { it() }
    }

    override fun dispose() {
        disposed = true
    }
}
