package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app's own state files go through StoredFile (util/StoredFile.kt) only. `android.util.AtomicFile` wrote the first
 * version under the final name on API 26-29 (a kill left a cut copy taken as written), and a look at its `baseFile`
 * before `openRead()` skipped the `.bak` it would have put back (the AI key and the あいもげ secrets were read as gone).
 * AndroidX's AtomicFile logs a failed sync or rename and goes on as if written. So:
 * - no AtomicFile of either kind, however named (a full name, an import under another name, its extension functions);
 * - no `baseFile` anywhere;
 * - the files that keep copies under `pre-room/` or put them back never write or rename a file themselves: a plain
 *   `writeText` is not synced, and a rename without the folder synced may not last a power cut, after which the source
 *   the copy was for is already emptied.
 */
class StoredFileArchitectureTest {
    private val modules = listOf("shared", "app-android", "app-wear", "core-wearable", "ai-ort", "feature_ai")

    private val files by lazy {
        modules.flatMap { module ->
            Konsist.scopeFromProduction(moduleName = module).files.filter { "/src/test" !in it.path && "/src/androidTest" !in it.path }
        }
    }

    private val atomicFile = Regex("""\bAtomicFile\b""")
    private val atomicFileExtension = Regex("""import\s+androidx\.core\.util\.((writeText|readText|writeBytes|readBytes|tryWrite)\b|\*)""")
    private val baseFile = Regex("""\bbaseFile\b""")
    private val plainWriteOrRename = Regex("""\.(writeText|writeBytes|appendText|appendBytes|renameTo)\s*\(""")
    private val preRoom = Regex("""\b(preRoomDirectory|PRE_ROOM_DIRECTORY)\b""")

    @Test fun theScopeIsTheProductionCodeOfEveryModule() {
        assertTrue("Konsist reads the modules (${files.size} files)", files.size > 1000)
        // Every module with code of its own is read (feature_ai holds a manifest only, no Kotlin).
        val withCode = Konsist.scopeFromProject().files.map { it.path }.filter { "/src/main/" in it }
            .mapNotNull { path -> modules.firstOrNull { "/$it/src/main/" in path } }.toSet()
        assertTrue("the modules with code are found: $withCode", withCode.containsAll(listOf("shared", "app-android", "app-wear", "core-wearable", "ai-ort")))
        withCode.forEach { module -> assertTrue("$module is read", files.any { "/$module/src/main/" in it.path }) }
        assertTrue("StoredFile.kt is in scope", files.any { it.nameWithExtension == "StoredFile.kt" })
    }

    @Test fun noAtomicFileOutsideStoredFile() {
        val found = findings { code, raw ->
            atomicFile.findAll(code).map { it.range.first } + atomicFileExtension.findAll(raw).map { it.range.first }
        }
        assertEquals("AtomicFile used outside StoredFile.kt", emptyList<String>(), found)
    }

    @Test fun noBaseFileOutsideStoredFile() {
        assertEquals("baseFile looked at outside StoredFile.kt", emptyList<String>(), findings { code, _ -> baseFile.findAll(code).map { it.range.first } })
    }

    @Test fun theCopiesUnderPreRoomAreWrittenAndMovedOnlyThroughStoredFile() {
        val keepers = files.filter { preRoom.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }
        assertTrue("the files that keep copies are found: $keepers", keepers.containsAll(listOf("AppBoardsSource.kt", "OwnPostImporter.kt", "CompatDatabaseRestore.kt")))
        val found = findings(keepers.toSet()) { code, _ -> plainWriteOrRename.findAll(code).map { it.range.first } }
        assertEquals("plain writes and renames in the files that keep copies (use StoredFile)", emptyList<String>(), found)
    }

    /** The rules find what they are for: the reads and writes of 276. */
    @Test fun theRulesFindTheEarlierCode() {
        val earlier = """
            import android.util.AtomicFile
            import androidx.core.util.writeText
            import androidx.core.util.*
            import android.util.AtomicFile as Kept
            fun read(file: AtomicFile): String? { if (!file.baseFile.exists()) return null; return null }
            fun write(target: java.io.File) { android.util.AtomicFile(target).writeText("x"); partial.renameTo(target); marker.writeText("1") }
        """.trimIndent()
        val code = blankCommentsAndStrings(earlier)
        assertEquals(4, atomicFile.findAll(code).count())
        assertEquals(2, atomicFileExtension.findAll(earlier).count())
        assertEquals(1, baseFile.findAll(code).count())
        assertEquals(3, plainWriteOrRename.findAll(code).count())
    }

    private fun findings(only: Set<String>? = null, find: (code: String, raw: String) -> Sequence<Int>): List<String> =
        files.filter { it.nameWithExtension != "StoredFile.kt" && (only == null || it.nameWithExtension in only) }.flatMap { file ->
            val code = blankCommentsAndStrings(file.text)
            find(code, file.text).map { at -> "${file.nameWithExtension}:${code.substring(0, at).count { it == '\n' } + 1}" }.toList()
        }.distinct()
}
