import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * 12-S0 (plan 0, design 8-1): no Room fallback that deletes the user's database when no migration fits. Any product
 * source set of any module (everything under a module's src/ except test sources) fails this test if it names one.
 */
class RoomNoDestructiveMigrationContractTest {
    @Test fun noProductSourceAsksRoomToDeleteTheDatabase() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        // fallbackToDestructiveMigration, ...OnDowngrade, ...From, and the callback that runs after such a wipe.
        val pattern = Regex("""fallbackToDestructiveMigration|onDestructiveMigration""")
        val testSourceSet = Regex("""(?i)^(test|androidTest|.*Test.*|.*Fixtures)$""")
        val sources = root.listFiles().orEmpty()
            .filter { it.isDirectory && File(it, "src").isDirectory && !it.name.startsWith(".") }
            .flatMap { module -> File(module, "src").listFiles().orEmpty().filter { it.isDirectory && !testSourceSet.matches(it.name) } }
        assertTrue(sources.any { it.path.endsWith("shared${File.separator}src${File.separator}main") }, "shared/src/main not scanned")
        val bad = sources
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, line ->
                if (pattern.containsMatchIn(line)) "${f.relativeTo(root)}:${i + 1}: ${line.trim()}" else null
            } }
        assertTrue(bad.isEmpty(), "Room must not delete the database on a missing migration:\n" + bad.joinToString("\n"))
    }
}
