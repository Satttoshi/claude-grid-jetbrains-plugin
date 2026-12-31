package dev.claudegrid.board

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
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
import dev.claudegrid.session.ClaudeGridListener
import dev.claudegrid.session.ClaudeSession
import dev.claudegrid.session.ClaudeSessionManager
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
 * that is done when the board is seen for the first time. [leave] goes back to the pane the user came from, [showPane] brings
 * the pane of a task to the front, with the focus or without. [present] makes room for the slides of a task, or gives it back.
 */
class BoardPanel(
    private val project: Project,
    private val leave: () -> Unit,
    private val showPane: (ClaudeSession, Boolean) -> Unit,
    private val present: (Boolean) -> Unit,
) : JPanel(BorderLayout()), Disposable {
    private val focusManager = IdeFocusManager.getInstance(project)
    private val manager = ClaudeSessionManager.getInstance(project)
    private val board = BoardManager.getInstance(project)
    private val tasks = BoardTasks.getInstance(project)
    private val publisher get() = project.messageBus.syncPublisher(ClaudeGridListener.TOPIC)
    private var look = BoardLook.of(colours())
    private var browser: BoardBrowser? = null

    /** The page is drawn and listens. */
    private var ready = false
    private var focusWhenReady = false

    /** The tasks as the page knows them. */
    private var told: JsonObject? = null

    /** When the user went back to the pane they came from. That does not choose its task. */
    private var leftAt = 0L

    @Volatile
    private var gone = false

    /** Only for a browser that is slow to start; usually the page is there before it could be read. */
    private val loading = Timer(LOADING_DELAY) { if (!ready) add(line("Loading the board…"), BorderLayout.NORTH).also { revalidate() } }

    /** After a change, when everything has reached its place: until then the old picture may still be seen in places. */
    private val redraw = Timer(MOVE_TIME) { browser?.redraw() }.apply { isRepeats = false }

    init {
        background = colours().panel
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
            followTasks()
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

    /** Opens the task the page calls [name]. */
    fun choose(name: String) {
        board.open = tasks.keyOf(name)
        tell("chosen") { addProperty("key", name) }
    }

    private fun first() = JsonObject().apply {
        add("look", look)
        told = tasks.picture()
        add("state", told)
        add("drafts", JsonObject().apply { board.drafts.forEach { (field, text) -> addProperty(field, text) } })
        addProperty("open", board.open)
        add("buttons", GSON.toJsonTree(board.buttons))
    }

    private fun hear(text: String) {
        val message = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
        if (message == null || message["version"]?.asInt != BoardPage.VERSION) return LOG.warn("The page of the board sent something unknown")
        redraw.restart()
        fun word(name: String) = message[name]?.takeIf { it.isJsonPrimitive }?.asString
        // What has a number wants an answer.
        if (word("do") == "picture") return tasks.addPicture(word("data").orEmpty()) { name, refusal ->
            if (!gone) answer(message["id"], refusal) { name?.let { addProperty("picture", it) } }
        }
        if (word("do") == "archive") return tasks.archive { all, refusal -> if (!gone) answer(message["id"], refusal) { all?.let { add("archive", it) } } }
        message["id"]?.let { id -> return tasks.ask(message) { refusal -> if (!gone) answer(id, refusal) } }
        when (word("do")) {
            "ready" -> {
                ready = true
                loading.stop()
                (layout as BorderLayout).getLayoutComponent(BorderLayout.NORTH)?.let { remove(it); revalidate() }
                // The look may have changed while the page was loading.
                tell("look") { add("look", look) }
                tellTasks()
                tellSeen()
                tellSkills()
                if (focusWhenReady) tell("focus")
                focusWhenReady = false
            }
            "leave" -> {
                leftAt = System.currentTimeMillis()
                leave()
            }
            "present" -> present(message["on"]?.asBoolean == true)
            "skills" -> tellSkills()
            "drop" -> tasks.dropPictures(word("text").orEmpty())
            // Nothing but a web address: the text it stands in comes from an agent.
            "browse" -> word("url")?.takeIf { WEB.matches(it) }?.let(board.browse)
            "still" -> board.still = message["on"]?.asBoolean != false
            "buttons" -> board.buttons = message["buttons"]?.asJsonArray?.map { GSON.fromJson(it, OwnButton::class.java) } ?: return
            "open" -> board.open = word("key")?.let(tasks::keyOf)
            "draft" -> {
                // The name of the field, and of the task it belongs to.
                val (field, task) = (word("name") ?: return).split(' ', limit = 2).let { it[0] to it.getOrNull(1)?.split(' ', limit = 2) }
                val key = task?.let { listOf(tasks.keyOf(it[0])) + it.drop(1) }.orEmpty()
                val name = (listOf(field) + key).joinToString(" ")
                val before = name in board.drafts
                board.saveDraft(name, word("text").orEmpty())
                if (field == "answer") task?.let { tasks.sessionOf(it[0]) }?.let(manager::attend)
                // Auto mode leaves a task alone while its text is being changed.
                if (board.auto && (name in board.drafts) != before) tasks.refresh()
            }
            "point" -> publisher.sessionPointedAt(word("key")?.let(tasks::sessionOf))
            "show" -> tasks.sessionOf(word("key") ?: return)?.let { showPane(it, message["focus"]?.asBoolean == true) }
        }
    }

    private fun tell(what: String, more: JsonObject.() -> Unit = {}) {
        if (!ready) return
        browser?.run(BoardPage.tell(JsonObject().apply { addProperty("is", what); more() }))
        redraw.restart()
    }

    private fun answer(id: JsonElement, refusal: String?, more: JsonObject.() -> Unit = {}) = tell("answer") {
        add("id", id)
        add("answer", JsonObject().apply {
            addProperty("ok", refusal == null)
            refusal?.let { addProperty("error", it) }
            more()
        })
    }

    private fun tellSeen() {
        if (gone || project.isDisposed) return
        // While nobody sees the board, questions have to be asked where they can be answered.
        manager.questionsAnsweredOnBoard = ready && isShowing
        if (isShowing) tasks.refresh() else publisher.sessionPointedAt(null)
        tell("seen") { addProperty("seen", isShowing) }
    }

    private fun followTasks() {
        project.messageBus.connect(this).subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun tasksChanged() {
                // The colours are read together with the list.
                updateLook()
                tellTasks()
            }

            override fun paneEntered(session: ClaudeSession) {
                if (System.currentTimeMillis() - leftAt > LEAVE_TIME) tasks.taskOf(session)?.let(::choose)
            }
        })
        tasks.refresh()
    }

    private fun tellTasks() {
        val now = tasks.picture()
        if (!ready || now == null || now == told) return
        told = now
        tell("state") { add("state", now) }
    }

    private fun tellSkills() {
        val start = Path.of(project.basePath ?: return)
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val skills = Skills.of(start, Skills.home)
            application.invokeLater({ tell("skills") { add("skills", GSON.toJsonTree(skills)) } }, { gone })
        }
    }

    private fun followLook() {
        val connection = ApplicationManager.getApplication().messageBus.connect(this)
        connection.subscribe(LafManagerListener.TOPIC, LafManagerListener { updateLook() })
        connection.subscribe(EditorColorsManager.TOPIC, EditorColorsListener { updateLook() })
        connection.subscribe(UISettingsListener.TOPIC, UISettingsListener { updateLook() })
    }

    private fun colours() = BoardColours.ofTheme().with(tasks.colours)

    private fun updateLook() {
        val now = BoardLook.of(colours())
        if (now == look) return
        look = now
        background = colours().panel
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
        redraw.stop()
        // The tool window goes after the project. Then nobody listens any more, and the sessions let go of their questions.
        if (project.isDisposed) return
        manager.questionsAnsweredOnBoard = false
        publisher.sessionPointedAt(null)
    }

    private companion object {
        val LOG = logger<BoardPanel>()
        val GSON = Gson()
        val WEB = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

        /** In milliseconds. */
        const val LOADING_DELAY = 300

        /** The longest movement of the page and a little more, in milliseconds. */
        const val MOVE_TIME = 600

        /** How long it takes at most until the pane has the focus, in milliseconds. */
        const val LEAVE_TIME = 500L
    }
}
