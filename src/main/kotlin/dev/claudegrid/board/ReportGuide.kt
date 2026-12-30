package dev.claudegrid.board

import java.nio.file.Files
import java.nio.file.Path

/** The file in which a project says what the reports of its agents have to be like ([BoardSettings.report]). */
object ReportGuide {
    /** The file of the project in [root]. If there is none yet, it is made, with something to start from. */
    fun fileIn(root: Path): Path {
        val file = BoardSettings.read(root).report
        if (!Files.exists(file)) {
            Files.createDirectories(file.parent)
            Files.writeString(file, START)
        }
        return file
    }

    /** Every agent gets it as it is, so it has to make sense before anybody has changed it. */
    internal val START = """
        # Reports

        Every agent of the task board gets this text with its task. It says what I want to see before I accept something.

        ## Slides

        1. The result, with the picture, film or sound that shows it best, and one sentence.
        2. Each thing that has changed on a slide of its own, before and after where there was something before.
        3. What you have decided for me, if it can be seen or heard, with the other choices as sketches.
        4. The last slide: how I try it myself, and what you could not check.

        ## How to make them

        - Pictures: how to take a screenshot in this project
        - Sounds: where they are and how to export one
        - Sketches: SVG, with few words in large letters

        ## Not on slides

        - Code, logs and file names
    """.trimIndent() + "\n"
}
