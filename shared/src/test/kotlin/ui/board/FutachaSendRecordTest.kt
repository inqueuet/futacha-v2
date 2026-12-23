package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.network.PostKind
import com.valoser.futacha.shared.network.PostResultUnknownException
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult
import com.valoser.futacha.shared.ui.picker.POST_SEND_RESULT_UNKNOWN_NOTICE
import com.valoser.futacha.shared.ui.picker.POST_SEND_UNKNOWN_NOTICE
import com.valoser.futacha.shared.ui.picker.PostSendRun
import com.valoser.futacha.shared.ui.picker.PostSendsInThisProcess
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ふたちゃ's sends are recorded by the same part as every mode's ([com.valoser.futacha.shared.ui.picker.PostSendMarks]),
 * through the record its form's draft persistence fills ([FutachaSendRecord]). Before, the persistence wrote the mark by
 * watching the form: the request went without waiting for it, the mark went as soon as the send ended (an unknown result
 * included, and 1.5 s before the emptied draft was written), and a screen made anew during the send told "ended in the
 * middle" and removed the mark while the send still ran.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaSendRecordTest {
    @get:Rule val compose = createComposeRule()

    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/1001.htm"
    private val tabKey = compatTabKey(threadUrl)
    private val boardKey = compatBoardKey(boardUrl)
    private val owner = FutachaDraftOwner.Reply(tabKey)
    private val sent = FutachaDraftFields(comment = "送る本文")
    private val sends = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun end() {
        sends.cancel()
        PostSendsInThisProcess.asInANewProcessForTest()
        FutachaFormSends.asInANewProcessForTest()
    }

    private inner class Screen(val store: ClassicStore) {
        var fields by mutableStateOf(sent)
        var sending by mutableStateOf<FutachaSendAttempt?>(null)
        var screen by mutableStateOf(1)
        val messages = mutableListOf<String>()
        val record = FutachaSendRecord()
        val form = FutachaDraftFormBinding(sendRecord = record, read = { fields }, isOpen = { true }, restore = { fields = it }, sending = { sending })

        fun settle() {
            compose.waitForIdle()
            runBlocking { FutachaDraftWriter.answer { } }
            compose.waitForIdle()
        }

        fun recorded(): String? = runBlocking { store.loadSharedData()[futachaSendInFlightKey(owner)] }
        fun stored(): String? = runBlocking { store.loadDraft(tabKey)?.comment }
    }

    private fun withScreen(wrap: (ClassicStore) -> ClassicStore = { it }, block: Screen.() -> Unit) {
        val directory = Files.createTempDirectory("futacha-send-record").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            runBlocking {
                store.initialize()
                store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
                store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1001", "スレ",
                    insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
            }
            val screen = Screen(store)
            val used = wrap(store)
            compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
                // A new screen (a start after an end, or a screen made anew) is a new composition of the effect.
                if (screen.screen != 0) androidx.compose.runtime.key(screen.screen) {
                    FutachaDraftPersistenceEffect(used, fileSystem, owner, enabled = true, form = screen.form, onMessage = { screen.messages += it })
                }
            }}
            screen.settle()
            screen.block()
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    /** Starts a send through the form's record whose request waits for [answer]; returns when the request has begun. */
    private fun Screen.startSend(answer: CompletableDeferred<ThreadActionRunResult<String?>>, seenAtRequest: (String?) -> Unit = {}):
        CompletableDeferred<PostSendRun<ThreadActionRunResult<String?>>> {
        val started = CompletableDeferred<Unit>()
        val run = CompletableDeferred<PostSendRun<ThreadActionRunResult<String?>>>()
        sends.launch {
            run.complete(record.whileSending(FutachaSendAttempt(sent), { "refused" }) {
                seenAtRequest(recorded())
                started.complete(Unit)
                answer.await()
            })
        }
        runBlocking { started.await() }
        sending = FutachaSendAttempt(sent)
        settle()
        return run
    }

    @Test fun theRecordIsWrittenBeforeTheRequestGoes() = withScreen {
        var atRequest: String? = null
        val answer = CompletableDeferred<ThreadActionRunResult<String?>>()
        val run = startSend(answer) { atRequest = it }
        assertEquals("sending", atRequest)
        answer.complete(ThreadActionRunResult.Failure(IllegalStateException("refused")))
        runBlocking { run.await() }
        sending = null
        settle()
        assertNull(recorded(), "a refused send leaves no record")
        assertEquals(sent.comment, stored(), "and its text stays")
    }

    /** The app ends with the send in flight: the next start keeps the text and says the post may have gone, once. */
    @Test fun aStartAfterAnEndInFlightKeepsTheTextAndSaysItMayHaveGone() = withScreen {
        val run = startSend(CompletableDeferred())
        assertEquals(sent.comment, stored(), "kept while in flight")
        // The end: nothing of the send ends; the next screen starts with an empty form, in a new process.
        screen = 0
        settle()
        PostSendsInThisProcess.asInANewProcessForTest()
        FutachaFormSends.asInANewProcessForTest()
        sending = null
        fields = FutachaDraftFields()
        screen = 2
        settle()
        compose.waitUntil(5_000) { fields == sent }
        settle()
        assertEquals(listOf(POST_SEND_UNKNOWN_NOTICE), messages)
        assertNull(recorded(), "told once")
        run.cancel()
    }

    /** A screen made anew while its send runs is not told, and the record stays for the send to end. */
    @Test fun aScreenMadeAnewDuringItsSendIsNotToldAndKeepsTheRecord() = withScreen {
        val answer = CompletableDeferred<ThreadActionRunResult<String?>>()
        val run = startSend(answer)
        screen = 2
        settle()
        assertTrue(messages.isEmpty(), "its own send is still going")
        assertEquals("sending", recorded())
        answer.complete(ThreadActionRunResult.Failure(PostResultUnknownException(PostKind.Reply, "cut off")))
        runBlocking { run.await() }
        assertEquals("unknown", recorded(), "an unknown result keeps the record")
    }

    /** An accepted send: the emptied form is written at once, and only then does the record go. */
    @Test fun anAcceptedSendsRecordGoesWithTheEmptiedDraftWithoutWaiting() = withScreen {
        val answer = CompletableDeferred<ThreadActionRunResult<String?>>()
        val run = startSend(answer)
        answer.complete(ThreadActionRunResult.Success("1002"))
        runBlocking { run.await() }
        assertEquals("accepted", recorded(), "taken, and the draft still holds the sent text")
        fields = FutachaDraftFields() // the form cleared by the success
        sending = null
        // No clock moved: before, the emptied draft waited for the delayed write.
        settle()
        assertNull(stored())
        assertNull(recorded())
    }

    /**
     * A write of the sent text asked before the post was taken, landing after it: the record stays until the write asked
     * after it (the emptied form) lands. Only that one shows the sent text gone.
     */
    @Test fun aWriteOfTheSentTextLandingLateDoesNotEndTheRecord() {
        val gate = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        var gated = false
        withScreen(wrap = { real ->
            object : ClassicStore by real {
                override suspend fun changeDraft(
                    tabKey: String,
                    change: (com.valoser.futacha.shared.classic.ClassicReplyDraft?) -> com.valoser.futacha.shared.classic.DraftChange<com.valoser.futacha.shared.classic.ClassicReplyDraft>,
                ): com.valoser.futacha.shared.classic.DraftChange<com.valoser.futacha.shared.classic.ClassicReplyDraft> {
                    if (gated) gate.receive()
                    return real.changeDraft(tabKey, change)
                }
            }
        }) {
            // An earlier text is stored first, so the send's own text is a write of its own.
            fields = FutachaDraftFields(comment = "前の本文")
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(FUTACHA_DRAFT_DEBOUNCE_MILLIS + 500L)
            settle()
            compose.waitUntil(5_000) { stored() == "前の本文" }
            gated = true
            val answer = CompletableDeferred<ThreadActionRunResult<String?>>()
            val started = CompletableDeferred<Unit>()
            val run = CompletableDeferred<PostSendRun<ThreadActionRunResult<String?>>>()
            sends.launch { run.complete(record.whileSending(FutachaSendAttempt(sent), { "refused" }) { started.complete(Unit); answer.await() }) }
            runBlocking { started.await() }
            fields = sent
            sending = FutachaSendAttempt(sent) // asks the write of the sent text: held at the gate
            compose.waitForIdle()
            answer.complete(ThreadActionRunResult.Success("1002"))
            runBlocking { run.await() }
            fields = FutachaDraftFields()
            sending = null // asks the write of the emptied form, behind the first
            compose.waitForIdle()
            gate.trySend(Unit) // the sent text lands
            compose.waitUntil(5_000) { stored() == sent.comment }
            assertEquals("accepted", recorded(), "the sent text is stored: the record stays")
            gate.trySend(Unit) // the emptied form lands
            compose.waitUntil(5_000) { recorded() == null }
            assertNull(stored())
        }
    }

    /** An unknown result keeps the record, told at the next start in its own words. */
    @Test fun anUnknownResultIsToldAtTheNextStart() = withScreen {
        val answer = CompletableDeferred<ThreadActionRunResult<String?>>()
        val run = startSend(answer)
        answer.complete(ThreadActionRunResult.Failure(PostResultUnknownException(PostKind.Reply, "cut off")))
        runBlocking { run.await() }
        sending = null
        settle()
        assertEquals("unknown", recorded())
        screen = 0
        settle()
        PostSendsInThisProcess.asInANewProcessForTest()
        FutachaFormSends.asInANewProcessForTest()
        fields = FutachaDraftFields()
        screen = 2
        settle()
        compose.waitUntil(5_000) { fields == sent }
        settle()
        assertEquals(listOf(POST_SEND_RESULT_UNKNOWN_NOTICE), messages)
    }
}
