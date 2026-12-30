package dev.claudegrid.board

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import dev.claudegrid.api.GridHttpHandler
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/** The page of the board (board/, built into one file) and the words it exchanges with the plugin (board/src/bridge.ts). */
object BoardPage {
    /** Goes up with every change of what page and plugin say to each other; both sides check it. */
    const val VERSION = 10

    private const val PLACE = "<!--claude-grid-->"

    /** The slides of the agents, from the IDE's own web server. Its port may not be known yet when the page is made. */
    private const val SLIDES = "http://127.0.0.1:*${GridHttpHandler.PREFIX}${GridHttpHandler.SLIDES}"

    /** What the user has pasted, from there as well. */
    private const val PICTURES = "http://127.0.0.1:*${GridHttpHandler.PREFIX}${GridHttpHandler.PICTURES}"

    /** Whatever gets into the page, it cannot send anything, nor load more than the slides and pictures. */
    private const val POLICY =
        "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; font-src data:; img-src $SLIDES $PICTURES; media-src $SLIDES"

    /** The page with what it has to know before it draws anything. [send] is the JavaScript that sends `message` to the plugin. */
    fun html(first: JsonObject, send: String): String {
        val page = checkNotNull(BoardPage::class.java.getResource("/board/index.html")) { "The page of the board is missing in the plugin" }.readText()
        check(PLACE in page) { "The page of the board has no place for the plugin" }
        return page.replace(
            PLACE,
            """<meta http-equiv="Content-Security-Policy" content="$POLICY"><style>$fonts</style>""" +
                "<script>window.claudeGrid={version:$VERSION,first:${inScript(first)},send(message){$send}}</script>",
        )
    }

    /** The script that tells the page [message]. A page that is not there yet asks for what it needs when it is. */
    fun tell(message: JsonObject): String = "window.claudeGrid?.hear?.(${inScript(message)})"

    /** JSON that cannot end the script it stands in. */
    internal fun inScript(json: JsonElement): String = json.toString().replace("<", "\\u003c")

    /** The IDE brings its default fonts along, but only for itself: the browser finds nothing but those of the system. */
    private val fonts: String by lazy {
        listOf(
            Triple("Inter", "400 500", "Inter-Regular.otf"),
            Triple("Inter", "600 700", "Inter-SemiBold.otf"),
            Triple("JetBrains Mono", "400", "JetBrainsMono-Regular.ttf"),
        ).mapNotNull { (family, weight, name) ->
            val file = Path.of(System.getProperty("java.home"), "lib", "fonts", name).takeIf { Files.isRegularFile(it) } ?: return@mapNotNull null
            val data = Base64.getEncoder().encodeToString(Files.readAllBytes(file))
            "@font-face{font-family:'$family';font-weight:$weight;src:url(data:font/${name.substringAfterLast('.')};base64,$data)}"
        }.joinToString("")
    }
}
