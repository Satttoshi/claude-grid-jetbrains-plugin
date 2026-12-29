package dev.claudegrid.board

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import java.awt.Color
import javax.swing.JComponent

/** The browser that shows the page of the board. An interface so tests can do without a real one. */
interface BoardBrowser : Disposable {
    val component: JComponent

    /** The colour behind the page, seen until it has drawn itself. */
    fun setBackground(color: Color)

    /** Runs [script] in the page. */
    fun run(script: String)

    /** Draws all of it again. While the IDE is busy, it loses parts of what the browser has drawn. */
    fun redraw()
}

/**
 * Makes the browsers. An application service that only exists if the IDE's browser plugin (JCEF) is there; its
 * implementation in `compat/` is the only place that touches JCEF.
 */
interface BoardBrowsers {
    /** Why this IDE cannot show the board, in one sentence, or null if it can. */
    fun whyNot(): String?

    /**
     * Loads [page], which gets the JavaScript that sends the variable `message` to the plugin. What the page sends goes
     * to [hear], on the EDT.
     */
    fun create(background: Color, page: (send: String) -> String, hear: (String) -> Unit): BoardBrowser

    companion object {
        const val MISSING = "The board needs the plugin “Web Browser (JCEF)”, which is switched off or missing in this IDE."

        fun getInstance(): BoardBrowsers? = ApplicationManager.getApplication().getService(BoardBrowsers::class.java)
    }
}
