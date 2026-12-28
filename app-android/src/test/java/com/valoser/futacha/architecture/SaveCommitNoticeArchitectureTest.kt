package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A save that took its name is saved, and its caller is told so although the person cancelled just after. The call's own
 * answer cannot carry that: the way back from the save's thread ends it with the cancel. The ZIP saves of three modes,
 * ftutter's ZIP and the video editor said 「キャンセルしました」, 「ZIPの作成を中止しました」 or nothing for a file that
 * was there; only the thread save told its commit (ThreadSaveCommitArchitectureTest named that one save, and the others
 * slipped past it).
 *
 * Every function that calls a form of save (the `FileSystem.write…` forms kept under a write record, found as
 * FileSystemArchitectureTest finds them) is in [table]: it takes a commit notice and runs it as the save took its name,
 * or it says why no notice is needed. A new caller fails here until it says. And where a cancel is answered with words,
 * those words read what a notice kept.
 */
class SaveCommitNoticeArchitectureTest {
    private sealed interface Commit
    private data class Notice(val parameter: String) : Commit
    private data class NoNotice(val reason: String) : Commit
    /** A step of [function] of the same file, which takes the notice [parameter] and runs it. */
    private data class StepOf(val function: String, val parameter: String) : Commit

    private val table: Map<String, Commit> = mapOf(
        "ImageZipSaveService.kt:save" to Notice("whenWritten"),
        "FtutterHtmlSave.kt:ftutterZipSavedThread" to Notice("whenWritten"),
        "VideoEditEngine.kt:saveEditedVideo" to Notice("whenWritten"),
        "FutaberMhtLibrary.kt:writeNew" to StepOf("saveNamed", "onCommitted"),
        "ThreadSaveStorageTargetSupport.kt:write" to NoNotice("a step of ThreadSaveService.saveThread, whose whenWritten tells the commit"),
        "FileReplaceSupport.kt:replaceFile" to NoNotice("the small files of a location (an index, a record), a step inside the saves here"),
        "ImageEditOutput.kt:saveEditedImage" to NoNotice(
            "its commit is after its last check: a cancel before it removes the file (not saved is true), and nothing " +
                "suspends between its return and the caller's record"
        ),
        "ToshiakiSettingsScreen.kt:toshiakiWriteBackupFile" to NoNotice("no stop button; a screen that went shows no message"),
        "FutaberWallpaper.kt:futaberSaveWallpaper" to NoNotice("no stop button; the setting is committed by its own LatestChanges"),
        "SavedThreadRepositoryDeletionSupport.kt:writeNewDeleteBackup" to NoNotice("a step of a delete, which has no stop button"),
        "ClassicPostAttachmentFiles.kt:persistCompatDrawingCopy" to NoNotice("no stop button; a failed copy keeps the draft's own file"),
        "SingleMediaSaveService.kt:saveBesideEarlierFiles" to Notice("whenWritten"),
        "EarlierZip.kt:archive" to NoNotice("a step of the two ZIP saves here, whose whenWritten tells the commit"),
    )

    private val formDeclaration = Regex("""^(?:internal\s+)?suspend\s+fun\s+FileSystem\.(write\w+)\s*\(""", RegexOption.MULTILINE)

    private fun forms(): Set<String> = ProductionCode.files.filter { "withWriteJournal(" in it.text }
        .flatMap { file -> formDeclaration.findAll(file.text).map { it.groupValues[1] }.toList() }
        .filter { it != "writeJournalEntries" }.toSet() + "writeZipKeepingEarlier" // a form made of two of them

