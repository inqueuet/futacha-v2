package quality

import java.io.File
import org.gradle.api.Project
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test

/**
 * The files a module's unit tests read outside its compiled code (gradle/test-reads.tsv), declared as inputs of every
 * test task of the module: Gradle runs the tests again after an edit of only such a file. Without it seven test classes of
 * :shared that read :app-android's sources and manifest were "up to date" after a change there, and the gate was green
 * without running them. One list for every module; tools/tests/test_test_reads.py fails for a path a test names that is
 * not in it.
 */
object TestReads {
    const val TABLE = "gradle/test-reads.tsv"

    fun declare(target: Project) {
        val root = target.rootDir
        val paths = pathsOf(root, target.name)
        target.tasks.withType(Test::class.java).configureEach {
            paths.forEach { path ->
                val property = "testReads-" + path.relativeTo(root).invariantSeparatorsPath.replace('/', '-')
                val declared = if (path.isDirectory) inputs.dir(path) else inputs.file(path)
                declared.withPropertyName(property).withPathSensitivity(PathSensitivity.RELATIVE)
            }
        }
    }

    /** The files and folders the table's lines of [module] name, as far as they are there; a path that starts with a star is that of every module. */
    fun pathsOf(root: File, module: String): List<File> = File(root, TABLE).readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .map { it.split('\t') }
        .onEach { require(it.size == 2) { "$TABLE: not module<TAB>path: $it" } }
        .filter { (name, _) -> name == module }
        .flatMap { (_, path) -> if (path.startsWith("*/")) ofEveryModule(root, path.removePrefix("*/")) else listOf(File(root, path)) }
        .filter { it.exists() }
        .distinct()

    private fun ofEveryModule(root: File, name: String): List<File> {
        val modules = root.listFiles().orEmpty().filter { File(it, "build.gradle.kts").isFile }.sortedBy { it.name }
        if (!name.startsWith("*.")) return modules.map { File(it, name) }
        return modules.flatMap { module -> module.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(name.drop(1)) }.sortedBy { it.name } }
    }
}
