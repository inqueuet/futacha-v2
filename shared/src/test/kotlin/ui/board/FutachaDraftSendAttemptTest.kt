package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A send fixes what it took from the form. While it is in flight that text stays the stored draft, marked as being sent
 * (it may not go through, and an end of the app before the send ended lost it: the draft used to go when the send
 * began); a start after such an end says the post may have gone. What is written in the form after the send began is a
 * draft of its own and is kept.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaDraftSendAttemptTest {
    @get:Rule val compose = createComposeRule()

    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/1001.htm"
    private val tabKey = compatTabKey(threadUrl)
    private val boardKey = compatBoardKey(boardUrl)
    private val sent = FutachaDraftFields(comment = "送る本文")

    /** Runs [steps] with a form showing [sent] and a stored draft of an earlier text; the stored comment after leaving. */
    private fun storedAfter(steps: (setFields: (FutachaDraftFields) -> Unit, setSending: (FutachaSendAttempt?) -> Unit) -> Unit): String? {
        val directory = Files.createTempDirectory("futacha-draft-send").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            runBlocking {
                store.initialize()
                store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
                store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1001", "スレ",
                    insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
                store.saveDraft(ClassicReplyDraft(tabKey, comment = sent.comment, updatedAtEpochMillis = 1L))
            }
            var fields by mutableStateOf(FutachaDraftFields())
            var sending by mutableStateOf<FutachaSendAttempt?>(null)
            var shown by mutableStateOf(true)
            val form = FutachaDraftFormBinding(read = { fields }, isOpen = { true }, restore = { fields = it }, sending = { sending })
            compose.setContent {
                if (shown) {
                    FutachaDraftPersistenceEffect(
                        store, fileSystem, FutachaDraftOwner.Reply(tabKey), enabled = true, form = form, onMessage = {}
                    )
                }
            }
            // The restore reads the store off the main thread, which waitForIdle does not wait for.
            compose.waitUntil(5_000) { fields == sent }
            runBlocking { FutachaDraftWriter.run { } }
            assertEquals(sent, fields, "the stored draft was restored into the form")
            steps({ fields = it; compose.waitForIdle() }, { sending = it; compose.waitForIdle() })
            shown = false
            compose.waitForIdle()
            runBlocking { FutachaDraftWriter.run { } }
            return runBlocking { store.loadDraft(tabKey)?.comment }
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test fun theSentTextIsKeptWhileItsSendIsInFlight() {
        assertEquals(sent.comment, storedAfter { _, setSending -> setSending(FutachaSendAttempt(sent)) })
    }

    /** The app ends with the send in flight: the next start keeps the text and says the post may have gone, once. */
    @Test fun aStartAfterAnEndInFlightKeepsTheTextAndSaysItMayHaveGone() {
        val directory = Files.createTempDirectory("futacha-draft-send-end").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            runBlocking {
                store.initialize()
                store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
                store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1001", "スレ",
                    insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
            }
            var fields by mutableStateOf(sent)
            var sending by mutableStateOf<FutachaSendAttempt?>(null)
            var screen by mutableStateOf(1)
            val messages = mutableListOf<String>()
            val form = FutachaDraftFormBinding(read = { fields }, isOpen = { true }, restore = { fields = it }, sending = { sending })
            compose.setContent {
                // A new screen (a start after the end) is a new composition of the effect.
                if (screen != 0) androidx.compose.runtime.key(screen) {
                    FutachaDraftPersistenceEffect(store, fileSystem, FutachaDraftOwner.Reply(tabKey), enabled = true, form = form, onMessage = { messages += it })
                }
            }
            compose.waitForIdle()
            runBlocking { FutachaDraftWriter.run { } }
            sending = FutachaSendAttempt(sent)
            compose.waitForIdle()
            runBlocking { FutachaDraftWriter.run { } }
            assertEquals(sent.comment, runBlocking { store.loadDraft(tabKey)?.comment }, "kept while in flight")
            assertTrue(runBlocking { store.loadSharedData() }.containsKey(futachaSendInFlightKey(FutachaDraftOwner.Reply(tabKey))))
            // The end: the screen goes with the send still in flight (nothing of the send ends); the next screen starts
            // with an empty form and no send.
            screen = 0
            compose.waitForIdle()
            runBlocking { FutachaDraftWriter.run { } }
            assertEquals(sent.comment, runBlocking { store.loadDraft(tabKey)?.comment }, "kept when the screen went")
            sending = null
            fields = FutachaDraftFields()
            screen = 2
            // The stored draft is read in the writer's queue, off the main thread: let that read end before waiting.
            compose.waitForIdle()
            runBlocking { FutachaDraftWriter.run { } }
            compose.waitForIdle()
            compose.waitUntil(5_000) { fields == sent }
            runBlocking { FutachaDraftWriter.run { } }
            compose.waitForIdle()
            assertEquals(listOf(FUTACHA_DRAFT_SEND_UNKNOWN_NOTICE), messages)
            assertFalse(runBlocking { store.loadSharedData() }.containsKey(futachaSendInFlightKey(FutachaDraftOwner.Reply(tabKey))), "told once")
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test fun aSendThatWentThroughTakesTheDraftAndItsMark() {
        assertNull(storedAfter { setFields, setSending ->
            setSending(FutachaSendAttempt(sent))
            setFields(FutachaDraftFields()) // the form cleared by the success
            setSending(null)
        })
    }

    @Test fun anEditMadeWhileTheSendIsInFlightIsKept() {
        val edited = "送る本文\n追記"
        assertEquals(edited, storedAfter { setFields, setSending ->
            setSending(FutachaSendAttempt(sent))
            setFields(FutachaDraftFields(comment = edited))
        })
    }

    /** Kept by the delayed write too, before the screen is left (the app may end there). */
    @Test fun anEditMadeWhileTheSendIsInFlightIsWrittenWithoutLeaving() {
        val directory = Files.createTempDirectory("futacha-draft-send-stay").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            runBlocking {
                store.initialize()
                store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
                store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1001", "スレ",
                    insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
            }
            var fields by mutableStateOf(sent)
            var sending by mutableStateOf<FutachaSendAttempt?>(null)
            val form = FutachaDraftFormBinding(read = { fields }, isOpen = { true }, restore = { fields = it }, sending = { sending })
            compose.setContent {
                FutachaDraftPersistenceEffect(store, fileSystem, FutachaDraftOwner.Reply(tabKey), enabled = true, form = form, onMessage = {})
            }
            compose.waitForIdle()
            // The stored draft is read in the writer's queue, off the main thread: the clock below must not move before
            // that read ends (the wait for the delayed write starts only then, and a slow store missed it).
            runBlocking { FutachaDraftWriter.run { } }
            compose.waitForIdle()
            sending = FutachaSendAttempt(sent)
            compose.waitForIdle()
            fields = FutachaDraftFields(comment = "送る本文\n追記")
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(FUTACHA_DRAFT_DEBOUNCE_MILLIS + 500L)
            compose.waitForIdle()
            runBlocking { FutachaDraftWriter.run { } }
            assertEquals("送る本文\n追記", runBlocking { store.loadDraft(tabKey)?.comment })
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test fun aNewTextWrittenAfterTheFormWasClearedIsKept() {
        assertEquals("別の返信", storedAfter { setFields, setSending ->
            setSending(FutachaSendAttempt(sent))
            setFields(FutachaDraftFields())
            setFields(FutachaDraftFields(comment = "別の返信"))
        })
    }

    @Test fun aSendThatEndedLeavesTheFormsTextToBeKept() {
        assertEquals(sent.comment, storedAfter { _, setSending ->
            setSending(FutachaSendAttempt(sent))
            setSending(null) // failed: the form still shows the text
        })
    }

    @Test fun anAttemptComparesEveryFieldAndThePictureByWhatItIs() {
        val picture = ImageData(byteArrayOf(1, 2, 3), "a.jpg")
        val attempt = FutachaSendAttempt(FutachaDraftFields(name = "n", subject = "s", comment = "c", image = picture))
        assertTrue(attempt.isStillShownBy(FutachaDraftFields(name = "n", subject = "s", comment = "c", image = picture.copy(bytes = byteArrayOf(1, 2, 3)))))
        // The name and the mail are posted too: a change of only them, made while the send is in flight, is a draft.
        assertFalse(attempt.isStillShownBy(FutachaDraftFields(subject = "s", comment = "c", image = picture)))
        assertFalse(attempt.isStillShownBy(FutachaDraftFields(subject = "s", comment = "c")))
        assertFalse(attempt.isStillShownBy(FutachaDraftFields(subject = "s", comment = "c", image = ImageData(byteArrayOf(1, 2, 4), "a.jpg"))))
        assertFalse(attempt.isStillShownBy(FutachaDraftFields(subject = "s2", comment = "c", image = picture)))
        assertFalse(FutachaSendAttempt(FutachaDraftFields(comment = "c")).isStillShownBy(FutachaDraftFields(comment = "c", image = picture)))
    }
}
