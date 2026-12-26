package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.scrubVideoLocationText

// Gemini 12-07 r2 R2-M02 / R2-M04 (compat posting form): the attachment work was guarded by one switch that any
// finishing piece turned off (a save ended the wait of the compression still running, a reopened draft's save that
// of a picture still losing its place); a picture chosen first but ready last replaced the later one; a failure while
// a picture lost its place crashed the app (a bare launch).
class CompatAttachmentWorkTest {
    @Test fun theFormWaitsUntilTheLastPieceOfWorkEnds() = kotlinx.coroutines.runBlocking {
        val work = ToshiakiAttachmentWork(com.valoser.futacha.shared.ui.picker.PostFormWork("toshiaki:wait") { "toshiaki:wait" })
        val compression = kotlinx.coroutines.Job()
        val save = kotlinx.coroutines.Job()
        val _ = work.follow(compression)
        val _ = work.follow(save)
        save.complete()
        assertTrue(work.busy, "the compression still runs")
        compression.cancel()
        compression.join()
        assertFalse(work.busy)
        val pick = work.newPick()
        val running = kotlinx.coroutines.CompletableDeferred<Unit>()
        val read = work.form.start(this, pick) { running.await() }!!
        assertTrue(work.busy, "the pick's own read counts too")
        running.complete(Unit)
        read.join()
        assertFalse(work.busy)
    }

    @Test fun aLaterChoiceWinsOverAnEarlierOneReadyLate() {
        val work = ToshiakiAttachmentWork(com.valoser.futacha.shared.ui.picker.PostFormWork("toshiaki:later") { "toshiaki:later" })
        val first = work.newPick()
        val second = work.newPick()
        assertFalse(work.isLatest(first))
        assertTrue(work.isLatest(second))
    }

    private val screen = java.io.File("src/main/kotlin/ui/toshiaki/ToshiakiPostScreen.kt").readText()
    private fun body(signature: String): String {
        val start = screen.indexOf(signature)
        assertTrue(start >= 0, signature)
        return screen.substring(start, screen.indexOf("\n    }\n", start))
    }

    @Test fun everyAttachmentStepIsCountedAndChecksItIsStillTheLatestChoice() {
        assertFalse(screen.contains("savingAttachment"), "one counter, no switch")
        assertFalse(screen.contains("handedOff"), "no step ends the wait of another")
        val accept = body("    fun acceptAttachment(picked: ImageData) {")
        assertTrue(accept.contains("val pick = attachmentWork.newPick()"), "asked as the picture is handed over")
        assertTrue(accept.contains("formWork.start(scope, pick)"), "counted while it runs")
        val take = body("    suspend fun takeAttachment(picked: ImageData, pick: ToshiakiPick): Boolean {")
        assertTrue(take.contains("if (!attachmentWork.isLatest(pick)) return false"))
        val persist = body("    fun persistAcceptedAttachment(")
        assertTrue(persist.indexOf("if (!attachmentWork.isLatest(pick))") in 0 until persist.indexOf("persistCompatPostAttachment("))
        val stale = persist.indexOf("if (!attachmentWork.isLatest(pick)) {", persist.indexOf(".onSuccess { persistedLocator ->"))
        assertTrue(stale > persist.indexOf(".onSuccess { persistedLocator ->"), "checked again once written")
        assertTrue(stale < persist.indexOf("attachmentLocator = persistedLocator"))
        assertTrue(persist.substring(stale).contains("deleteCompatPostAttachment(localFileSystem, persistedLocator"), "its file goes")
        assertTrue(persist.contains("attachmentWork.follow(save)"), "the save is counted")
    }

    @Test fun aFailureWhileAPictureLosesItsPlaceIsToldNotACrash() {
        val take = body("    suspend fun takeAttachment(picked: ImageData, pick: ToshiakiPick): Boolean {")
        assertTrue(take.contains("runSuspendCatchingPreservingCancellation {"))
        assertFalse(take.contains("scope.launch"))
        // The あぷ小 pick runs inside the pick's own change (picking again cancels it), so it catches its own failure and
        // tells it; it starts no coroutine of its own.
        val ups = body("    suspend fun acceptUpsAttachment(picked: ImageData, pick: ToshiakiPick) {")
        assertTrue(ups.contains("runSuspendCatchingPreservingCancellation {"))
        assertTrue(ups.contains(".onFailure { failure -> message = failure.toCompatUserMessage("))
        assertFalse(ups.contains("scope.launch"))
    }

    @Test fun aCopyMadeForTheBoxesIsScrubbedWithoutAnotherCopy() {
        val own = "x +35.6895+139.6917+040.0/ y".encodeToByteArray()
        val expected = scrubVideoLocationText(own.copyOf())
        val scrubbed = scrubVideoLocationText(own, inPlace = true)
        assertSame(own, scrubbed)
        assertContentEquals(expected, scrubbed)
        val shared = "x +35.6895+139.6917+040.0/ y".encodeToByteArray()
        val copy = scrubVideoLocationText(shared)
        assertEquals("x +35.6895+139.6917+040.0/ y", shared.decodeToString(), "not in place: the caller's bytes stay")
        assertContentEquals(expected, copy)
    }
}
