package dev.claudegrid.session

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.intellij.openapi.project.Project
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.UUID

/**
 * What a worker shows with its report, to be looked through before it is accepted. The files are copies made at that moment,
 * so they show what was reported, whatever happens to the originals afterwards.
 */
data class Slides(
    /** The folder of the files, below [SlideFiles.root]. Nobody can guess it, so whoever knows it may see them. */
    val folder: String,
    val slides: List<Slide>,
) {
    fun toJson(): String = GSON.toJson(this)

    companion object {
        private val GSON = Gson()

        /** Null if [json] is not what [toJson] has written. */
        fun of(json: String?): Slides? = json?.let { runCatching { GSON.fromJson(it, Slides::class.java) }.getOrNull() }
    }
}

data class Slide(val title: String, val text: String?, val show: List<Exhibit>)

enum class ExhibitKind(val endings: List<String>) {
    PICTURE(listOf("png", "jpg", "jpeg", "webp", "gif", "svg")),
    SOUND(listOf("wav", "mp3", "ogg", "oga", "opus", "flac")),
    FILM(listOf("webm")),
}

/** A file on a slide, and [before], the same as it was before the change. Both are names in the folder of the slides. */
data class Exhibit(val kind: ExhibitKind, val file: String, val before: String?, val caption: String?)

/** What is wrong with the slides, in words that help the agent to put it right. */
class SlideProblem(message: String) : Exception(message)

/** Checks and keeps the files of [Slides]. Blocking, so not for the EDT. */
object SlideFiles {
    const val MAX_SLIDES = 15
    const val MAX_EXHIBITS = 6
    private const val MAX_TITLE = 120
    private const val MAX_TEXT = 1500
    private const val MAX_CAPTION = 300
    private const val MAX_FILE = 50 * 1024 * 1024L
    private const val MAX_ALL = 300 * 1024 * 1024L

    /** Files that nothing refers to may belong to a report that is just being made. */
    private const val GRACE_TIME = 10 * 60 * 1000L

    val root: Path by lazy { ConversationTracker.root.resolve("slides") }
    private val PLACE = Regex("[\\w-]+/[0-9a-f-]{36}/\\d+\\.[a-z0-9]+")

    /** The name of the folder that holds the slides of [project]. */
    fun placeOf(project: Project): String = project.locationHash.replace(Regex("[^\\w-]"), "-")

    /** The file at [place], as in `<Slides.folder>/<Exhibit.file>`, or null if it is none of these files. */
    fun find(place: String): Path? = if (PLACE.matches(place)) root.resolve(place).takeIf { Files.isRegularFile(it) } else null

