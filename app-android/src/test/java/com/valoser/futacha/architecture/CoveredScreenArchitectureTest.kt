package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What stands over a screen neither hides what the screen tells nor ends its work by a stray touch.
 *
 * - A dialog whose dismissal stops work says what a touch beside it does: Android dismisses by one, and a save, a check
 *   or a refresh ended at a finger that missed the button.
 * - A dialog that cannot be closed while its work runs closes however the work ended, or shows the failure itself: closed
 *   only by a success, it stood over the screen's words for the failure.
 * - A sheet that adds, removes or plays shows the screen's messages inside itself: they appeared under it, and an entry
 *   that could not be stored was gone without a word.
 */
class CoveredScreenArchitectureTest {
    private fun close(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            if (code[i] == '(' || code[i] == '{') depth++
            else if (code[i] == ')' || code[i] == '}') { depth--; if (depth == 0) return i }
        }
        return code.length
    }

    private class Dialog(val arguments: String, val dismissal: String)

    private fun dialogs(code: String): List<Dialog> = Regex("""\b(?:Alert|Basic)?Dialog\s*\(""").findAll(code).mapNotNull { call ->
        val arguments = code.substring(call.range.last, close(code, call.range.last))
        val asked = Regex("""onDismissRequest\s*=\s*""").find(arguments) ?: return@mapNotNull null
        val rest = arguments.substring(asked.range.last + 1)
        Dialog(arguments, if (rest.startsWith("{")) rest.take(close(rest, 0) + 1) else rest.lineSequence().first())
    }.toList()

    private val stopsWork = Regex("""\.cancel\(\)|\bcancelSave\b|\bcancel\(\)|onCancelRequest""")

    private fun touchStopsWork(code: String) = dialogs(code).count { stopsWork.containsMatchIn(it.dismissal) && "dismissOnClickOutside" !in it.arguments }

    @Test fun aTouchBesideADialogDoesNotStopItsWork() {
        val codes = ProductionCode.files.byName { blankCommentsAndStrings(it) }
        assertTrue("the dialogs that stop work were found", codes.values.sumOf { code -> dialogs(code).count { stopsWork.containsMatchIn(it.dismissal) } } >= 5)
        assertEquals("set dismissOnClickOutside in its DialogProperties", emptyMap<String, Int>(), codes.mapValues { touchStopsWork(it.value) }.filterValues { it > 0 })
        assertEquals(1, touchStopsWork("AlertDialog(onDismissRequest = { job?.cancel(); onDismiss() }, text = { Text(a) })"))
        assertEquals(1, touchStopsWork("AlertDialog(onDismissRequest = cancelSave, text = { Text(a) })"))
        assertEquals(0, touchStopsWork("AlertDialog(onDismissRequest = cancelSave, properties = DialogProperties(dismissOnClickOutside = false))"))
        assertEquals(0, touchStopsWork("AlertDialog(onDismissRequest = onCancel, text = { Text(a) })"))
    }

    /** What a dialog held open by its work sets to close (`pending = null`, `confirm = false`, `onDismiss()`); null for another. */
    private fun closing(dialog: Dialog): String? =
        Regex("""if \(!(?!isImmediate|drawing)\w+\) \{?\s*(\w+ = (?:null|false)|\w+\(\))""").find(dialog.dismissal)?.groupValues?.get(1)

    private fun hidesAFailure(code: String): Int {
        val always = Regex("""\bfinally\s*\{|\bcleanUp\s*=\s*\{""").findAll(code).joinToString("\n") { code.substring(it.range.last, close(code, it.range.last)) }
        return dialogs(code).count { dialog ->
            val closes = closing(dialog) ?: return@count false
            closes !in always && !Regex("""\b(?:error|failure|failed|notice|message)\w*\b""", RegexOption.IGNORE_CASE).containsMatchIn(dialog.arguments)
        }
    }

    @Test fun aDialogHeldOpenByItsWorkDoesNotHideItsFailure() {
        val codes = ProductionCode.files.byName { blankCommentsAndStrings(it) }
        assertTrue("the dialogs held open were found", codes.values.sumOf { code -> dialogs(code).count { closing(it) != null } } >= 9)
        assertEquals("close it in the work's finally/cleanUp, or show the failure in it", TOLD_ELSEWHERE, codes.mapValues { hidesAFailure(it.value) }.filterValues { it > 0 })
        val dialog = "AlertDialog(onDismissRequest = { if (!busy) pending = null }, text = { Text(a) })"
        assertEquals(1, hidesAFailure("$dialog scope.launch { delete().onSuccess { pending = null } }"))
        assertEquals(0, hidesAFailure("$dialog scope.launch { try { delete() } finally { pending = null } }"))
        assertEquals(0, hidesAFailure("AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, text = { error?.let { Text(it) } })"))
    }

    private fun silentSheets(code: String): List<String> = Regex("""\bfun (\w+Sheet)\s*\(""").findAll(code).mapNotNull { sheet ->
        val end = close(code, sheet.range.last)
        val asks = Regex("""\bon(?:Add|Remove|Play)\w*\s*:""").containsMatchIn(code.substring(sheet.range.last, end))
        val body = code.substring(end, close(code, code.indexOf('{', end).coerceAtLeast(end)))
        sheet.groupValues[1].takeIf { asks && "ModalBottomSheet(" in body && "SheetNotice(" !in body }
    }.toList()

    @Test fun aSheetShowsTheAnswersToWhatIsDoneInIt() {
        val codes = ProductionCode.files.map { blankCommentsAndStrings(it.text) }
        assertTrue("the sheets with the screen's messages were found", codes.sumOf { Regex("""\bSheetNotice\(""").findAll(it).count() } >= 4)
        assertEquals("its answers appear under it: put SheetNotice in it", emptyList<String>(), codes.flatMap(::silentSheets))
        assertEquals(listOf("WordsSheet"), silentSheets("fun WordsSheet(onAddWord: (String) -> Unit) { ModalBottomSheet(onDismissRequest = a) { Text(b) } }"))
        assertEquals(emptyList<String>(), silentSheets("fun WordsSheet(onAddWord: (String) -> Unit) { ModalBottomSheet(onDismissRequest = a) { SheetNotice(b) } }"))
    }

    private companion object {
        /** ふたったー風's form comes back after a send however it ended, with the failure in the form's own fields (FtutterPost.kt). */
        val TOLD_ELSEWHERE = mapOf("FtutterPostSheet.kt" to 1)
    }
}
