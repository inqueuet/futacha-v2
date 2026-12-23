package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every way into a post form's attachment goes through the form's PostFormWork (shared ui.picker): the request is asked
 * for when the person acts, only the newest changes the form, the read counts as work the send waits for, and a
 * confirmation is of the form as it was then.
 *
 * Each entry had a control of its own, or none: the picker's read had a newest-first queue of its own, the paste and
 * the shared picture none, the several-picture pick decided where its pictures went by the form when its files came
 * back, a removal or a reset stopped nothing. So a slower earlier picture replaced a newer one or brought back a removed
 * one, a send pressed while a picture was still read went with the one before, and a confirmation sent what came after
 * it. A form that keeps a post's attachment and opens the generic pickers again fails here, and so does a new form that
 * is not in the table.
 */
class PostFormEntranceArchitectureTest {
    private val files by lazy { ProductionCode.files }

    /**
     * Every post form, with the files its send guard and its confirmation are in. A file that uses a post form's entry
     * is one of these (or a shared part below).
     */
    private val postForms = mapOf(
        // futacha: the reply and new-thread form, and its toolbar (several pictures, あぷ小, drawing).
        "ThreadFormComponents.kt" to Form(sendGuard = "ThreadFormComponents.kt", confirmation = "FutachaPostToolbar.kt"),
        "FutachaPostToolbar.kt" to Form(sendGuard = null, confirmation = "FutachaPostToolbar.kt"),
        // としあき(仮): the send itself is in ToshiakiPostActions.
        "ToshiakiPostScreen.kt" to Form(sendGuard = "ToshiakiPostActions.kt", confirmation = "ToshiakiPostScreen.kt"),
        // ふたばー風: the screen, its tools panel, and the one FutaberAttachment that every entry hands its picture to.
        "FutaberPostScreen.kt" to Form(sendGuard = "FutaberPostScreen.kt", confirmation = "FutaberPostScreen.kt"),
        "FutaberPostToolsPanel.kt" to Form(sendGuard = null, confirmation = null),
        "FutaberApp.kt" to Form(sendGuard = null, confirmation = null),
        // ふたったー風.
        "FtutterPost.kt" to Form(sendGuard = "FtutterPost.kt", confirmation = "FtutterPost.kt"),
    )

    /** Where the entries themselves are made. */
    private val sharedParts = setOf("PostFormWork.kt", "ImagePickerButton.kt", "ClipboardImage.kt", "FutaberPostMedia.kt")

    private class Form(val sendGuard: String?, val confirmation: String?)

    private val postEntry = Regex(
        """\b(rememberPostAttachmentPickerLauncher|rememberPostClipboardPaste|rememberMultipleImagePickerLauncher|rememberFutaberPostPhotoPicker|rememberPostFormWork|PostFormWork)\s*\("""
    )
    private val genericEntry = Regex(
        """\b(rememberAttachmentPickerLauncher|rememberClipboardImagePaste|rememberPurposeAttachmentPickerLauncher|rememberFutaberPurposePhotoPicker|rememberIncomingSharedImagePicker)\s*\("""
    )

    private fun code(name: String) = blankCommentsAndStrings(files.single { it.nameWithExtension == name }.text)

    @Test fun everyFileThatOpensAPostFormsEntryIsInTheTable() {
        val found = files.filter { postEntry.containsMatchIn(blankCommentsAndStrings(it.text)) }
            .map { it.nameWithExtension }.toSet() - sharedParts
        assertEquals("post forms (add a new one to the table with its send guard and confirmation)", postForms.keys, found)
    }

    /**
     * A file that keeps a post's attachment (SanitizedAttachment) opens no generic picker or paste: those hand their file
     * on with no request of the form, so a slower earlier one could still take a newer choice's place.
     */
    @Test fun aFormThatKeepsAPostsAttachmentOpensNoGenericEntry() {
        val found = files.filter { it.nameWithExtension !in sharedParts }.mapNotNull { file ->
            val code = blankCommentsAndStrings(file.text)
            if (!code.contains("SanitizedAttachment") && file.nameWithExtension !in postForms) return@mapNotNull null
            genericEntry.findAll(code).map { "${file.nameWithExtension}: ${it.groupValues[1]}" }.toList().takeIf { it.isNotEmpty() }
        }.flatten()
        assertEquals("generic pickers in files that keep a post's attachment", emptyList<String>(), found)
    }

