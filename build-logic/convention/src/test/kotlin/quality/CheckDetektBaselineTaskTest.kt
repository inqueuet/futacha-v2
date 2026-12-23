package quality

import java.io.File
import java.nio.file.Files
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A line of a detekt baseline that detekt no longer finds is told; the lines it still finds are not. */
class CheckDetektBaselineTaskTest {
    private val folder: File = Files.createTempDirectory("detekt-baseline").toFile()

    private fun baseline(name: String, vararg ids: String) = File(folder, name).also { file ->
        val lines = ids.joinToString("") { "<ID>${it.replace("&", "&amp;").replace("<", "&lt;")}</ID>" }
        file.writeText("<?xml version=\"1.0\" ?><SmellBaseline><ManuallySuppressedIssues></ManuallySuppressedIssues>" +
            "<CurrentIssues>$lines</CurrentIssues></SmellBaseline>")
    }

    private val kept = "TooGenericExceptionCaught:A.kt:e: Exception"
    private val gone = "ReturnCount:A.kt:private fun gone(list: List<String>): Boolean"

    @Test fun onlyTheLinesDetektNoLongerFindsAreStale() {
        val written = baseline("detekt-baseline.xml", kept, gone)
        assertEquals(listOf(gone), CheckDetektBaselineTask.staleLines(listOf(written), listOf(baseline("now.xml", kept, "New:B.kt:x"))))
        assertEquals(emptyList<String>(), CheckDetektBaselineTask.staleLines(listOf(written), listOf(baseline("now.xml", gone, kept))))
    }

    /** detekt writes no file when it finds nothing: then every line is stale, not none. */
    @Test fun withNothingFoundEveryLineIsStaleAndTheTaskFails() {
        val project = ProjectBuilder.builder().withProjectDir(folder).build()
        val written = baseline("detekt-baseline.xml", kept)
        val task = project.tasks.register("checkBaseline", CheckDetektBaselineTask::class.java) {
            baseline.from(written)
            currentFindings.from(File(folder, "never-written.xml"))
        }.get()
        assertTrue(assertThrows(GradleException::class.java) { task.check() }.message.orEmpty().contains(kept))
    }

    @Test fun aModuleWithNoBaselinePasses() =
        assertEquals(emptyList<String>(), CheckDetektBaselineTask.staleLines(emptyList(), listOf(baseline("now.xml", kept))))
}
