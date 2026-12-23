package quality

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Every line of a module's detekt-baseline.xml excuses something detekt still finds. A line whose code was changed or
 * removed stays behind and lets a new finding of the same name in the same file pass unseen (the baseline of :shared
 * named catches and a file that were long gone). [currentFindings] is what detekt finds now, written by detekt itself in
 * the baseline's form, so the two are compared line for line and not by a search of the text.
 */
@DisableCachingByDefault(because = "Compares two small files")
abstract class CheckDetektBaselineTask : DefaultTask() {
    /** The module's detekt-baseline.xml; none when the module has nothing to excuse. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val baseline: ConfigurableFileCollection

    /** What detekt finds with no baseline; detekt writes no file when it finds nothing. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val currentFindings: ConfigurableFileCollection

    @TaskAction
    fun check() {
        val stale = staleLines(baseline.files.filter(File::isFile), currentFindings.files.filter(File::isFile))
        if (stale.isNotEmpty()) {
            throw GradleException(
                "$path: ${stale.size} line(s) of detekt-baseline.xml excuse code that is no longer there; delete them:\n" +
                    stale.joinToString("\n") { "  $it" }
            )
        }
    }

    companion object {
        fun staleLines(baseline: Collection<File>, currentFindings: Collection<File>): List<String> {
            val found = currentFindings.flatMapTo(mutableSetOf(), ::ids)
            return baseline.flatMap(::ids).filterNot(found::contains)
        }

        private fun ids(file: File): List<String> {
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("ID")
            return List(nodes.length) { nodes.item(it).textContent.trim() }
        }
    }
}
