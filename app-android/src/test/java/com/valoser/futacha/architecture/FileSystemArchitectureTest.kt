package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoInterfaceDeclaration
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The FileSystem interface holds single steps only. A member with a body is forwarded whole by a wrapper written
 * "FileSystem by delegate": the calls inside it then run on the delegate, and the wrapper's own versions of them (a
 * test's injected fault, a counter, a hold) are skipped without a sign. Steps made of several calls are extensions,
 * which always call the wrapper. A member may still have a body that answers a constant ("not supported here").
 */
class FileSystemArchitectureTest {
    private val fileSystem: KoInterfaceDeclaration by lazy {
        Konsist.scopeFromProduction(moduleName = "shared", sourceSetName = "main").files
            .single { it.nameWithExtension == "FileSystem.kt" && "/util/" in it.path }
            .interfaces().single { it.name == "FileSystem" }
    }

    @Test fun aMemberWithABodyCallsNoOtherMember() {
        val members = fileSystem.functions().map { it.name }.toSet()
        assertTrue("the interface is read (${members.size} members)", members.size > 20)
        val withBodies = fileSystem.functions().filter { it.hasBlockBody || it.hasExpressionBody }
        val offenders = withBodies.mapNotNull { function ->
            val code = blankCommentsAndStrings(function.text)
                .replaceFirst(Regex("""\bfun\s+(<[^>]*>\s*)?${function.name}\b"""), "")
            val calls = members.filter { Regex("""\b$it\s*[(<]""").containsMatchIn(code) }
            if (calls.isEmpty()) null else "${function.name} calls $calls"
        }
        assertEquals("members with a body that call other members (make them extensions)", emptyList<String>(), offenders)
    }

    /**
     * A write record is begun only through withWriteJournal, which marks it as this process's own while the write runs:
     * the recovery called by another save (or at the start) removed the hidden file of a write still under way.
     */
    @Test fun aWriteRecordIsBegunOnlyAsThisProcesssOwn() {
        val found = Konsist.scopeFromProduction().files.flatMap { file ->
            blankCommentsAndStrings(file.text).lines().withIndex()
                .filter { (_, line) -> Regex("""\bbeginWrite\s*\(""").containsMatchIn(line) && !Regex("""\bfun\s""").containsMatchIn(line) }
                .map { (index, _) -> "${file.nameWithExtension}:${index + 1}" }
        }
        assertEquals("beginWrite is called by withWriteJournal only", 1, found.size)
        assertTrue(found.single(), found.single().startsWith("WriteJournal.kt:"))
    }

    /**
     * A read that gives nothing is not skipped to read again: a source that kept giving nothing went round for ever
     * (the shared read, the zip of pictures, the original media download, the saved-page viewer). Reads go through
     * readWaitingThroughEmptyReads / readBlockingWaitingThroughEmptyReads, which wait a little and give up after a while.
     */
    @Test fun aReadThatGivesNothingIsNeverSkippedForEver() {
        val skip = Regex("""\b\w+\s*==\s*0\s*\)\s*continue\b""")
        val found = Konsist.scopeFromProduction().files.flatMap { file ->
            blankCommentsAndStrings(file.text).lines().withIndex()
                .filter { (_, line) -> skip.containsMatchIn(line) }
                .map { (index, _) -> file.nameWithExtension.also { index.hashCode() } }
        }.groupingBy { it }.eachCount()
        // Bounded by its own deadline: remainingMillis() fails the loop once the frame's time is up.
        assertEquals("loops that skip a read giving nothing", mapOf("AndroidRemoteVideoFrameFetcher.kt" to 1), found)
    }