    /** "File.kt:function" of each call of a [forms] in [code]. */
    private fun callers(name: String, code: String, forms: Set<String>): Set<String> {
        val call = Regex("""(?<![\w])(${forms.joinToString("|")})\s*\(""")
        val function = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?]+\.)?(\w+)\s*\(""")
        return call.findAll(code).mapNotNull { match ->
            val before = code.substring(0, match.range.first)
            if (Regex("""fun\s+(?:[\w.<>]+\.)?$""").containsMatchIn(before)) return@mapNotNull null // its declaration
            function.findAll(before).lastOrNull()?.let { "$name:${it.groupValues[1]}" }
        }.toSet()
    }

    @Test fun everyCallerOfASaveSaysHowItsCommitIsTold() {
        val forms = forms()
        val found = ProductionCode.files.filter { it.extension == "kt" }
            .flatMap { callers(it.nameWithExtension, blankCommentsAndStrings(it.text), forms) }.toSortedSet()
        assertEquals("callers of a save and the table", found, table.keys.toSortedSet())
    }

    @Test fun everyNoticeIsTakenAndRun() {
        val wrong = table.mapNotNull { (key, commit) ->
            val (fileName, caller) = key.split(':')
            val (function, parameter) = when (commit) {
                is Notice -> caller to commit.parameter
                is StepOf -> commit.function to commit.parameter
                is NoNotice -> return@mapNotNull null
            }
            val text = ProductionCode.files.single { it.nameWithExtension == fileName }.text
            key.takeUnless { noticeRun(text, function, parameter) }
        }
        assertEquals("saves whose notice is not taken or not run", emptyList<String>(), wrong)
    }

    /** [function] takes [parameter] with no default and runs it in its body. */
    private fun noticeRun(text: String, function: String, parameter: String): Boolean {
        val open = Regex("""\bfun\s+(?:[\w.<>?]+\.)?$function\s*\(""").find(text)?.range?.last ?: return false
        val parameters = between(text, open, '(', ')')
        val body = between(text, text.indexOf('{', open + parameters.length).takeIf { it >= 0 } ?: return false, '{', '}')
        val declared = Regex("""\b$parameter\s*:\s*\([^)]*\)\s*->\s*Unit\s*[,)]""").containsMatchIn("$parameters)")
        val run = Regex("""\b$parameter\s*\(|\(\s*$parameter\s*\)""").containsMatchIn(body)
        return declared && run
    }

    /** From [start] (an [open] bracket) to its closing one. */
    private fun between(text: String, start: Int, open: Char, close: Char): String {
        var depth = 0
        for (i in start until text.length) {
            when (text[i]) { open -> depth++; close -> if (--depth == 0) return text.substring(start, i + 1) }
        }
        return text.substring(start)
    }

    private val keptByNotice = Regex("""\b(?:whenWritten|whenZipWritten|onCommitted)\s*=\s*\{\s*(?:\w+\s*->\s*)?(\w+)\s*=[^=]""")
    private val cancelCatch = Regex("""catch\s*\(\s*(?:@\w+(?:\([^)]*\))?\s*)*\w+\s*:\s*(?:kotlinx\.coroutines\.)?CancellationException\s*\)\s*\{""")

    /** The values notices keep in [code] that no cancel answered with words reads. */
    private fun unread(code: String): List<String> {
        val speaking = cancelCatch.findAll(code).map { block(code, it.range.last) }
            .filter { Regex("""(?<![=!<>])=(?!=)""").containsMatchIn(it) }.toList() // says something, not only rethrows
        if (speaking.isEmpty()) return emptyList()
        return keptByNotice.findAll(code).map { it.groupValues[1] }.distinct()
            .filter { kept -> speaking.none { Regex("""\b$kept\b""").containsMatchIn(it) } }.toList()
    }

    @Test fun aCancelAnsweredWithWordsReadsWhatTheNoticeKept() {
        val all = ProductionCode.files.filter { it.extension == "kt" }
            .flatMap { file -> unread(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}: $it" } }
        assertEquals("a notice's value no cancel message reads", emptyList<String>(), all)
    }

    private fun block(code: String, open: Int): String {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) { '{' -> depth++; '}' -> if (--depth == 0) return code.substring(open, i + 1) }
        }
        return code.substring(open)
    }

    @Test fun theRulesFindTheEarlierCode() {
        val forms = setOf("writeByteStreamReplacing")
        // A save with no notice and no reason, as the ZIP was.
        val earlierZip = "suspend fun save(urls: List<String>): Result<R> = withContext(io) { fs.writeByteStreamReplacing(l, p, w) }"
        assertEquals(setOf("New.kt:save"), callers("New.kt", earlierZip, forms))
        assertEquals(false, noticeRun(earlierZip, "save", "whenWritten"))
        val now = "suspend fun save(urls: List<String>, whenWritten: (R) -> Unit): R { val r = w(); whenWritten(r); return r }"
        assertEquals(true, noticeRun(now, "save", "whenWritten"))
        // A cancel message that ignores what the notice kept.
        val earlierCaller = """
            try { save(urls, whenWritten = { committed = it }) }
            catch (cancelled: CancellationException) { message = "キャンセルしました"; throw cancelled }
        """.trimIndent()
        assertEquals(listOf("committed"), unread(earlierCaller))
        assertEquals(emptyList<String>(), unread(earlierCaller.replace("message = ", "message = committed ?: ")))
    }
}
