package quality

import java.io.File
import java.nio.file.Files
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** gradle/test-reads.tsv becomes inputs of a module's test tasks: an edit of only a file a test reads runs it again. */
class TestReadsTest {
    private val root: File = Files.createTempDirectory("test-reads").toFile()

    private fun file(path: String, text: String = "x") = File(root, path).also { it.parentFile.mkdirs(); it.writeText(text) }

    private fun paths(module: String) = TestReads.pathsOf(root, module).map { it.relativeTo(root).invariantSeparatorsPath }

    @Test fun aLineNamesAPathAStarredOneThatOfEveryModuleAndWhatIsNotThereIsLeftOut() {
        file(TestReads.TABLE, "# why\none\t*/src\none\t*/*.pro\none\tdocs/table.md\none\tgone/table.md\ntwo\troot.txt\n")
        listOf("one", "two").forEach { file("$it/build.gradle.kts"); file("$it/src/A.kt") }
        file("two/rules.pro")
        file("not-a-module/src/A.kt")
        file("docs/table.md")
        file("root.txt")
        assertEquals(listOf("one/src", "two/src", "two/rules.pro", "docs/table.md"), paths("one"))
        assertEquals(listOf("root.txt"), paths("two"))
        assertEquals(emptyList<String>(), paths("three"))
    }

    @Test fun everyTestTaskOfTheModuleHasThemAsInputs() {
        file(TestReads.TABLE, "one\tother/src\none\tnote.md\n")
        val source = file("other/src/deep/A.kt")
        val note = file("note.md")
        val parent = ProjectBuilder.builder().withProjectDir(root).withName("root").build()
        File(root, "one").mkdirs()
        val project = ProjectBuilder.builder().withParent(parent).withProjectDir(File(root, "one")).withName("one").build()
        project.pluginManager.apply("java")
        TestReads.declare(project)
        val inputs = project.tasks.getByName("test").inputs.files.files.map { it.canonicalFile }
        assertTrue("$inputs", inputs.containsAll(listOf(source.canonicalFile, note.canonicalFile)))
    }
}
