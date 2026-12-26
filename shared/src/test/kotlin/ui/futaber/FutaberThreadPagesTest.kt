package com.valoser.futacha.shared.ui.futaber

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A refresh and the reading that waits for new posts put their pages on the screen by the same way. */
class FutaberThreadPagesTest {
    private val board = BoardSummary("may", "may", "", "https://may.2chan.net/b/", "")
    private val ref = FutaberThreadRef("may", "1", "題", "", 0)

    private fun post(no: Int, body: String = "本文$no") =
        Post(id = "$no", author = null, subject = null, timestamp = "", messageHtml = body, imageUrl = null, thumbnailUrl = null)

    private fun page(count: Int, archived: Boolean = false, body: (Int) -> String = { "本文$it" }) =
        ThreadPage("1", null, null, null, (1..count).map { post(it, body(it)) }).copy(archived = archived)

    /** Answers each fetch when the test says so, in the order the fetches began. */
    private class Site : BoardRepository by FakeBoardRepository() {
        val asked = mutableListOf<CompletableDeferred<ThreadPage>>()
        var presence = ThreadPresence.ALIVE
        override suspend fun getThreadContent(board: String, threadId: String): ThreadPageContent {
            val answer = CompletableDeferred<ThreadPage>().also { asked += it }
            return ThreadPageContent(answer.await())
        }
        override suspend fun probeThread(threadUrl: String) = presence
    }

    private inner class Screen(copy: (suspend () -> ThreadPage?)? = null) {
        val kept = mutableListOf<ThreadPage>()
        val state = FutaberThreadLoadState()
        val site = Site()
        val saver = FutaberThreadAutoSaver()
        val told = mutableListOf<String>()
        val pages = FutaberThreadPages(state, board, ref, site, null, Json, saver, FutaberNewCountNotice(null)) {
            FutaberPageListeners({ told += "page${it.size}" }, { told += "live" }, { told += "gone" }, copy, null) { kept += it }
        }
        suspend fun waitAsked(count: Int) { while (site.asked.size < count) kotlinx.coroutines.yield() }
    }

    @Test fun thePostsTheReadingBroughtAreAutoSavedLikeThoseOfARefresh() = runBlocking {
        val screen = Screen()
        val opening = launch { screen.pages.refresh(Result.success(ThreadPageContent(page(10))), automatic = false) }
        opening.join()
        val reading = async { screen.pages.postsForReading() }
        screen.waitAsked(1)
        screen.site.asked[0].complete(page(11))
        assertEquals(11, reading.await()?.size)
        assertSame(screen.state.load.page, screen.saver.livePage)
        assertNotNull(futaberAutoSaveTarget(true, screen.saver.livePage, screen.state.load.page, showingCopy = false))
        assertEquals(10, screen.state.previousPage?.posts?.size)
    }

    @Test fun aThreadFoundFallenByTheReadingIsFallenOnTheScreen() = runBlocking {
        // Answered with its posts (あいもげ), and gone (404) with no archive having it.
        for (answer in listOf<(CompletableDeferred<ThreadPage>) -> Unit>(
            { it.complete(page(11, archived = true)) },
            { it.completeExceptionally(NetworkException("gone", 404)) },
        )) {
            val screen = Screen()
            screen.pages.refresh(Result.success(ThreadPageContent(page(10))), automatic = false)
            assertTrue(screen.state.liveConfirmed)
            val reading = async { screen.pages.postsForReading() }
            screen.waitAsked(1)
            answer(screen.site.asked[0])
            assertNull(reading.await())
            assertFalse(screen.state.liveConfirmed)
            assertTrue(screen.state.confirmedGone)
            assertTrue("gone" in screen.told)
            assertTrue((screen.state.load.page?.posts?.size ?: 0) >= 10, "the posts on the screen stay")
        }
    }

    /** Nothing was shown of a thread read before: the board said 404, and the copy on the device was never looked at. */
    @Test fun aFallenThreadOpensFromTheCopyOnTheDevice() = runBlocking {
        val copy = page(7)
        val screen = Screen { copy }
        screen.pages.refresh(Result.failure(NetworkException("gone", 404)), automatic = false)
        assertSame(copy, screen.state.load.page)
        assertNull(screen.state.load.errorMessage)
        assertTrue(screen.state.confirmedGone)
        assertFalse(screen.state.liveConfirmed)
        assertNotNull(screen.state.offlineCopyNotice)
        // A page on the screen is not replaced by the copy, and a copy is not kept as if the board had sent it.
        val read = Screen { copy }
        read.pages.refresh(Result.success(ThreadPageContent(page(10))), automatic = false)
        read.pages.refresh(Result.failure(NetworkException("gone", 404)), automatic = false)
        assertEquals(10, read.state.load.page?.posts?.size)
        assertEquals(listOf(10), read.kept.map { it.posts.size })
        assertEquals(0, screen.kept.size)
        // No copy, or one that cannot be read: the failure is told.
        for (none in listOf<suspend () -> ThreadPage?>({ null }, { error("disk") }, { page(0) })) {
            val empty = Screen(none)
            empty.pages.refresh(Result.failure(NetworkException("gone", 404)), automatic = false)
            assertNull(empty.state.load.page)
            assertNotNull(empty.state.load.errorMessage)
        }
    }

