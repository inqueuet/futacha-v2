package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A test that cannot fail proves nothing. Each rule here is a shape that passed with the thing it was to show broken:
 * a callback whose error the code under test swallows, checks made only when the result happens to be the one hoped for,
 * and a sweep of a store that ran on another store than the app's.
 */
class TestProofArchitectureTest {
    // Gradle runs unit tests in the module's folder.
    private val tests: List<File> by lazy {
        listOf("../shared/src/test", "src/test", "src/androidTest", "../app-wear/src/test", "../core-wearable/src/test", "../ai-ort/src/test")
            .map(::File).filter { it.isDirectory }
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.extension == "kt" && "/architecture/" !in it.path }.toList() }
            .also { assertTrue("the test code is read (${it.size} files)", it.size > 500) }
    }

    /** A callback of nothing but `error("no …")`, `error("never …")` and the like, with what it is given and a count before it. */
    private val swallowable = Regex(
        """\{(?:[^{}"]*?(?:->|;))?\s*error\("(?:no|not|never|must not|should not|unexpected|nothing|only|unused)\b(?! used)[^"]*"\)\s*\}"""
    )

    @Test fun thatACallbackIsNeverCalledIsNotProvedByAnErrorItsCallerMaySwallow() {
        assertTrue("the shape is known", swallowable.containsMatchIn("""load(order) { mode -> error("no fetch") }"""))
        val offenders = tests.flatMap { file ->
            val text = file.readText()
            swallowable.findAll(text).map { "${file.name}:${text.lineAt(it.range.first)}" }.toList()
        }
        assertEquals("callbacks that must not run (use NeverCalled, which fails the test even when its error is caught)", emptyList<String>(), offenders)
        val rules = tests.filter { "NeverCalled()" in it.readText() }
        assertTrue("NeverCalled is used (${rules.size})", rules.size > 20)
        // Made without @get:Rule it never looks at what was called.
        assertEquals("NeverCalled that is no rule", emptyList<String>(),
            rules.filter { file -> file.readLines().any { "= NeverCalled()" in it && "@get:Rule" !in it } }.map { it.name })
    }

    /**
     * Checks inside `if (result.isFailure)` run only when the result is that one: when it never is, nothing is checked.
     * Either the result is asserted, or the other result is checked too (`else`), or the runs are counted (a sweep, which
     * then asserts the count).
     */
    @Test fun checksOnAResultAreNotMadeOnlyWhenItHappensToBeThatOne() {
        val guard = Regex("""if \([\w.!()]*\.(?:isFailure|isSuccess)\) |\.(?:getOrNull|exceptionOrNull)\(\)\?\.let \{""")
        val checks = Regex("""\b(?:assert\w*|fail)\s*\(""")
        val counts = Regex("""\+\+|\+=|\.merge\(""")
        var seen = 0
        val offenders = tests.flatMap { file ->
            val text = file.readText()
            guard.findAll(text).mapNotNull { match ->
                val (body, after) = bodyFrom(text, match.range.last)
                if (!checks.containsMatchIn(body)) return@mapNotNull null
                seen++
                "${file.name}:${text.lineAt(match.range.first)}"
                    .takeIf { !after.trimStart().startsWith("else") && !counts.containsMatchIn(body) }
            }.toList()
        }
        assertTrue("guarded checks were found ($seen)", seen >= 4)
        assertEquals("checks made only for one of the results, with no count of how often", emptyList<String>(), offenders)
    }

    /**
     * The auto-save index is in Room's tables once the app opened its database, and in index.json only before. A sweep
     * of the repository on the auto-save folder is an abstract class of cases, run once on each: the sweeps ran on
     * index.json alone, and no fault was ever put into a step of the tables the app uses.
     */
    @Test fun everySweepOfTheAutoSaveIndexRunsOnTheTablesToo() {
        val sweeps = tests.filter { file ->
            "Sweep" in file.name && file.readText().let { text ->
                "SavedThreadRepository(" in text && ("AUTO_SAVE_DIRECTORY" in text || "\"autosaved_threads\"" in text)
            }
        }
        assertTrue("the sweeps were found: ${sweeps.map { it.name }}", sweeps.size >= 3)
        val offenders = sweeps.filter { file ->
            val text = file.readText()
            val both = Regex("""abstract class (\w+Cases)\b""").findAll(text).any { cases ->
                val forms = Regex("""((?:@\w+\([^)]*\)\s*)*)(?:internal )?class \w+ : ${cases.groupValues[1]}\(\) \{([\s\S]*?)\n\}""")
                    .findAll(text).map { it.groupValues }.toList()
                forms.any { "SweptIndexJson(" in it[2] || "index.json\"" in it[2] } &&
                    forms.any { ("SweptIndexTables(" in it[2] || "RoomSavedThreadIndexFixture(" in it[2]) && "RobolectricTestRunner" in it[1] }
            }
            // That the form's own index was reached is asked by the sweep, by the runs it uses, or of the tables themselves.
            !both || listOf("checkReached(", "DisturbedRuns(", "tablesOf(").none { it in text }
        }.map { it.name }
        assertEquals("sweeps of the auto-save index that do not run on index.json and on the tables", emptyList<String>(), offenders)
    }

    /**
     * Work that writes more than one file can end between two of them, so a sweep puts a fault at each of its steps. Every
     * production file with two or more file writes is here with that sweep; one with none yet is said so with its reason.
     */
    private val sweptBy = mapOf(
        "FutaberMhtLibrary.kt" to "SaveFaultSweepTest",
        "ToshiakiCustomFont.kt" to "SaveFaultSweepTest",
        "AppStateHistoryFileStore.kt" to "SaveFaultSweepTest",
        "HistoryArchiveImportSupport.kt" to "HistoryArchiveFaultSweepTest",
        "HistoryArchiveExportSupport.kt" to "HistoryArchiveFaultSweepTest",
        "SavedThreadRepository.kt" to "SavedThreadPurgeFaultSweepTest",
        "VideoEditSession.kt" to "VideoEditSessionTest",
        "EditSessionFiles.kt" to "EditSessionFilesTest",
        "EarlierZip.kt" to "ImageZipSaveFaultSweepTest",
        "ImageZipSaveService.kt" to "ImageZipSaveFaultSweepTest",
        "ThreadSaveStorageTargetSupport.kt" to "ThreadSaveFaultSweepTest",
        "ThreadSaveService.kt" to "ThreadSaveFaultSweepTest",
        "AimogeKeptExtras.kt" to "AimogeKeptExtrasTest",
    )
    private val notSwept = mapOf(
        "ClassicPostAttachmentFiles.kt" to "each function writes one file",
        "ToshiakiDrawingRecovery.kt" to "one file and its discard mark; CompatDrawingRecoveryTest fails each",
    )

    @Test fun workThatWritesSeveralFilesIsSweptWithFaults() {
        val write = Regex("""(?<!fun )(?<!FileSystem\.)\b(?:writeString|writeBytes|appendBytes|writeByteStream|writeByteStreamReplacing|writeNewFile|writeNewInPlace|writeBytesAt|writeStringAt|replaceFile)\(""")
        val writers = ProductionCode.files
            .filter { file -> "/util/" !in file.path }
            .filter { file -> "FileSystem" in file.text && write.findAll(AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(file.text)).count() >= 2 }
            .map { it.nameWithExtension }.toSet()
        assertTrue("the writers were found: $writers", writers.size >= 10)
        assertEquals("files that write several files, in no sweep", emptySet<String>(), writers - sweptBy.keys - notSwept.keys)
        assertEquals("files named here that no longer do", emptySet<String>(), sweptBy.keys + notSwept.keys - writers)
        val without = sweptBy.filter { (_, sweep) ->
            val text = tests.singleOrNull { it.name == "$sweep.kt" }?.readText() ?: return@filter true
            "sweepFileFaults(" !in text && "= DisturbedRuns(" !in text && !("FaultyFileSystem()" in text && "dieAt" in text)
        }
        assertEquals("sweeps named here that are gone or put in no fault", emptyMap<String, String>(), without)
    }

    /**
     * A save that takes another's place removes the earlier folder on the app's own scope, after its answer. A sweep that
     * counts the steps of the disk under it waits for that ([WatchedSavedThreadCleanups], as `DisturbedRuns` does): else
     * the steps, and what is found on the disk, are those of the moment, and it passes or fails with the machine's load.
     */
    @Test fun aSweepOfSavesWaitsForWhatTheyLeaveRunning() {
        val sweeps = tests.filter { file -> file.readText().let { "FaultyFileSystem()" in it && "SavedThreadRepository(" in it } }
        assertTrue("the sweeps were found: ${sweeps.map { it.name }}", sweeps.size >= 3)
        assertEquals(emptyList<String>(), sweeps.filter { "WatchedSavedThreadCleanups()" !in it.readText() }.map { it.name })
    }

    private fun String.lineAt(offset: Int) = substring(0, offset).count { it == '\n' } + 1

    /** What the guard ending at [from] guards (its braces, or its one line) and what comes after it. */
    private fun bodyFrom(text: String, from: Int): Pair<String, String> {
        val open = if (text[from] == '{') from else (from + 1).takeIf { text.getOrNull(it) == '{' }
        if (open == null) {
            val line = text.substring(from, text.indexOf('\n', from).let { if (it < 0) text.length else it })
            val elseAt = line.indexOf(" else ")
            return if (elseAt >= 0) line.substring(0, elseAt) to line.substring(elseAt) else line to text.substring(from + line.length).take(200)
        }
        var depth = 0
        for (i in open until text.length) {
            if (text[i] == '{') depth++
            if (text[i] == '}' && --depth == 0) return text.substring(open, i + 1) to text.substring(i + 1).take(200)
        }
        return text.substring(open) to ""
    }
}