    /**
     * Reads what an agent has handed in as [wanted] (the format is in the tool `report_result`) and copies its files into a new
     * folder in [project] (see [placeOf]). A relative path starts at [workDir].
     *
     * @throws SlideProblem naming everything that is wrong, so that the agent does not have to find it one by one
     */
    fun take(wanted: JsonElement, workDir: Path, project: String): Slides {
        val problems = mutableListOf<String>()
        val files = mutableListOf<Path>()

        fun JsonObject.text(name: String, most: Int, where: String): String? {
            val value = get(name)?.takeUnless { it.isJsonNull } ?: return null
            val text = (value.takeIf { it.isJsonPrimitive }?.asString ?: return null.also { problems += "$where.$name has to be a string" }).trim()
            if (text.length > most) problems += "$where.$name has ${text.length} characters, more than $most"
            return text.ifEmpty { null }
        }

        fun JsonObject.list(name: String, most: Int, where: String): List<JsonObject> {
            val value = get(name)?.takeUnless { it.isJsonNull } ?: return emptyList()
            val all = (value as? JsonArray)?.map { it as? JsonObject }
            if (all == null || null in all) return emptyList<JsonObject>().also { problems += "$where$name has to be a list of objects" }
            if (all.size > most) problems += "$where$name has ${all.size} entries, more than $most"
            return all.filterNotNull()
        }

        /** The name of the copy that [path] will get. */
        fun file(path: String?, where: String): Pair<ExhibitKind, String>? {
            if (path == null) return null
            val file = try { workDir.resolve(path) } catch (e: InvalidPathException) { return null.also { problems += "$where is no path: ${e.reason}" } }
            val ending = path.substringAfterLast('.', "").lowercase()
            val kind = ExhibitKind.entries.find { ending in it.endings }
            when {
                kind == null -> problems += "$where: $path cannot be shown. ${advice(ending)}"
                !Files.isRegularFile(file) -> problems += "$where: there is no file $file"
                !Files.isReadable(file) -> problems += "$where: $file cannot be read"
                Files.size(file) == 0L -> problems += "$where: $file is empty"
                Files.size(file) > MAX_FILE -> problems += "$where: $file is larger than ${MAX_FILE / 1024 / 1024} MB"
                else -> {
                    val at = files.indexOf(file).takeIf { it >= 0 } ?: files.size.also { files.add(file) }
                    return kind to nameOf(at, ending)
                }
            }
            return null
        }

        val slides = JsonObject().apply { add("slides", wanted) }.list("slides", MAX_SLIDES, "").mapIndexed { at, slide ->
            val here = "slides[$at]"
            val title = slide.text("title", MAX_TITLE, here)
            if (title == null) problems += "$here needs a title"
            Slide(title.orEmpty(), slide.text("text", MAX_TEXT, here), slide.list("show", MAX_EXHIBITS, "$here.").mapIndexedNotNull { nr, exhibit ->
                val where = "$here.show[$nr]"
                val path = exhibit.text("file", Int.MAX_VALUE, where)
                if (path == null) problems += "$where needs a file"
                val now = file(path, "$where.file")
                val before = file(exhibit.text("before", Int.MAX_VALUE, where), "$where.before")
                if (now != null && before != null && now.first != before.first) problems += "$where: file and before have to be of the same kind"
                val caption = exhibit.text("caption", MAX_CAPTION, where)
                now?.let { (kind, name) -> Exhibit(kind, name, before?.second, caption) }
            })
        }
        if (problems.isEmpty() && files.sumOf { Files.size(it) } > MAX_ALL) problems += "all files together are larger than ${MAX_ALL / 1024 / 1024} MB"
        if (problems.isNotEmpty()) throw SlideProblem(problems.joinToString("\n"))

        val folder = "$project/${UUID.randomUUID()}"
        val target = Files.createDirectories(root.resolve(folder))
        try {
            files.forEachIndexed { at, file -> Files.copy(file, target.resolve(nameOf(at, file.toString().substringAfterLast('.').lowercase()))) }
        } catch (e: Exception) {
            target.toFile().deleteRecursively()
            throw e
        }
        return Slides(folder, slides)
    }

    /** The web server of the IDE does not know what an `.opus` is. It is an Ogg file. */
    private fun nameOf(at: Int, ending: String) = "$at.${if (ending == "opus") "ogg" else ending}"

    private fun advice(ending: String) = when (ending) {
        "mp4", "mov", "mkv", "avi", "m4v" -> "The IDE's browser plays only WebM films: convert it (ffmpeg -i in.$ending -c:v libvpx-vp9 -c:a libopus out.webm)."
        "m4a", "aac" -> "The IDE's browser does not play AAC: convert it to wav, mp3, ogg or flac."
        else -> "Use " + ExhibitKind.entries.joinToString("; ") { "for a ${it.name.lowercase()} ${it.endings.joinToString()}" } + "."
    }

    /** Deletes the files in [project] (see [placeOf]) that are in none of the folders [inUse]. */
    fun sweep(project: String, inUse: Set<String>, now: Long = System.currentTimeMillis()) {
        val all = root.resolve(project)
        if (!Files.isDirectory(all)) return
        Files.list(all).use { folders ->
            folders.filter { "$project/${it.fileName}" !in inUse && Files.getLastModifiedTime(it).toMillis() < now - GRACE_TIME }.toList()
        }.forEach { it.toFile().deleteRecursively() }
    }
}