    @Test fun aFailedFetchOfTheReadingIsToldToItAndLeavesTheScreen() = runBlocking {
        val screen = Screen()
        screen.pages.refresh(Result.success(ThreadPageContent(page(10))), automatic = false)
        val before = screen.state.load
        val reading = async(Job()) { runCatching { screen.pages.postsForReading() } }
        screen.waitAsked(1)
        screen.site.asked[0].completeExceptionally(NetworkException("down", 503))
        assertFailsWith<NetworkException> { reading.await().getOrThrow() }
        assertEquals(before, screen.state.load)
        assertTrue(screen.state.liveConfirmed)
    }

    /** Every pair of a refresh and a reading, begun and ended in every order, with every kind of answer. */
    @Test fun inEveryOrderThePageOfTheLoadBegunLastStays() = runBlocking {
        var tried = 0
        for (readingFirst in listOf(true, false)) for (firstEndsFirst in listOf(true, false))
            for (firstFails in listOf(true, false)) for (secondFails in listOf(true, false)) {
                val screen = Screen()
                screen.pages.refresh(Result.success(ThreadPageContent(page(10))), automatic = false)
                suspend fun begin(reading: Boolean) {
                    if (reading) { val _ = runCatching { screen.pages.postsForReading() } } else screen.pages.refresh(null, automatic = false)
                }
                val first = launch(start = CoroutineStart.UNDISPATCHED) { begin(readingFirst) }
                screen.waitAsked(1)
                val second = launch(start = CoroutineStart.UNDISPATCHED) { begin(!readingFirst) }
                screen.waitAsked(2)
                suspend fun end(which: Int, fails: Boolean, job: Job) {
                    if (fails) screen.site.asked[which].completeExceptionally(NetworkException("down", 503))
                    else screen.site.asked[which].complete(page(11 + which))
                    job.join()
                }
                if (firstEndsFirst) { end(0, firstFails, first); end(1, secondFails, second) }
                else { end(1, secondFails, second); end(0, firstFails, first) }
                val expected = when { !secondFails -> 12; !firstFails -> 11; else -> 10 }
                val case = "readingFirst=$readingFirst firstEndsFirst=$firstEndsFirst fails=$firstFails/$secondFails"
                assertEquals(expected, screen.state.load.page?.posts?.size, case)
                assertFalse(screen.state.load.isLoading, case)
                assertSame(screen.state.load.page, screen.saver.livePage, case)
                tried++
            }
        assertEquals(16, tried)
    }

    @Test fun aReadingThatEndsDoesNotSayTheRefreshIsDone() = runBlocking {
        val screen = Screen()
        val refresh = launch { screen.pages.refresh(null, automatic = false) }
        screen.waitAsked(1)
        val reading = async { screen.pages.postsForReading() }
        screen.waitAsked(2)
        screen.site.asked[1].complete(page(3))
        val _ = reading.await()
        assertTrue(screen.state.load.isLoading)
        screen.site.asked[0].complete(page(2))
        refresh.join()
        assertEquals(3, screen.state.load.page?.posts?.size)
        assertFalse(screen.state.load.isLoading)
    }

    @Test fun undoGoesBackToThePageBeforeAlsoWhenTheCountIsTheSame() = runBlocking {
        val screen = Screen()
        val changed = page(11) { if (it == 11) "書き直し" else "本文$it" }
        for (next in listOf(page(10), page(11), changed)) screen.pages.refresh(Result.success(ThreadPageContent(next)), automatic = false)
        assertEquals("本文11", screen.state.previousPage?.posts?.last()?.messageHtml)
        // The same posts again leave the way back as it was.
        screen.pages.refresh(Result.success(ThreadPageContent(changed.copy())), automatic = false)
        assertEquals("本文11", screen.state.previousPage?.posts?.last()?.messageHtml)
    }

