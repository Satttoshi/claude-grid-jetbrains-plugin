package dev.claudegrid.board

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.awt.Color
import javax.swing.JComponent
import javax.swing.JPanel

/** Stands in for the IDE's browser: tests play the page. */
class FakeBrowser(val page: String, private val hear: (String) -> Unit) : BoardBrowser {
    override val component: JComponent = JPanel()
    var disposed = false
        private set

    /** What the plugin told the page. */
    val told = mutableListOf<JsonObject>()

    override fun setBackground(color: Color) = Unit

    override fun run(script: String) {
        told += JsonParser.parseString(script.substringAfter("(").removeSuffix(")")).asJsonObject
    }

    var redrawn = 0
        private set

    override fun redraw() {
        redrawn++
    }

    fun say(json: String) = hear(json)

    override fun dispose() {
        disposed = true
    }
}

class FakeBrowsers(private val whyNot: String? = null) : BoardBrowsers {
    val made = mutableListOf<FakeBrowser>()

    override fun whyNot() = whyNot
    override fun create(background: Color, page: (send: String) -> String, hear: (String) -> Unit): BoardBrowser =
        FakeBrowser(page("send(message)"), hear).also { made += it }
}
