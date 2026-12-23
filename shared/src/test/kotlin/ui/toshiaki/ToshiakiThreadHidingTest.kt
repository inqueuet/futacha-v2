package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.snapshots.Snapshot
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.PictureNgInput
import com.valoser.futacha.shared.classic.PictureVerdicts
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.ui.SameInstance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

/** としあき's voice and AI read a list only while it was made from the posts, the rules and the pictures of now. */
class ToshiakiThreadHidingTest {
    private val rule = ClassicNgRule("r", ClassicNgKind.THREAD_IMAGE_PHASH, "*", "0000000000000000", 0L)
    private fun post(no: Int, quotes: Int? = null) = ClassicPostSnapshot(position = no, postNo = "$no", timestamp = "", messageHtml = "本文$no",
        quoteReferences = quotes?.let { listOf(QuoteReference(">>$it", listOf("$it"))) }.orEmpty(), quoteReferencesParsed = true)
    private val snapshot = ClassicThreadSnapshot(tabKey = "t", revision = 1, fetchedAtEpochMillis = 1, posts = listOf(post(1), post(2), post(3, quotes = 2)))
    private fun input(of: ClassicThreadSnapshot = snapshot, rules: List<ClassicNgRule> = emptyList(), pictures: Set<String> = emptySet(), chain: Boolean = false, on: Boolean = true) =
        ToshiakiThreadFilterInput(SameInstance(of), "t", showDeletedPosts = true, hideDeletedRows = false, tree = false, ngEnabled = on, ngChain = chain,
            ngRules = rules, commonNgRules = emptyList(), hiddenByPicture = pictures, hiddenByAi = emptySet())
    private fun speech(input: ToshiakiThreadFilterInput) = ToshiakiReadAloudVisibleSnapshot(snapshot.posts, snapshot.posts.associateBy { it.postNo }, input)

    @Test fun aListMadeFromEarlierPostsOrRulesIsNotRead() {
        val hiding = ToshiakiThreadHiding()
        val made = input()
        hiding.filterInput = made
        hiding.leftByRules = ToshiakiLeftByRules(made, snapshot.posts)
        assertEquals(true, hiding.speechNow(speech(made)) != null)
        assertEquals(emptySet(), hiding.withheld()?.ids)
        // An equal page fetched again is another page: the list is made again, and until then nothing is read from the old one.
        for (now in listOf(input(of = snapshot.copy()), input(rules = listOf(rule)), input(pictures = setOf("2")), input(chain = true), input(on = false))) {
            hiding.filterInput = now
            assertNull(hiding.speechNow(speech(made)))
            assertNull(hiding.withheld())
        }
    }

    @Test fun theVoiceWaitsForTheListOfNow() = runBlocking {
        val hiding = ToshiakiThreadHiding()
        hiding.filterInput = input(rules = listOf(rule))
        var held = speech(input())
        val holder = androidx.compose.runtime.mutableStateOf(held)
        val waiting = async { hiding.awaitSpeech { holder.value } }
        repeat(20) { yield() }
        assertTrue(waiting.isActive)
        held = speech(input(rules = listOf(rule)))
        holder.value = held
        Snapshot.sendApplyNotifications()
        assertTrue(withTimeout(5_000) { waiting.await() } === held)
    }

    @Test fun picturesJudgedAfterTheListWasMadeCountForTheVoiceWithTheirReplies() = runBlocking {
        val hiding = ToshiakiThreadHiding()
        hiding.pictureInput = PictureNgInput(snapshot.posts, listOf(rule), 8)
        hiding.pictures = PictureVerdicts(hiding.pictureInput, setOf("2"), setOf("1"), ended = false)
        for (chain in listOf(false, true)) {
            // The list was made before No.2 was found (the screen is off: it is not made again).
            hiding.filterInput = input(chain = chain)
            assertEquals(false, hiding.mayBeRead("2"))
            assertEquals(!chain, hiding.mayBeRead("3"))
            assertEquals(false, hiding.mayBeReadNow("1"), "not judged yet")
            hiding.leftByRules = ToshiakiLeftByRules(input(chain = chain), snapshot.posts)
            assertNull(hiding.withheld(), "the list does not know of No.2 yet")
        }
        // With NG off nothing is hidden, on the screen or for the voice.
        hiding.filterInput = input(on = false)
        assertEquals(true, hiding.mayBeRead("2"))
    }
}