    /**
     * A lookup that fails is never given an answer of its own: "not there" by default made a thread save write over the
     * file that was there and the history drop an entry its next write removed. Such answers come from presence(),
     * which keeps "the lookup failed" apart; a bare exists() throws when it fails.
     */
    @Test fun aFailedLookupIsNeverTakenForAnAnswer() {
        val opener = Regex("""\b(runCatching|runSuspendCatchingPreservingCancellation)\s*\{""")
        // FileSystem.kt defines the named forms (presence, listFilesOrNothing, getFileSizeOrUnknown) that do this on purpose.
        val found = Konsist.scopeFromProduction().files.filter { it.nameWithExtension != "FileSystem.kt" }.flatMap { file ->
            val text = blankCommentsAndStrings(file.text)
            opener.findAll(text).mapNotNull { match ->
                var depth = 0
                var end = match.range.last
                while (end < text.length) {
                    when (text[end]) { '{' -> depth++; '}' -> depth-- }
                    if (depth == 0) break
                    end++
                }
                val body = text.substring(match.range.last, end)
                val after = text.substring(end + 1, minOf(text.length, end + 40)).trimStart()
                // Sizes and listings too (a failed listing read as an empty folder rebuilt the history from nothing):
                // where nothing is the safe reading, listFilesOrNothing / getFileSizeOrUnknown say so by name.
                // Every way of giving the failure an answer: a default, null (read as nothing), or one made in place.
                // A getOrElse that leaves (its last line returns or throws) keeps the failure a case of its own.
                file.nameWithExtension.takeIf {
                    Regex("""\b(exists|listFiles|getFileSize)\s*\(""").containsMatchIn(body) &&
                        Regex("""^\.(getOrDefault\(|getOrNull\(\)|getOrElse\s*[({])""").containsMatchIn(after) &&
                        !leaves(text, end + 1)
                }
            }.toList()
        }
        assertEquals("lookups whose failure is given a default answer", emptyList<String>(), found)
    }

    /** Whether the `.getOrElse { ... }` right after [from] ends by leaving: its last statement returns or throws. */
    private fun leaves(text: String, from: Int): Boolean {
        val handler = Regex("""^\s*\.getOrElse\s*\{""").find(text.substring(from)) ?: return false
        val open = from + handler.range.last
        var depth = 0
        var end = open
        while (end < text.length) {
            when (text[end]) { '{' -> depth++; '}' -> if (--depth == 0) break }
            end++
        }
        val last = text.substring(open + 1, end).trim().lines().last().trim()
        return Regex("""^(return|throw)\b""").containsMatchIn(last)
    }

    @Test fun theFailedLookupRuleTellsALeavingHandlerFromADefault() {
        val code = blankCommentsAndStrings(
            """
            suspend fun f() {
                val a = runSuspendCatchingPreservingCancellation { fs.listFiles(d) }.getOrElse { emptyList() }
                val b = runSuspendCatchingPreservingCancellation { fs.listFiles(d) }.getOrElse { error ->
                    Logger.w(tag, "no")
                    return null
                }
            }
            """.trimIndent()
        )
        val ends = Regex("""\}\.getOrElse""").findAll(code).map { it.range.first }.toList()
        assertEquals(listOf(false, true), ends.map { leaves(code, it + 1) })
    }

    /**
     * A copy recorded as being made says who the file it made is: the next start removes a file under the copy's name
     * only when it is that very file. Bytes cannot tell (another app's empty file, or one holding the start of ours, was
     * removed as our cut copy).
     */
    @Test fun aCopyBeingMadeSaysWhoItsFileIs() {
        val copying = Regex("""state\s*=\s*WriteState\.Copying""")
        val unsaid = Konsist.scopeFromProduction().files
            .filter { copying.containsMatchIn(blankCommentsAndStrings(it.text)) && "copyIdentity =" !in it.text }
            .map { it.nameWithExtension }
        assertEquals("copies recorded without the identity of the file they make", emptyList<String>(), unsaid)
    }

    /**
     * Every form of save that keeps a write record is in the dead-process interference sweep: a form left out is never
     * checked against another app's file (the file written in place was left out, and its recovery removed another
     * app's file). A new form fails here until the sweep has it.
     */
    @Test fun everyFormOfSaveIsInTheInterferenceSweep() {
        val form = Regex("""^(?:internal\s+)?suspend\s+fun\s+FileSystem\.(write\w+)\s*\(""", RegexOption.MULTILINE)
        val forms = Konsist.scopeFromProduction().files
            .filter { "withWriteJournal(" in it.text }
            .flatMap { file -> form.findAll(file.text).map { it.groupValues[1] }.toList() }
            // Named "write" but reads the records: no save.
            .filter { it != "writeJournalEntries" }
        val file = Konsist.scopeFromProject().files.single { it.nameWithExtension == "SaveInterferenceSweepTest.kt" }.text
        // The dead-process test itself, up to the next test: a form named elsewhere in the file (the race test) is not
        // in this sweep.
        val start = file.indexOf("fun aFileAnotherAppMakesWhileTheProcessIsDeadIsLeftAlone")
        assertTrue("the dead-process sweep is there", start >= 0)
        val end = file.indexOf("@Test", start).let { if (it < 0) file.length else it }
        val sweep = file.substring(start, end)
        assertTrue("the save forms were found: $forms", forms.size >= 3)
        val missing = forms.filter { !Regex("""\.$it\s*\(""").containsMatchIn(sweep) }
        assertEquals("save forms missing from SaveInterferenceSweepTest", emptyList<String>(), missing)
        // And in the sweep of two faults in one save (its list of forms, up to the first test).
        val combinedFile = Konsist.scopeFromProject().files.single { it.nameWithExtension == "CombinedFaultSweepTest.kt" }.text
        val combined = combinedFile.substring(combinedFile.indexOf("private val forms"), combinedFile.indexOf("@Test"))
        val missingFromCombined = forms.filter { !Regex("""\.$it\s*\(""").containsMatchIn(combined) }
        assertEquals("save forms missing from CombinedFaultSweepTest", emptyList<String>(), missingFromCombined)
    }

