package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.model.Post
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.util.cutText

class FutaberPostSupportTest {
    private fun post(id: String, html: String) = Post(
        id = id, author = null, subject = null, timestamp = "", messageHtml = html, imageUrl = null, thumbnailUrl = null
    )

    @Test
    fun aPostTargetSurvivesTheSavedStateRoundTripAndBadInputIsRejected() {
        val reply = FutaberPostTarget.Reply("may-b", "123", "題名")
        val create = FutaberPostTarget.CreateThread("may-b")
        assertEquals(reply, futaberPostTargetFromStrings(futaberPostTargetToStrings(reply)))
        assertEquals(create, futaberPostTargetFromStrings(futaberPostTargetToStrings(create)))
        assertNull(futaberPostTargetFromStrings(futaberPostTargetToStrings(null)))
        assertNull(futaberPostTargetFromStrings(listOf("r", "only")))
        assertNull(futaberPostTargetFromStrings(listOf("x", "a")))
        assertTrue(reply.draftKey != create.draftKey)
        assertTrue(reply.draftKey != FutaberPostTarget.Reply("may-b", "124", "題名").draftKey)
    }

    @Test
    fun draftsRoundTripAndAnyJunkReadsAsNoDrafts() {
        val drafts = listOf(FutaberDraft("r:b:1", "題", "本文", 5L))
        assertEquals(drafts, decodeFutaberDrafts(encodeFutaberDrafts(drafts)))
        assertTrue(decodeFutaberDrafts(null).isEmpty())
        assertTrue(decodeFutaberDrafts("not json").isEmpty())
        assertTrue(decodeFutaberDrafts("""[{"key":""}]""").isEmpty())
    }

    /** One draft that does not read is left out; the others are kept (they used to be lost with it). */
    @Test
    fun oneBadDraftDoesNotCostTheOthers() {
        val stored = """[{"key":"r:b:1","comment":"残る"},{"key":"r:b:2","updatedAt":"壊れた"},{"key":"r:b:3","comment":"これも"}]"""
        assertEquals(listOf("r:b:1", "r:b:3"), decodeFutaberDrafts(stored).map { it.key })
    }

    @Test
    fun savingMovesTheDraftToTheFrontAndAnEmptyOneRemovesIt() {
        val a = FutaberDraft("a", comment = "A", updatedAt = 1)
        val b = FutaberDraft("b", comment = "B", updatedAt = 2)
        val both = futaberUpsertDraft(futaberUpsertDraft(emptyList(), a), b)
        assertEquals(listOf("b", "a"), both.map { it.key })
        assertEquals(listOf("a", "b"), futaberUpsertDraft(both, a.copy(comment = "A2")).map { it.key })
        assertEquals("A2", futaberUpsertDraft(both, a.copy(comment = "A2")).first().comment)
        assertEquals(listOf("b"), futaberUpsertDraft(both, FutaberDraft("a", "  ", "\n")).map { it.key })
        assertEquals("B", futaberDraftFor(both, "b")?.comment)
        assertNull(futaberDraftFor(both, "zzz"))
    }

    /** A save neither cuts a draft nor pushes an older one out; the size is decided where they are written. */
    @Test
    fun savingNeitherCutsNorPushesOut() {
        var drafts = emptyList<FutaberDraft>()
        for (i in 1..10) drafts = futaberUpsertDraft(drafts, FutaberDraft("k$i", comment = "あ".repeat(3_000) + i))
        assertEquals((10 downTo 1).map { "k$it" }, drafts.map { it.key })
        assertTrue(drafts.all { it.comment.length == 3_000 + it.key.drop(1).length })
        val long = futaberUpsertDraft(emptyList(), FutaberDraft("k", "x".repeat(500), "y".repeat(10_000))).single()
        assertEquals(500, long.subject.length)
        assertEquals(10_000, long.comment.length)
    }

    @Test
    fun quotesTakeTheOwnLinesOfThePostAndNeverQuoteAQuote() {
        val p = post("55", "元の一行目<br>>前の引用<br>二行目<br><br>三行目")
        assertEquals(">元の一行目\n>二行目\n>三行目", futaberQuoteBody(p))
        assertEquals(">No.55", futaberQuoteByNumber(p))
        assertEquals(">三行目", futaberQuoteLastLine(p))
        assertEquals("", futaberQuoteBody(post("1", ">だけ")))
        assertEquals("", futaberQuoteLastLine(post("1", ">だけ")))
    }

    @Test
    fun appendingAQuoteStartsANewLineAndLeavesRoomToType() {
        assertEquals(">A\n", futaberAppendQuote("", ">A"))
        assertEquals("前の文\n>A\n", futaberAppendQuote("前の文", ">A"))
        assertEquals("前の文\n>A\n", futaberAppendQuote("前の文\n", ">A"))
        assertEquals("そのまま", futaberAppendQuote("そのまま", " "))
    }

