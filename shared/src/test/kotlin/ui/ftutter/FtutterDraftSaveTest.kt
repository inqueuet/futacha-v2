package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.classic.StoredRewrite
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The post sheet's draft and the posts that failed to send. The sheet said the text was kept and closed when the drafts
 * refused it; marked a draft kept before the write, so a refused one was never tried again; skipped the draft while a
 * send waited; and one slot held the last failed post, so another post's sheet took or replaced its picture, and the
 * picture came back with older text.
 */
class FtutterDraftSaveTest {
    private fun picture(name: String) = SanitizedAttachment.forTest(ImageData(byteArrayOf(1, 2, 3), name))
    private fun draft(text: String) = FtutterDraft("", "", "", text, "")

    @Test fun onlyAWrittenOrUnchangedDraftTheDraftsTookIsKept() {
        for (write in FtutterStoredWrite.entries) for (refused in listOf(false, true)) {
            val expected = when {
                write == FtutterStoredWrite.Failed -> FtutterDraftSave.Failed
                write == FtutterStoredWrite.Refused || refused -> FtutterDraftSave.Refused
                else -> FtutterDraftSave.Saved
            }
            assertEquals(expected, ftutterDraftSaveOf(write, refused), "$write refused=$refused")
        }
    }

    private sealed interface Event {
        val key: String
        data class Failed(override val key: String, val text: String) : Event
        data class Sent(override val key: String) : Event
        data class Closed(override val key: String) : Event
    }

    /**
     * Every sequence of three events over two drafts (a failure with its own text, a send, a close): a draft's failed post
     * is there exactly when its own last event was a failure, with that failure's text and picture, whatever the other
     * draft did meanwhile.
     */
    @Test fun eachDraftsFailedPostIsItsOwnWhateverTheOtherDoes() {
        val keys = listOf("A", "B")
        val events = keys.flatMap { key -> listOf(Event.Failed(key, "$key-1"), Event.Failed(key, "$key-2"), Event.Sent(key), Event.Closed(key)) }
        var cases = 0
        for (a in events) for (b in events) for (c in events) {
            val posts = FtutterFailedPosts()
            val sequence = listOf(a, b, c)
            for (event in sequence) when (event) {
                is Event.Failed -> { val _ = posts.failed(event.key, FtutterFailedPost(draft(event.text), picture(event.text))) }
                is Event.Sent, is Event.Closed -> posts.ended(event.key)
            }
            for (key in keys) {
                val last = sequence.lastOrNull { it.key == key }
                val post = posts.of(key)
                if (last is Event.Failed) {
                    assertEquals(last.text, post?.draft?.comment, "$sequence: $key's text")
                    assertEquals(last.text, post?.image?.fileName, "$sequence: $key's picture goes with its text")
                } else assertNull(post, "$sequence: $key")
            }
            cases++
        }
        assertEquals(events.size * events.size * events.size, cases)
    }

    private fun writer(stored: MutableMap<String, String>, fail: () -> Boolean = { false }, gate: CompletableDeferred<Unit>? = null) =
        FtutterPreferenceWriter(
            lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(CoroutineScope(Dispatchers.Default)),
            load = { stored[it] },
            store = { key, value -> gate?.await(); if (fail()) error("disk full"); stored[key] = value },
            onFailure = { _, _ -> },
        )

    @Test fun theAwaitedEditAnswersWhatTheWriteCameTo() = runBlocking {
        val stored = mutableMapOf<String, String>()
        var failing = false
        val writer = writer(stored, fail = { failing })
        assertEquals(FtutterStoredWrite.Written, writer.editNow("k") { StoredRewrite.replacing("one") })
        assertEquals("one", stored["k"])
        assertEquals(FtutterStoredWrite.Unchanged, writer.editNow("k") { null })
        failing = true
        assertEquals(FtutterStoredWrite.Failed, writer.editNow("k") { StoredRewrite.replacing("two") })
        assertEquals("one", stored["k"], "a failed write is not taken as kept")
    }

    /** The awaited edit takes its turn with the other writes, in the order they were asked for. */
    @Test fun theAwaitedEditKeepsTheOrderOfTheOtherWrites() = runBlocking {
        val stored = mutableMapOf<String, String>()
        val gate = CompletableDeferred<Unit>()
        val writer = writer(stored, gate = gate)
        writer.edit("k") { StoredRewrite.replacing("first") }
        val awaited = async(Dispatchers.Default) { writer.editNow("k") { old -> StoredRewrite.replacing("$old+second") } }
        gate.complete(Unit)
        assertEquals(FtutterStoredWrite.Written, withTimeout(5_000) { awaited.await() })
        assertEquals("first+second", stored["k"])
    }

    /** A caller that goes away (the sheet closed, the screen made again) only stops waiting: the write still ends. */
    @Test fun aCallerThatGoesAwayStillHasItsDraftWritten() = runBlocking {
        val stored = mutableMapOf<String, String>()
        val gate = CompletableDeferred<Unit>()
        val writer = writer(stored, gate = gate)
        val caller = launch(Dispatchers.Default) { val _ = writer.editNow("k") { StoredRewrite.replacing("kept") } }
        kotlinx.coroutines.delay(50)
        caller.cancel()
        gate.complete(Unit)
        caller.join()
        withTimeout(5_000) { while (stored["k"] == null) kotlinx.coroutines.delay(10) }
        assertEquals("kept", stored["k"])
    }