    /**
     * A file this process makes and writes (writeIntoNewFile, writeNewByteStream) keeps no write record of its own: a
     * process killed while it writes leaves a cut file under the final name, and the next start cannot tell it from a
     * whole one. Only the forms that say who the made file is in their record before its first byte may make one (the
     * combined fault sweep found the bare form a save of its own could use).
     */
    @Test fun aMadeFileIsWrittenOnlyUnderAWriteRecord() {
        val call = Regex("""\b(writeIntoNewFile|writeNewByteStream)\s*\(""")
        val definition = Regex("""\bfun\s+(FileSystem\.)?(writeIntoNewFile|writeNewByteStream)\s*\(""")
        val allowed = setOf("WriteJournal.kt", "NewFileWriter.kt", "FileReplaceSupport.kt")
        val callers = Konsist.scopeFromProduction().files.filter { file ->
            val code = blankCommentsAndStrings(file.text).replace(definition, "")
            call.containsMatchIn(code)
        }
        assertTrue("the recorded forms were found: ${callers.map { it.name }}", callers.any { it.nameWithExtension == "WriteJournal.kt" })
        // FileSystem.kt: writeNewByteStream itself is the one step over writeIntoNewFile.
        val offenders = callers.filter { it.nameWithExtension !in allowed && !(it.nameWithExtension == "FileSystem.kt" && "/util/" in it.path) }
            .map { it.path.substringAfter("/src/") }
        assertEquals("files that make a file to write without a write record", emptyList<String>(), offenders)
        // Each allowed caller says who the made file is before its first byte.
        val unsaid = callers.filter { it.nameWithExtension in allowed && !Regex("""Identity\s*=\s*made""").containsMatchIn(it.text) }
            .map { it.nameWithExtension }
        assertEquals("allowed callers that do not record who the made file is", emptyList<String>(), unsaid)
    }

    @Test fun theWritesMadeOfSeveralStepsAreNotMembers() {
        val members = fileSystem.functions().map { it.name }.toSet()
        listOf("writeByteStreamReplacing", "writeNewByteStream").forEach { name ->
            assertTrue("$name is an extension, not a member", name !in members)
        }
        assertTrue("the single step under writeNewByteStream is a member", "writeIntoNewFile" in members)
    }

    /**
     * A ZIP takes its name one way, which compares what the earlier ZIP of the name holds with the new one's content; a
     * ZIP saved some other way replaced it by its entries' names, or without a look. And what an earlier save noted down
     * of a file is compared with the file's bytes, made into a digest only where the notes are read.
     */
    @Test fun anEarlierFileIsReplacedOrUsedAgainOnlyThroughAComparisonOfItsContent() {
        val allowed = mapOf(
            Regex("""(?<!class )\bStreamingStoredZipWriter\s*\(""") to "EarlierZip.kt",
            Regex("""\bZipOutputStream\s*\(""") to null,
            Regex("""\bContentDigest\s*\.\s*recorded\s*\(""") to "SavedMediaRecords.kt",
        )
        val files = Konsist.scopeFromProduction().files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) }
        allowed.forEach { (made, where) ->
            assertEquals("made in ${made.pattern}", listOfNotNull(where), files.filter { made.containsMatchIn(it.second) }.map { it.first })
        }
    }
}
