package com.valoser.futacha.shared.ui.picker

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.network.PostKind
import com.valoser.futacha.shared.network.PostResultUnknownException
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The record of a post being sent ([PostSendMarks]). Before, it went for every ending and before the form's draft was
 * cleared, a send went though the record could not be written, a failed read was taken for "nothing", and a second send
 * of the same form ran beside the first.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class PostSendMarksTest {
    private val reply = PostSendKey("ftutter", "may-b", "123")
    private val build = PostSendKey("ftutter", "may-b", null)

    @AfterTest fun forget() = PostSendsInThisProcess.asInANewProcessForTest()

    internal fun withStore(block: suspend (ClassicStore) -> Unit): Unit = runBlocking {
        val root = Files.createTempDirectory("futacha-send-mark").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            block(store)
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun ClassicStore.recorded(key: PostSendKey): String? = loadSharedData()[key.storageKey]

    /** A kill mid-send: the send never returns, and the next process starts with nothing in memory. */
    @Test fun aSendTheAppEndedDuringIsToldUntilSeen() = withStore { store ->
        coroutineScope {
            val started = CompletableDeferred<Unit>()
            val send = launch { PostSendMarks(store).whileSending(reply, { PostSendEnd.Accepted }) { started.complete(Unit); awaitCancellation() } }
            started.await()
            PostSendsInThisProcess.asInANewProcessForTest()
            assertEquals(PostSendLeftover.EndedMidSend, PostSendMarks(store).leftover(reply))
            assertEquals(PostSendLeftover.EndedMidSend, PostSendMarks(store).leftover(reply), "told again while unseen")
            assertEquals(PostSendLeftover.None, PostSendMarks(store).leftover(build), "only for that form")
            PostSendMarks(store).seen(reply)
            assertEquals(PostSendLeftover.None, PostSendMarks(store).leftover(reply), "seen, gone")
            send.cancel()
        }
    }

    /** How a send ends decides what stays: refused, nothing; unknown (or cancelled mid-request), "unknown"; taken, "accepted". */
    @Test fun eachEndingKeepsWhatItSays() = withStore { store ->
        val marks = PostSendMarks(store)
        assertEquals(PostSendRun.Sent("1"), marks.whileSending(reply, { PostSendEnd.Refused }) { "1" })
        assertEquals(null, store.recorded(reply), "an answer that said no")
        assertFailsWith<IOException> { marks.whileSending(reply, { PostSendEnd.Accepted }) { throw IOException("refused") } }
        assertEquals(null, store.recorded(reply), "a failure that said no")
        assertFailsWith<PostResultUnknownException> {
            marks.whileSending(reply, { PostSendEnd.Accepted }) { throw PostResultUnknownException(PostKind.Reply, "cut off") }
        }
        assertEquals("unknown", store.recorded(reply), "an unknown result")
        PostSendsInThisProcess.asInANewProcessForTest()
        assertEquals(PostSendLeftover.Unknown, marks.leftover(reply))
        marks.seen(reply)
        coroutineScope {
            val started = CompletableDeferred<Unit>()
            val send = launch { marks.whileSending(reply, { PostSendEnd.Accepted }) { started.complete(Unit); awaitCancellation() } }
            started.await()
            send.cancelAndJoin()
        }
        assertEquals("unknown", store.recorded(reply), "a cancel while the request may have gone")
        marks.seen(reply)
        // Cancelled before it started: nothing was recorded.
        coroutineScope {
            val send = async(start = CoroutineStart.LAZY) { marks.whileSending(reply, { PostSendEnd.Accepted }) { "never" } }
            send.cancel()
        }
        assertEquals(null, store.recorded(reply), "a cancel before the start")
        assertEquals(PostSendRun.Sent("2"), marks.whileSending(reply, { PostSendEnd.Accepted }) { "2" })
        assertEquals("accepted", store.recorded(reply), "taken: until its draft is cleared")
        assertEquals(PostSendLeftover.None, marks.leftover(reply), "this process clears it: not a leftover")
        marks.seen(reply)
        assertEquals("accepted", store.recorded(reply), "an opening does not remove what this process clears")
        marks.sentDraftCleared(reply)
        assertEquals(null, store.recorded(reply))
    }

    /** One send of a form at a time in this process; the form opened again during its own send is not told. */
    @Test fun aSecondSendOfTheSameFormIsRefusedAndTheFormOpenedMeanwhileIsNotTold() = withStore { store ->
        coroutineScope {
            val started = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<String>()
            val first = async { PostSendMarks(store).whileSending(reply, { PostSendEnd.Accepted }) { started.complete(Unit); answer.await() } }
            started.await()
            var secondSent = false
            assertEquals(
                PostSendRun.NotSent(PostNotSent.AlreadySending),
                PostSendMarks(store).whileSending(reply, { PostSendEnd.Accepted }) { secondSent = true; "2" },
            )
            assertTrue(!secondSent)
            assertEquals(PostSendRun.Sent("b"), PostSendMarks(store).whileSending(build, { PostSendEnd.Refused }) { "b" }, "another form goes")
            assertEquals(PostSendLeftover.None, PostSendMarks(store).leftover(reply), "its own send is still going")
            PostSendMarks(store).seen(reply)
            assertEquals("sending", store.recorded(reply), "not removed under the send")
            answer.complete("1")
            assertEquals(PostSendRun.Sent("1"), first.await())
        }
    }

    /** A record that cannot be written refuses the send once, told; the next press goes without it. */
    @Test fun aRecordThatCannotBeWrittenRefusesOnceAndTheNextPressGoes() = withStore { real ->
        val failing = object : ClassicStore by real {
            override suspend fun saveSharedData(values: Map<String, String?>) = throw IOException("disk full")
        }
        var sent = 0
        assertEquals(PostSendRun.NotSent(PostNotSent.NotRecorded), PostSendMarks(failing).whileSending(reply, { PostSendEnd.Accepted }) { sent++ })
        assertEquals(0, sent, "nothing went")
        assertEquals(PostSendRun.Sent(0), PostSendMarks(failing).whileSending(reply, { PostSendEnd.Accepted }) { sent++ })
        assertEquals(1, sent)
        assertEquals(PostSendRun.NotSent(PostNotSent.NotRecorded), PostSendMarks(failing).whileSending(reply, { PostSendEnd.Accepted }) { sent++ }, "once more each time")
        // A cancel stays a cancel through the record.
        val cancelling = object : ClassicStore by real {
            override suspend fun saveSharedData(values: Map<String, String?>) = throw CancellationException("gone")
        }
        val _ = assertFailsWith<CancellationException> { PostSendMarks(cancelling).whileSending(build, { PostSendEnd.Accepted }) { sent++ } }
    }

    /** A record that cannot be read is its own answer, never "nothing". */
    @Test fun aRecordThatCannotBeReadIsNotTakenForNone() = withStore { real ->
        val unreadable = object : ClassicStore by real {
            override suspend fun loadSharedData(): Map<String, String> = throw IOException("unreadable")
        }
        assertEquals(PostSendLeftover.NotRead, PostSendMarks(unreadable).leftover(reply))
    }

    /** A leftover not seen yet (the opening could not read it) is told by the send first; the next press goes. */
    @Test fun aLeftoverNotSeenIsToldBeforeTheSendAndTheNextPressGoes() = withStore { store ->
        store.saveSharedData(mapOf(reply.storageKey to "1")) // what an earlier version left
        var sent = 0
        assertEquals(
            PostSendRun.NotSent(PostNotSent.LeftoverNotSeen(PostSendLeftover.EndedMidSend)),
            PostSendMarks(store).whileSending(reply, { PostSendEnd.Accepted }) { sent++ },
        )
        assertEquals(0, sent)
        assertEquals(PostSendRun.Sent(0), PostSendMarks(store).whileSending(reply, { PostSendEnd.Refused }) { sent++ })
    }

    /**
     * A kill at every step of a send whose draft is cleared after it was taken, and after every answer: after the
     * restart, a form whose text comes back after a request went always tells something, and only what it may say.
     * Starts from a stored draft. Before, the record went before the draft was cleared, and with an unknown answer.
     */
    @Test fun aKillAtEveryStepNeverGivesTheTextBackSilentlyAfterARequestWent() {
        val draftKey = com.valoser.futacha.shared.classic.CLASSIC_SHARED_DATA_KEY_PREFIX + "test.draft"
        var cases = 0
        for (answer in listOf(PostSendEnd.Accepted, PostSendEnd.Refused, PostSendEnd.Unknown)) {
            for (killAt in 0..5) {
                withStore { real ->
                    PostSendsInThisProcess.asInANewProcessForTest()
                    real.saveSharedData(mapOf(draftKey to "送る本文"))
                    var writes = 0
                    var dead = false
                    var requests = 0
                    // A write at the kill does not land, and nothing after it does: the process is gone.
                    val dying = object : ClassicStore by real {
                        override suspend fun saveSharedData(values: Map<String, String?>) {
                            if (dead || writes++ == killAt) {
                                dead = true
                                throw IOException("killed")
                            }
                            real.saveSharedData(values)
                        }
                    }
                    val marks = PostSendMarks(dying)
                    val run = runCatching {
                        marks.whileSending(reply, { answer }) {
                            requests++
                            // The request went; a kill here loses its answer.
                            if (killAt == 5) {
                                dead = true
                                throw IOException("killed")
                            }
                            "1"
                        }
                    }.getOrNull()
                    if (!dead && run is PostSendRun.Sent && answer == PostSendEnd.Accepted) {
                        // The mode clears the sent draft, then says so.
                        runCatching { dying.saveSharedData(mapOf(draftKey to null)) }
                        if (!dead) marks.sentDraftCleared(reply)
                    }
                    PostSendsInThisProcess.asInANewProcessForTest()
                    val textBack = real.loadSharedData()[draftKey] != null
                    val told = PostSendMarks(real).leftover(reply)
                    val case = "answer $answer, kill at $killAt"
                    if (requests > 0 && textBack && answer != PostSendEnd.Refused) {
                        assertTrue(told != PostSendLeftover.None, "$case: the text came back after a request went, and nothing is told")
                    }
                    if (requests == 0) assertEquals(PostSendLeftover.None, told, "$case: nothing went, nothing is told")
                    if (told == PostSendLeftover.Accepted) assertEquals(PostSendEnd.Accepted, answer, "$case: only a taken post says it went")
                    cases++
                }
            }
        }
        assertEquals(18, cases)
    }

    @Test fun theKeysOfDifferentFormsDiffer() {
        val keys = listOf(
            PostSendKey("ftutter", "may-b", "1"), PostSendKey("ftutter", "may-b", "2"), PostSendKey("ftutter", "may-b", null),
            PostSendKey("toshiaki", "may-b", "1"), PostSendKey("ftutter", "img-b", "1"),
            PostSendKey.futacha(true, "k"), PostSendKey.futacha(false, "k"),
        ).map { it.storageKey }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { it.startsWith(com.valoser.futacha.shared.classic.CLASSIC_SHARED_DATA_KEY_PREFIX) })
    }
}
