package dev.claudegrid.board

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.ide.BrowserUtil
import com.intellij.ide.ui.LafManagerListener
import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.KeyboardFocusManager
import java.awt.event.HierarchyEvent
import java.awt.event.KeyEvent
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * The board: a web page in the IDE's browser, or one line that says why there is none. Creating it starts the browser, so
 * that is done when the board is seen for the first time. [leave] goes back to the pane the user came from.
 */
class BoardPanel(private val project: Project, private val leave: () -> Unit) : JPanel(BorderLayout()), Disposable {
    private val focusManager = IdeFocusManager.getInstance(project)
    private val board = BoardManager.getInstance(project)
    private var look = BoardLook.ofTheme()
    private var browser: BoardBrowser? = null

    /** The page is drawn and listens. */
    private var ready = false
    private var focusWhenReady = false

    @Volatile
    private var gone = false

    /** Only for a browser that is slow to start; usually the page is there before it could be read. */
    private val loading = Timer(LOADING_DELAY) { if (!ready) add(line("Loading the board…"), BorderLayout.NORTH).also { revalidate() } }

    init {
        background = BoardColours.ofTheme().panel
        val browsers = BoardBrowsers.getInstance()
        val whyNot = if (browsers == null) BoardBrowsers.MISSING else browsers.whyNot()
        if (browsers == null || whyNot != null) {
            add(line(whyNot.orEmpty()), BorderLayout.CENTER)
        } else {
            browser = browsers.create(background, { send -> BoardPage.html(first(), send) }, ::hear).also {
                Disposer.register(this, it)
                add(it.component, BorderLayout.CENTER)
            }
            loading.isRepeats = false
            loading.start()
            followLook()
            addHierarchyListener { if (it.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) tellSeen() }
        }
    }

    val hasFocus: Boolean
        get() = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner?.let { SwingUtilities.isDescendingFrom(it, this) } == true

    /** Null if there is only the line that says why there is no board. */
    val focusTarget: JComponent? get() = browser?.component

    /** The user comes here with the keys: the open task, or else the first one, gets the cursor. */
    fun focusPage() {
        focusManager.requestFocus(focusTarget ?: return, true)
        if (ready) tell("focus") else focusWhenReady = true
    }

    /**
     * Escape belongs to the page, which closes what is open there or asks to [leave]. The tool window would go to the
     * editor on top of that.
     */
    override fun processKeyBinding(ks: KeyStroke, e: KeyEvent, condition: Int, pressed: Boolean): Boolean =
        (ks.keyCode == KeyEvent.VK_ESCAPE && ks.modifiers == 0) || super.processKeyBinding(ks, e, condition, pressed)

    private fun first() = JsonObject().apply {
        add("look", look)
        add("drafts", JsonObject().apply { board.drafts.forEach { (field, text) -> addProperty(field, text) } })
        addProperty("open", board.open)
        add("buttons", GSON.toJsonTree(board.buttons))
    }

    private fun hear(text: String) {
        val message = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
        if (message == null || message["version"]?.asInt != BoardPage.VERSION) return LOG.warn("The page of the board sent something unknown")
        fun word(name: String) = message[name]?.takeIf { it.isJsonPrimitive }?.asString
        when (word("do")) {
            "ready" -> {
                ready = true
                loading.stop()
                (layout as BorderLayout).getLayoutComponent(BorderLayout.NORTH)?.let { remove(it); revalidate() }
                // The look may have changed while the page was loading.
                tell("look") { add("look", look) }
                tellSeen()
                tellSkills()
                if (focusWhenReady) tell("focus")
                focusWhenReady = false
            }
            "leave" -> leave()
            "skills" -> tellSkills()
            // Nothing but a web address: the text it stands in comes from an agent.
            "browse" -> word("url")?.takeIf { WEB.matches(it) }?.let { BrowserUtil.browse(it) }
            "still" -> board.still = message["on"]?.asBoolean != false
            "buttons" -> board.buttons = message["buttons"]?.asJsonArray?.map { GSON.fromJson(it, OwnButton::class.java) } ?: return
            "open" -> board.open = word("key")
            "draft" -> board.saveDraft(word("name") ?: return, word("text").orEmpty())
            // The tasks are still invented and have no panes of their own.
            "show" -> if (message["focus"]?.asBoolean == true) leave()
        }
    }

    private fun tell(what: String, more: JsonObject.() -> Unit = {}) {
        if (ready) browser?.run(BoardPage.tell(JsonObject().apply { addProperty("is", what); more() }))
    }

    private fun tellSeen() = tell("seen") { addProperty("seen", isShowing) }

    private fun tellSkills() {
        val start = Path.of(project.basePath ?: return)
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val home = System.getenv("CLAUDE_CONFIG_DIR")?.let(Path::of) ?: Path.of(System.getProperty("user.home"), ".claude")
            val skills = Skills.of(start, home)
            application.invokeLater({ tell("skills") { add("skills", GSON.toJsonTree(skills)) } }, { gone })
        }
    }

    private fun followLook() {
        val connection = ApplicationManager.getApplication().messageBus.connect(this)
        connection.subscribe(LafManagerListener.TOPIC, LafManagerListener { updateLook() })
        connection.subscribe(EditorColorsManager.TOPIC, EditorColorsListener { updateLook() })
        connection.subscribe(UISettingsListener.TOPIC, UISettingsListener { updateLook() })
    }

    private fun updateLook() {
        val now = BoardLook.ofTheme()
        if (now == look) return
        look = now
        background = BoardColours.ofTheme().panel
        browser?.setBackground(background)
        tell("look") { add("look", look) }
    }

    private fun line(text: String) = JBLabel(text, SwingConstants.CENTER).apply {
        foreground = UIUtil.getContextHelpForeground()
        border = JBUI.Borders.empty(12)
        setAllowAutoWrapping(true)
    }

    override fun dispose() {
        gone = true
        loading.stop()
    }

    private companion object {
        val LOG = logger<BoardPanel>()
        val GSON = Gson()
        val WEB = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

        /** In milliseconds. */
        const val LOADING_DELAY = 300
    }
}
