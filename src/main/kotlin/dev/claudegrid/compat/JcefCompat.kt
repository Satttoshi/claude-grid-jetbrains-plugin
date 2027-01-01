package dev.claudegrid.compat

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.util.Disposer
import com.intellij.ui.ColorUtil
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefAppRequiredArgumentsProvider
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefBrowserBase
import com.intellij.ui.jcef.JBCefJSQuery
import dev.claudegrid.board.BoardBrowser
import dev.claudegrid.board.BoardBrowsers
import java.awt.Color
import javax.swing.JComponent

/** The only place that touches the IDE's browser. Registered in claude-grid-jcef.xml, i.e. only where there is one. */
internal class JcefBoardBrowsers : BoardBrowsers {
    override fun whyNot(): String? =
        if (JBCefApp.isSupported()) null else "The board needs the IDE's built-in browser (JCEF), which does not run on this computer."

    override fun create(background: Color, page: (send: String) -> String, hear: (String) -> Unit): BoardBrowser =
        JcefBoardBrowser(background, page, hear)
}

/**
 * Lets the IDE's browser decode films itself. On a Mac it gives them to the system, which fails at some VP9 films right after
 * their first frame (`DecoderStatus::104`, seen in 2026.3.2), and by then the browser does not try another decoder any more.
 * There is no switch for a single page, so this counts for the whole IDE, from its next start on. Registered for macOS only.
 */
internal class FilmsWithoutHardware : JBCefAppRequiredArgumentsProvider {
    override val options: List<String> get() = listOf("--disable-accelerated-video-decode")
}

private class JcefBoardBrowser(background: Color, page: (send: String) -> String, hear: (String) -> Unit) : BoardBrowser {
    private val browser = JBCefBrowser.createBuilder().setWindowlessFramerate(FRAME_RATE).build()
    private val query = JBCefJSQuery.create(browser as JBCefBrowserBase)

    override val component: JComponent get() = browser.component

    init {
        Disposer.register(this, browser)
        Disposer.register(browser, query)
        setBackground(background)
        var first = true
        query.addHandler { message ->
            // The browser forgets the rate it was created with (seen in 2026.2.3) and draws 30 frames a second, which is too
            // few for soft movement. It can be told again once the page is there.
            if (first) browser.cefBrowser.setWindowlessFrameRate(FRAME_RATE)
            first = false
            ApplicationManager.getApplication().invokeLater({ if (!browser.isDisposed) hear(message) }, ModalityState.any())
            null
        }
        browser.loadHTML(page(query.inject("message")))
    }

    override fun setBackground(color: Color) {
        browser.component.background = color
        browser.setPageBackgroundColor("#" + ColorUtil.toHex(color))
    }

    override fun run(script: String) = browser.cefBrowser.executeJavaScript(script, null, 0)

    override fun redraw() = browser.cefBrowser.invalidate()

    override fun dispose() = Unit

    private companion object {
        const val FRAME_RATE = 60
    }
}
