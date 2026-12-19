package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The toshiaki posting form's commands and attachment files. Every way in to a command (the toolbar's buttons and long
 * presses, the "その他" menu, the top bar's menu) goes through one gate, `ToshiakiPostCommands`, whose check is the
 * one "the form is at work" of the screen (`postBusy`); before, the menu only checked that a command existed. An
 * attachment file goes only through `ToshiakiRetiredAttachments` (after a draft without it was saved), or, never named
 * by the form, when a newer choice took its place; before, a replaced file was removed before the next draft save.
 */
class PostFormArchitectureTest {
    private fun file(name: String) = ProductionCode.files.single { it.nameWithExtension == name }.text
    private val screen get() = file("ToshiakiPostScreen.kt")
    private val body get() = file("ToshiakiPostBody.kt")

    /** The body is given the commands, and no command of its own: its function-type parameters are these. */
    @Test fun theBodyRunsCommandsOnlyThroughTheGate() {
        val parameters = body.substringAfter("internal fun ToshiakiPostBody(").substringBefore(") {\n")
        val functionTyped = Regex("""(\w+):\s*(?:suspend\s*)?\([^)]*\)\s*->""").findAll(parameters).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("acceptAttachment", "launchVideoPreview", "leaveFn", "onToolbarEdit", "openHelpFn"), functionTyped)
        assertTrue(parameters.contains("commands: ToshiakiPostCommands"))
        for (raw in listOf("attachmentWork.busy", "clipboardPaste.busy", "resolvedPostActions", "actions[")) {
            assertTrue(raw, raw !in body)
        }
    }

    /** "The form is at work" is written once, and the menu and the commands read it. */
    @Test fun theScreenChecksTheFormsWorkInOnePlace() {
        assertEquals(1, Regex("""attachmentWork\.busy""").findAll(screen).count())
        assertTrue(screen.contains("fun postBusy(): Boolean = sending || attachmentWork.busy || upsUploadInProgress || clipboardPaste.busy || openingHelp"))
        assertTrue(screen.contains("ToshiakiPostCommands({ postBusy() }, postActions"))
        assertEquals(2, Regex("""\bpostActions\b""").findAll(screen).count())
        val popup = screen.substringAfter("internal fun SecondaryToolbarOverflowPopup(")
        assertTrue(popup.substringBefore(") {").contains("commands: ToshiakiPostCommands"))
        assertTrue("actions[" !in popup)
    }

    /** The attachment files of the form: removed by the part, or one the form never named that a newer choice replaced. */
    @Test fun anAttachmentFileGoesOnlyAfterADraftWithoutIt() {
        val deletes = Regex("""deleteCompatPostAttachment\(""").findAll(screen).map { match ->
            screen.substring(0, match.range.first).lines().size
        }.toList()
        assertEquals(2, deletes.size)
        val part = screen.substringAfter("val retiredAttachments = remember(ownerKey, fileSystem) {").substringBefore("\n    }\n")
        assertTrue(part.contains("deleteCompatPostAttachment(files, locator, deleteContainer = true)"))
        val stale = screen.substringAfter("if (!attachmentWork.isLatest(pick)) {\n                        if (persistedLocator != attachmentLocator) {")
            .substringBefore("return@onSuccess")
        assertTrue(stale.contains("deleteCompatPostAttachment(localFileSystem, persistedLocator, deleteContainer = true)"))
        // The reset keeps the opening attachment again through the same lasting save, never in the screen's scope.
        val reset = screen.substringAfter("\"reset\" to {").substringBefore("\"discard\" to")
        assertTrue(reset.contains("persistAcceptedAttachment(restored, pick, onKept = { initialAttachmentLocator = it })"))
        assertTrue("persistCompatPostAttachment" !in reset && "launchScreenAction" !in reset)
        // The discard removes the draft first, then the files.
        val discard = screen.substringAfter("discardConfirm = false\n                    val _ = startFormOver()").substringBefore("leave()")
        assertTrue(discard.indexOf("store.deleteDraft(tab.key)") in 0 until discard.indexOf("retiredAttachments.draftDeleted"))
    }

    /** The network info writes into the form only through the rounds a reset, a discard and a send start over. */
    @Test fun theNetworkInfoAnswersOnlyTheRoundItWasAskedIn() {
        val info = screen.substringAfter("\"network_info\" to {").substringBefore("\"model_info\"")
        assertTrue(info.contains("rounds.answerFor({ fetchCompatPostNetworkInfo("))
        assertEquals(1, Regex("""fetchCompatPostNetworkInfo\(""").findAll(screen).count())
        assertTrue(screen.substringAfter("fun requestSend() {").substringBefore("val destinationWarning").contains("rounds.startOver()"))
        assertTrue(screen.substringAfter("\"reset\" to {").substringBefore("editedDraftFields").contains("startFormOver()"))
    }
}
