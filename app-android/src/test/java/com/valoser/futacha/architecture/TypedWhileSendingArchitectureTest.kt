package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A successful send clears the form, so what is typed into it while the post goes out would be lost without a word (the
 * subject field stayed open when the body was locked). Each posting form says how it keeps that from happening.
 */
class TypedWhileSendingArchitectureTest {
    /** The form's file to the code that covers, removes or keeps it. */
    private val means = mapOf(
        // A window that cannot be closed lies over the form and takes its focus.
        "ToshiakiPostBody.kt" to Regex("""if \(sending \|\| upsUploadInProgress \|\| openingHelp\) \{\s*FutachaAppLockAwareWindow \{ Dialog\("""),
        // The sending panel is shown in place of the fields.
        "FtutterPostSheet.kt" to Regex("""if \(sending\) \{[\s\S]{0,900}?\} else [\s\S]{0,1600}?fields\(focus\)"""),
        // The form closes with what it holds as the post ends: text typed meanwhile stays in the draft.
        "ThreadScreenReplyExecutionSupport.kt" to Regex("""dismissThreadReplyDialog\(deps\.replyDialogBinding\.currentState\(\)\)"""),
    )

    private fun code(name: String) =
        AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(ProductionCode.files.single { it.nameWithExtension == name }.text)

    @Test fun everyFormHasItsMeans() {
        val missing = means.filter { (file, how) -> !how.containsMatchIn(code(file)) }.keys
        assertTrue("Text typed while the post goes out can be lost in $missing", missing.isEmpty())
    }

    /** futaber's fields stay on the screen: every one of them is locked, also one added later. */
    @Test fun everyFieldOfFutaberIsLocked() {
        val text = code("FutaberPostScreen.kt")
        val fields = Regex("""(?<!fun )\b\w*TextField\(""").findAll(text).map { call ->
            var depth = 1
            var at = call.range.last + 1
            while (depth > 0) when (text[at++]) { '(' -> depth++; ')' -> depth-- }
            text.substring(call.range.first, at)
        }.toList()
        assertTrue("No field found: the check reads nothing", fields.size >= 2)
        assertEquals(emptyList<String>(), fields.filter { "enabled = enabled" !in it })
        val given = Regex("""FutaberPost(?:SubjectField|Body)\([^)]*?enabled = ([^,)\n]+)""").findAll(text).map { it.groupValues[1].trim() }.toSet()
        assertEquals(setOf("!sending"), given)
    }
}