    /** A refused draft is tried again on the next change, and again when the text comes back to it. */
    @Test fun aDraftIsKeptOnlyOnceASaveWentThrough() = runBlocking {
        var answer = FtutterDraftSave.Refused
        val asked = mutableListOf<String>()
        val autosave = FtutterDraftAutosave(draft("")) { d, _ -> asked += d.comment; answer }
        autosave.keep(draft("a"))
        autosave.keep(draft("a"))
        assertEquals(listOf("a", "a"), asked, "refused: tried again")
        answer = FtutterDraftSave.Failed
        autosave.keep(draft("ab"))
        autosave.keep(draft("a"))
        assertEquals(listOf("a", "a", "ab", "a"), asked, "back to the refused text: tried again")
        answer = FtutterDraftSave.Saved
        autosave.keep(draft("a"))
        autosave.keep(draft("a"))
        assertEquals(listOf("a", "a", "ab", "a", "a"), asked, "kept once written")
        assertEquals(true, autosave.isKept(draft("a")))
    }

    /** Nothing counts as kept at first: the text a sheet opens with (a quote, a failed post's) is saved too. */
    @Test fun theFirstDraftIsSavedWhateverItIs() = runBlocking {
        val asked = mutableListOf<String>()
        val autosave = FtutterDraftAutosave(null) { d, _ -> asked += d.comment; FtutterDraftSave.Saved }
        assertEquals(false, autosave.isKept(draft("")))
        autosave.keep(draft(">quote"))
        assertEquals(listOf(">quote"), asked)
        assertEquals(true, autosave.isKept(draft(">quote")))
    }

    /** A draft kept since a failure is the text the sheet comes back with; the picture stays. */
    @Test fun aDraftKeptAfterAFailureReplacesTheFailedText() {
        val posts = FtutterFailedPosts()
        val _ = posts.failed("A", FtutterFailedPost(draft("sent"), picture("a.png")))
        posts.textKept("B", draft("other"))
        assertNull(posts.of("B"), "a draft without a failure gets no record")
        posts.textKept("A", draft("edited"))
        assertEquals("edited", posts.of("A")?.draft?.comment)
        assertEquals("a.png", posts.of("A")?.image?.fileName)
    }

    /**
     * The pictures of failed posts stay within their count and bytes, just below, at and above each: the oldest lose
     * theirs first and keep their text, the newest always keeps its own, and the number taken off is answered.
     */
    @Test fun failedPicturesStayWithinTheirLimitsOldestFirst() {
        fun sized(name: String, size: Int) = com.valoser.futacha.shared.util.SanitizedAttachment.forTest(
            com.valoser.futacha.shared.util.ImageData(ByteArray(size) { 1 }, name))
        // Count: 3 at most.
        val counted = FtutterFailedPosts(maxPictureBytes = Long.MAX_VALUE, maxPictures = 3)
        assertEquals(listOf(0, 0, 0, 1, 1), (1..5).map { counted.failed("k$it", FtutterFailedPost(draft("t$it"), sized("p$it", 1))) })
        assertEquals(listOf(null, null, "p3", "p4", "p5"), (1..5).map { counted.of("k$it")?.image?.fileName })
        assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), (1..5).map { counted.of("k$it")?.draft?.comment })
        // Bytes: 10 at most, at the limit, one over, and a newest that is over by itself.
        val sizedPosts = FtutterFailedPosts(maxPictureBytes = 10, maxPictures = Int.MAX_VALUE)
        assertEquals(0, sizedPosts.failed("a", FtutterFailedPost(draft("a"), sized("a", 4))))
        assertEquals(0, sizedPosts.failed("b", FtutterFailedPost(draft("b"), sized("b", 6))), "exactly at the limit")
        assertEquals(1, sizedPosts.failed("c", FtutterFailedPost(draft("c"), sized("c", 1))), "one over")
        assertNull(sizedPosts.of("a")?.image)
        assertEquals(2, sizedPosts.failed("d", FtutterFailedPost(draft("d"), sized("d", 11))), "over by itself")
        assertEquals("d", sizedPosts.of("d")?.image?.fileName, "the newest keeps its own")
        // The same draft failing again is its newest failure, not a second one.
        val again = FtutterFailedPosts(maxPictureBytes = Long.MAX_VALUE, maxPictures = 2)
        assertEquals(0, again.failed("a", FtutterFailedPost(draft("a1"), sized("a1", 1))))
        assertEquals(0, again.failed("b", FtutterFailedPost(draft("b"), sized("b", 1))))
        assertEquals(0, again.failed("a", FtutterFailedPost(draft("a2"), sized("a2", 1))))
        assertEquals(1, again.failed("c", FtutterFailedPost(draft("c"), sized("c", 1))))
        assertNull(again.of("b")?.image, "b is now the oldest")
        assertEquals("a2", again.of("a")?.image?.fileName)
    }

    /** A quote already in the draft, whole and in a row, is not added again; a different or partial one is. */
    @Test fun aQuoteIsAddedOnce() {
        val quote = ">一行目\n>二行目\n"
        assertEquals(quote, ftutterInitialComment("", quote))
        assertEquals("本文\n$quote", ftutterInitialComment("本文", quote))
        assertEquals("${quote}続き", ftutterInitialComment("${quote}続き", quote), "opened again from the same post")
        assertEquals("前\n>一行目\n>二行目", ftutterInitialComment("前\n>一行目\n>二行目", quote), "without the last newline")
        assertEquals(">一行目です\n$quote", ftutterInitialComment(">一行目です", quote),
            "a longer line is not the quote")
        assertEquals(">一行目\n$quote", ftutterInitialComment(">一行目", quote), "a part of it is not the quote")
    }
}
