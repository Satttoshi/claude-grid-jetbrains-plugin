package dev.claudegrid.board

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.awt.Color
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

/**
 * What belongs to one project, from `.claude-grid/board.json`: where the task list is, a Markdown file with what every agent
 * is told, another one with what its reports have to be like, and colours. Nothing in it can start anything. The files have to be in the project, since the board writes there.
 */
class BoardSettings(
    val settingsFile: Path,
    val tasks: Path,
    val instructions: Path,
    val report: Path,
    private val colours: Map<Boolean, Map<String, Color>> = emptyMap(),
    /** What is wrong with the settings. Until it is put right, nothing is read or written. */
    val problem: String? = null,
) {
    /** By the names of [BoardColours.byName]. */
    fun colours(dark: Boolean): Map<String, Color> = colours[dark].orEmpty()

    companion object {
        private const val FOLDER = ".claude-grid"
        const val FILE = "$FOLDER/board.json"

        fun read(root: Path): BoardSettings {
            val file = root.resolve(FILE)
            val usual = BoardSettings(file, root.resolve("$FOLDER/TASKS.md"), root.resolve("$FOLDER/instructions.md"), root.resolve("$FOLDER/report.md"))
            return try {
                val json = try {
                    JsonParser.parseString(Files.readString(file)) as? JsonObject ?: throw BoardProblem("it is no JSON object")
                } catch (_: NoSuchFileException) {
                    JsonObject()
                }
                BoardSettings(
                    file,
                    inside(root, json.text("tasks")?.let(root::resolve) ?: usual.tasks),
                    inside(root, json.text("instructions")?.let(root::resolve) ?: usual.instructions),
                    inside(root, json.text("report")?.let(root::resolve) ?: usual.report),
                    mapOf(true to json.colours("dark"), false to json.colours("light")),
                )
            } catch (e: Exception) {
                BoardSettings(file, usual.tasks, usual.instructions, usual.report, problem = "$FILE cannot be used: ${e.message ?: e.javaClass.simpleName}.")
            }
        }

        private fun JsonObject.text(name: String): String? = get(name)?.let {
            it.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotBlank) ?: throw BoardProblem("\"$name\" has to be the path of a file")
        }

        private fun JsonObject.colours(theme: String): Map<String, Color> {
            val all = (get("colours") as? JsonObject)?.get(theme) as? JsonObject ?: return emptyMap()
            return all.entrySet().associate { (name, value) ->
                val hex = value.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                if (!Regex("#[0-9a-fA-F]{6}").matches(hex)) throw BoardProblem("the colour \"$name\" has to look like #3871e1")
                name to Color.decode(hex)
            }
        }

        /** The settings come with the project, so they must not lead anywhere else, not through a link either. */
        private fun inside(root: Path, file: Path): Path {
            val path = file.normalize()
            if (!path.fileName.toString().endsWith(".md", ignoreCase = true)) throw BoardProblem("${path.fileName} is no Markdown file")
            val there = generateSequence(path) { it.parent }.first { Files.exists(it) }
            if (!path.startsWith(root.normalize()) || !there.toRealPath().startsWith(root.toRealPath())) {
                throw BoardProblem("${path.fileName} is not in the project")
            }
            return path
        }
    }
}
