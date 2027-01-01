package dev.claudegrid.compat

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.terminal.TerminalTitle
import com.intellij.terminal.TerminalTitleListener
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTab
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import com.intellij.terminal.frontend.view.TerminalAllowedActionsProvider
import com.intellij.terminal.frontend.view.TerminalViewSessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.logger
import org.jetbrains.plugins.terminal.TerminalProjectOptionsProvider
import javax.swing.JComponent

/**
 * The only place that touches the terminal plugin API (Reworked Terminal, 2026.2, all @ApiStatus.Experimental).
 * See plan.md "Decisions log" for why this API was chosen.
 */
object TerminalCompat {
    /**
     * The platform starts the shell only once the terminal is seen, so that it begins with the size of its pane. With [seen]
     * off nobody can tell when that will be, so it starts at once, with a size of its own.
     */
    fun create(project: Project, workDir: String, name: String, env: Map<String, String>, seen: Boolean): EmbeddedTerminal {
        val manager = TerminalToolWindowTabsManager.getInstance(project)
        val tab = manager.createTabBuilder()
            .workingDirectory(workDir)
            .tabName(name)
            .envVariables(env)
            .requestFocus(false)
            .deferSessionStartUntilUiShown(seen)
            .closeOnProcessTermination(false)
            .createTab()
        // Removes the tab from the Terminal tool window but keeps the process alive; tab.content owns the lifetime.
        manager.detachTab(tab)
        return ReworkedTerminal(tab, project).also { if (!seen) it.tellSizeOnceRunning() }
    }

    /**
     * The shell new terminal tabs start (Settings | Tools | Terminal | Shell path), or null if it cannot be told.
     * Must not be called on the EDT: the platform looks up the default shell in a blocking way.
     */
    internal fun shellPath(project: Project): String? = try {
        TerminalProjectOptionsProvider.getInstance(project).shellPath
    } catch (e: Exception) {
        if (e is ControlFlowException || e is CancellationException) throw e
        LOG.debug("Cannot read the terminal's shell path", e)
        null
    }

    private val LOG = logger<TerminalCompat>()
}

/** A terminal embedded in a grid pane. An interface so tests can substitute a fake for the real terminal. */
interface EmbeddedTerminal : Disposable {
    /** Re-parent this freely (layout changes); never recreate the terminal just to move it. */
    val component: JComponent
    val preferredFocusableComponent: JComponent

    /**
     * Calls [action] on the EDT with the shell this terminal runs (may carry arguments), or null if unknown; it
     * decides how commands are spelled. Finding it out takes a moment off the EDT, so the call may come later, and
     * never if the terminal is disposed first.
     */
    fun withShellPath(action: (String?) -> Unit)

    /** Queued until the shell has started. */
    fun executeCommand(command: String)

    /**
     * Pastes [text] into the running program and submits it. Returns false, without sending anything, if the program
     * does not accept pasted text right now.
     */
    fun sendPrompt(text: String): Boolean

    /** Called on the EDT when the shell process exits by itself (not when we dispose it). */
    fun onTerminated(callback: () -> Unit)

    /**
     * Called on the EDT with the title the running program sets via OSC 0/2 (e.g. Claude Code's "✳ <topic>").
     * Stops when this terminal is disposed.
     */
    fun onApplicationTitleChanged(callback: (String?) -> Unit)
}

private class ReworkedTerminal(private val tab: TerminalToolWindowTab, private val project: Project) : EmbeddedTerminal {
    override val component: JComponent get() = tab.view.component
    override val preferredFocusableComponent: JComponent get() = tab.view.preferredFocusableComponent

    override fun withShellPath(action: (String?) -> Unit) {
        tab.view.coroutineScope.launch {
            val path = withContext(Dispatchers.IO) { TerminalCompat.shellPath(project) }
            withContext(Dispatchers.EDT) { action(path) }
        }
    }

    /**
     * The platform tells the shell about the size of the pane whenever that changes, but forgets it while the shell is not there
     * yet. A pane that came up in that moment would keep the wrong size, so the change is made once more.
     */
    fun tellSizeOnceRunning() {
        tab.view.coroutineScope.launch(Dispatchers.EDT + ModalityState.any().asContextElement()) {
            tab.view.sessionState.first { it != TerminalViewSessionState.NotStarted }
            val component = tab.view.component
            val size = component.size
            // Without a size it has not been in a pane yet, and gets one there.
            if (size.width == 0 || size.height <= 1) return@launch
            // The size is read when the change is reported, which is after this, so nobody sees the smaller one.
            component.setSize(size.width, size.height - 1)
            component.validate()
            component.size = size
            component.validate()
        }
    }

    override fun executeCommand(command: String) {
        tab.view.createSendTextBuilder().shouldExecute().send(command)
    }

    override fun sendPrompt(text: String): Boolean =
        tab.view.createSendTextBuilder().requireBracketedPasteMode().shouldExecute().trySend(text)

    override fun onTerminated(callback: () -> Unit) {
        tab.view.coroutineScope.launch(Dispatchers.EDT) {
            tab.view.sessionState.first { it == TerminalViewSessionState.Terminated }
            callback()
        }
    }

    override fun onApplicationTitleChanged(callback: (String?) -> Unit) {
        tab.view.title.addTitleListener(object : TerminalTitleListener {
            override fun onTitleChanged(terminalTitle: TerminalTitle) {
                val value = terminalTitle.applicationTitle
                ApplicationManager.getApplication().invokeLater { callback(value) }
            }
        }, this)
    }

    override fun dispose() {
        // Cancels the terminal's coroutine scope, which terminates the shell and everything running in it.
        Disposer.dispose(tab.content)
    }
}

/** Lets our shortcuts work while a terminal has focus ("Override IDE shortcuts" is on by default). */
class ClaudeGridTerminalAllowedActions : TerminalAllowedActionsProvider {
    override fun getActionIds(): List<String> = listOf(
        "ClaudeGrid.NewSession",
        "ClaudeGrid.CloseSession",
        "ClaudeGrid.ReloadSession",
        "ClaudeGrid.ToggleMaximize",
        "ClaudeGrid.Minimize",
        "ClaudeGrid.ToggleDone",
        "ClaudeGrid.ToggleFavorite",
        "ClaudeGrid.FocusNext",
        "ClaudeGrid.FocusPrevious",
        "ClaudeGrid.MovePaneForward",
        "ClaudeGrid.MovePaneBackward",
        "ClaudeGrid.OpenGrid",
        "ClaudeGrid.ReopenClosed",
        "ClaudeGrid.ToggleBoard",
    )
}