    @Test
    fun postSettingsReadFromPreferencesWithConfirmationOnByDefault() {
        assertEquals(FutaberPostSettings(), FutaberPostSettings.from(emptyMap()))
        val s = FutaberPostSettings.from(
            mapOf(
                FutaberPreferenceKeys.POST_NAME to "名",
                FutaberPreferenceKeys.POST_EMAIL to "sage",
                FutaberPreferenceKeys.POST_CONFIRM to "OFF"
            )
        )
        assertEquals(FutaberPostSettings("名", "sage", false), s)
    }

    @Test
    fun takingCharactersNeverCutsASurrogatePairInHalf() {
        val emoji = "\uD83D\uDE00" // one character outside the BMP, two UTF-16 units
        assertEquals("abc", "abcdef".cutText(3))
        assertEquals("ab", "ab".cutText(5))
        assertEquals("", "abc".cutText(0))
        // The cut would fall between the two halves: it stops one unit earlier.
        assertEquals("a", ("a" + emoji + "b").cutText(2))
        assertEquals("a$emoji", ("a" + emoji + "b").cutText(3))
        assertEquals("", (emoji + emoji).cutText(1))
        // A lone high surrogate followed by a normal character is not a pair and is left as it is.
        assertEquals("\uD83Dx", "\uD83Dxyz".cutText(2))
    }

    @Test
    fun aDraftKeepsAnEmojiAtTheOldLimitWhole() {
        val emoji = "\uD83D\uDE00"
        val comment = "a".repeat(2_499) + emoji + "末尾"
        assertEquals(comment, futaberUpsertDraft(emptyList(), FutaberDraft("r:b:1", comment = comment)).single().comment)
    }

    /** Re-audit M13: while a post is sent, a draft for another target (from the AI too) is refused; the same target is not. */
    @Test
    fun aDraftForAnotherTargetIsRefusedWhileAPostIsSent() {
        val sending = FutaberPostTarget.Reply("may-b", "123", "題名")
        val other = FutaberPostTarget.Reply("may-b", "124", "題名")
        assertTrue(futaberPostRefusedWhileSending(sending.draftKey, other))
        assertFalse(futaberPostRefusedWhileSending(sending.draftKey, sending))
        assertFalse(futaberPostRefusedWhileSending(null, other))
    }

    /** A post that went after its write screen was left takes the text and the picture it was sent with, nothing written since. */
    @Test
    fun aPostThatWentTakesOnlyWhatItWasSentWith() {
        val target = FutaberPostTarget.Reply("may-b", "123", "題名")
        val other = FutaberPostTarget.Reply("may-b", "124", "題名")
        val sent = com.valoser.futacha.shared.ui.picker.SentText(" 題 ", "本文", 10L)
        val picture = Any()
        fun left(owner: String?, subject: String, comment: String, held: Any?, went: Any? = picture) =
            futaberSentLeftovers(owner, target, sent, went, subject, comment, held)
        for ((text, picks) in listOf(" 題 " to "本文", " 題 " to "本文と続き", "別の題" to "本文").flatMap { t -> listOf(picture, Any(), null).map { t to it } }) {
            val mine = left(target.draftKey, text.first, text.second, picks)
            assertEquals(FutaberHeldLeftovers(text = text == (" 題 " to "本文"), picture = picks === picture), mine, "$text $picks")
            for (owner in listOf(other.draftKey, null)) {
                assertEquals(FutaberHeldLeftovers(text = false, picture = false), left(owner, text.first, text.second, picks), "$owner $text")
            }
        }
        assertFalse(left(target.draftKey, " 題 ", "本文", held = Any(), went = null).picture, "sent without a picture, one picked since")
    }

    /** A second send that ends at once (the record refused it) leaves the first one's mark on; so do its failure and its cancel. */
    @Test
    fun theMarkOfASendLastsUntilThatSendEnds() = kotlinx.coroutines.runBlocking {
        val target = FutaberPostTarget.Reply("may-b", "123", "題名")
        val flight = FutaberPostsInFlight()
        val goOn = kotlinx.coroutines.CompletableDeferred<Unit>()
        val first = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { flight.whileSending(target) { goOn.await() } }
        assertEquals(target.draftKey, flight.draftKey)
        assertEquals("refused", flight.whileSending(target) { "refused" })
        assertEquals(target.draftKey, flight.draftKey)
        assertTrue(runCatching { flight.whileSending(target) { throw java.io.IOException("the site is gone") } }.isFailure)
        assertEquals(target.draftKey, flight.draftKey)
        val second = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { flight.whileSending(target) { kotlinx.coroutines.awaitCancellation() } }
        second.cancel(); second.join()
        assertEquals(target.draftKey, flight.draftKey)
        goOn.complete(Unit); first.join()
        assertEquals(null, flight.draftKey)
    }

    /** L111: an AI draft is refused while any post is sent, even to the same target a person could still open. */
    @Test fun anAiDraftWaitsForThePostInFlightWhateverItsTarget() {
        val inFlight = "thread:b:100"
        assertTrue(futaberAiDraftRefusedWhileSending(inFlight))
        assertFalse(futaberAiDraftRefusedWhileSending(null))
    }
}