    @Test fun oneJudgingOfThePicturesServesAllWhoAskForTheSamePage() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val judged = FutaberPictureNg()
        val rule = com.valoser.futacha.shared.classic.ClassicNgRule("r", com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_IMAGE_PHASH, "0", "0", 1L)
        var started = 0
        val gate = CompletableDeferred<Unit>()
        val one = page(1)
        fun ask(page: ThreadPage) = judged.judge(scope, page, listOf(rule), 8) { shown, onUpdate ->
            started++
            if (shown === one) awaitCancellation()
            gate.await(); onUpdate(verdicts(shown, setOf("2"), listOf(rule), 8))
        }
        val _ = ask(one)
        kotlinx.coroutines.yield()
        val two = page(2)
        val waiting = async { futaberAwaitJudged { ask(two) } }
        val again = async { futaberAwaitJudged { ask(two) } }
        while (started < 2) kotlinx.coroutines.yield()
        gate.complete(Unit)
        waiting.await(); again.await()
        assertEquals(2, started)
        assertEquals(setOf("2"), judged.hidden)
        scope.cancel()
    }

    private fun verdicts(page: ThreadPage, hidden: Set<String>, rules: List<com.valoser.futacha.shared.classic.ClassicNgRule>, threshold: Int,
        undecided: Set<String> = emptySet(), ended: Boolean = true) = com.valoser.futacha.shared.classic.PictureVerdicts(
        com.valoser.futacha.shared.classic.PictureNgInput(page.posts, rules, threshold), hidden, undecided, ended)
    private val pictureRule = com.valoser.futacha.shared.classic.ClassicNgRule("r", com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_IMAGE_PHASH, "0", "0", 1L)

    private fun hiding(words: List<String>, chain: Boolean = false, ai: Set<String> = emptySet(), pictures: com.valoser.futacha.shared.classic.PictureVerdicts? = null, off: Boolean = false) =
        FutaberHidingNow(off, futaberNgPrepare(words, emptyList(), emptyList(), "t", "b"), pictures, listOf(pictureRule), 8, ai, chain, hideDeletedRows = false)

    private fun FutaberHidingNow.with(pictures: com.valoser.futacha.shared.classic.PictureVerdicts?) =
        FutaberHidingNow(ngDisabled, prepared, pictures, pictureRules, pictureThreshold, byAi, chain, hideDeletedRows)

    /** The root, a reply to it and a reply to that: what the reading may say is what the list shows. */
    @Test fun whatIsReadIsWhatTheListShows() = runBlocking {
        fun quoting(no: Int, body: String, of: Int) = post(no, "&gt;本文$of<br>$body").copy(
            quoteReferences = listOf(com.valoser.futacha.shared.model.QuoteReference(">本文$of", listOf("$of"))))
        val thread = page(1).copy(posts = listOf(post(1), post(2, "本文2 嫌"), quoting(3, "本文3", 2), quoting(4, "本文4", 3), post(5)))
        val index = futaberReplyIndex(thread.posts)
        for (chain in listOf(false, true)) for (ai in listOf(emptySet(), setOf("5"))) for (pictures in listOf(emptySet(), setOf("1")))
            for (off in listOf(false, true)) {
                val now = hiding(listOf("嫌"), chain, ai, verdicts(thread, pictures, listOf(pictureRule), 8), off)
                val shown = FutaberShownPosts({ thread }, { now })
                val read = thread.posts.mapNotNull { shown.shownNow(it.id)?.id }
                val hidden = if (off) emptySet() else
                    futaberHiddenPosts(futaberNgEvaluate(thread.posts, now.prepared), pictures, ai, chain) { index }
                assertEquals(thread.posts.map { it.id } - hidden, read)
                if (chain && !off) assertTrue("3" !in read && "4" !in read)
            }
    }

    /** A post whose picture is still being judged waits; it is read once it may be, and not when it is hidden or cannot be judged. */
    @Test fun aPostIsReadOnlyOnceItsPictureWasJudged() = runBlocking {
        val thread = page(3)
        val rules = listOf(pictureRule)
        for ((late, read) in listOf(
            verdicts(thread, emptySet(), rules, 8) to true,
            verdicts(thread, setOf("2"), rules, 8) to false,
            verdicts(thread, emptySet(), rules, 8, undecided = setOf("2"), ended = true) to false,
        )) {
            var pictures by androidx.compose.runtime.mutableStateOf<com.valoser.futacha.shared.classic.PictureVerdicts?>(
                verdicts(thread, emptySet(), rules, 8, undecided = setOf("2"), ended = false))
            // The screen keeps its prepared rules while they are the same; made anew at each ask, no answer would ever be of now.
            val all = hiding(emptyList())
            val shown = FutaberShownPosts({ thread }, { all.with(pictures) })
            assertEquals("1", shown.shownNow("1")?.id, "a post already judged does not wait")
            val waiting = async { shown.shownNow("2") }
            repeat(20) { kotlinx.coroutines.yield() }
            assertTrue(waiting.isActive, "not decided is not allowed")
            pictures = late
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            assertEquals(if (read) "2" else null, kotlinx.coroutines.withTimeout(5_000) { waiting.await() }?.id)
        }
        // What was found for another list of posts says nothing about this one.
        val other = verdicts(page(3), emptySet(), rules, 8)
        val now = hiding(emptyList(), pictures = other)
        val shown = FutaberShownPosts({ thread }, { now })
        val waiting = async { shown.shownNow("1") }
        repeat(20) { kotlinx.coroutines.yield() }
        assertTrue(waiting.isActive)
        waiting.cancel()
    }
}