    /** Every send waits while the form is at work, and says so instead of going with the picture before. */
    @Test fun everySendWaitsWhileTheFormIsAtWork() {
        val missing = postForms.values.mapNotNull { it.sendGuard }.distinct().filterNot { name ->
            val text = files.single { it.nameWithExtension == name }.text
            text.contains("POST_FORM_STILL_WORKING") || Regex("""ftutterPostCanSend\(sending, attachment\.holdsTheSend \|\| pasteImage\.busy""").containsMatchIn(text)
        }
        assertEquals("sends that do not wait for the form's work", emptyList<String>(), missing)
        // A form on the shared attachment part waits for its open questions too (compress? あぷ小?): a send pressed while
        // one was open went with the picture the person was replacing. The part says it in one place, holdsTheSend.
        val sends = postForms.values.mapNotNull { it.sendGuard }.toSet()
        val onThePart = files.filter { file -> file.nameWithExtension in sends && Regex("""attachment\.(pendingCompression|pendingUps)""").containsMatchIn(file.text) }
        assertTrue("no form found on the shared attachment part", onThePart.isNotEmpty())
        val notWaiting = onThePart.filterNot { file -> file.text.contains("attachment.holdsTheSend") }.map { it.nameWithExtension }
        assertEquals("forms on the shared part whose send does not wait for an open question", emptyList<String>(), notWaiting)
    }

    /** Every confirmation is taken of the form as it is and sends only while the form is still so. */
    @Test fun everyConfirmationSendsOnlyTheFormItWasTakenOf() {
        val missing = postForms.values.mapNotNull { it.confirmation }.distinct().filterNot { name ->
            val code = code(name)
            code.contains(".confirmation()") && code.contains("isAsConfirmed(")
        }
        assertEquals("confirmations that send what came after them", emptyList<String>(), missing)
        // A confirmation is not kept across the screen being made again: the form it was of may not have come back.
        val saved = postForms.values.mapNotNull { it.confirmation }.distinct().filter { name ->
            Regex("""(confirmOpen|sendConfirm)\s+by\s+rememberSaveable""").containsMatchIn(code(name))
        }
        assertEquals("confirmations restored after the screen was made again", emptyList<String>(), saved)
    }

    /**
     * A name an upload adds to the body goes in through the upload's own change (commitNow), so a form started over
     * while the file went up keeps its body, and the upload tells the name instead. The several-picture uploads added
     * every name that came back, into a body the person had cleared.
     */
    @Test fun everyNameAnUploadAddsGoesThroughItsChange() {
        val appends = files.flatMap { file ->
            Regex("""appendName\s*=\s*\{""").findAll(file.text).map { match ->
                // The lambda's text, up to its closing brace.
                var depth = 0
                var end = match.range.last
                while (end < file.text.length) {
                    when (file.text[end]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) break } }
                    end++
                }
                file.nameWithExtension to file.text.substring(match.range.first, end + 1)
            }.toList()
        }
        assertTrue("no name appends found", appends.size >= 5)
        val bypassing = appends.filterNot { (_, lambda) -> lambda.contains("commitNow(") }.map { it.first }
        assertEquals("name appends that do not go through the upload's change", emptyList<String>(), bypassing)
    }

    @Test fun theTableNamesFilesThatExist() {
        val names = files.map { it.nameWithExtension }.toSet()
        val named = postForms.keys + postForms.values.flatMap { listOfNotNull(it.sendGuard, it.confirmation) } + sharedParts
        assertTrue("names in the table that are gone: ${named - names}", (named - names).isEmpty())
    }
}
