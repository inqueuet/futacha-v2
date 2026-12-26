package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.NetworkException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What the live board says when a stale cache copy sent the screen to it is never thrown away, a post's own refresh goes
 * to the live board, and a merge with an archive copy keeps the truncation, the thread's order and its quotes right.
 */
class ToshiakiLiveOverCacheTest {
    private val source = "https://may.2chan.net/b/res/123.htm"
    private val cache = "https://cache.example"

    private fun post(id: String, body: String = "", order: Int? = null) =
        Post(id = id, order = order, author = null, subject = null, timestamp = "", messageHtml = body, imageUrl = null, thumbnailUrl = null)

    private fun page(vararg ids: String, truncated: Boolean = false) =
        ThreadPage("123", "b", null, null, ids.map { post(it) }, isTruncated = truncated)

    private suspend fun fetchWithLive(live: () -> ThreadPage): ToshiakiThreadFetchResult {
        val stale = page("123", "124", "125")
        return loadCompatThreadWithFallback(source, true, cache, expectedReplyCount = 5) { url ->
            if (url.startsWith(cache)) stale else live()
        }.getOrThrow()
    }

    @Test fun everyLiveAnswerToAStaleCacheIsKept() = runTest {
        // A deletion: the live page has as many posts as the copy, and differs.
        val deleted = page("123", "124", "125").let { it.copy(posts = it.posts.map { p -> if (p.id == "124") p.copy(isDeleted = true) else p }) }
        val same = fetchWithLive { deleted }
        assertEquals(ToshiakiThreadFetchSource.PRIMARY, same.source)
        assertTrue(same.page.posts.single { it.id == "124" }.isDeleted)

        // Gone: the cache's copy is shown, and the thread is known to be gone (the read-aloud stops).
        for (status in listOf(404, 410)) {
            val gone = fetchWithLive { throw NetworkException("gone", statusCode = status) }
            assertEquals(ToshiakiThreadFetchSource.CACHE, gone.source)
            assertTrue(resolveCompatThreadDeadState(previouslyDead = false, fetched = gone), "HTTP $status")
        }

        // Alive but shorter (the live board cut its oldest posts): the copy is shown, and a dead tab comes back.
        val shorter = fetchWithLive { page("123", "125") }
        assertEquals(ToshiakiThreadFetchSource.CACHE, shorter.source)
        assertFalse(resolveCompatThreadDeadState(previouslyDead = true, fetched = shorter))

        // Another failure says nothing of the thread.
        val failed = fetchWithLive { throw NetworkException("timeout") }
        assertTrue(resolveCompatThreadDeadState(previouslyDead = true, fetched = failed))
        assertFalse(resolveCompatThreadDeadState(previouslyDead = false, fetched = failed))
    }

    @Test fun onlyTheRefreshAfterAPostPassesTheCacheBy() {
        assertEquals(ToshiakiOpenLoad(refresh = true, bypassCache = true), toshiakiOpenLoad(afterPost = true, searchJump = false, reloadOnOpen = false))
        assertEquals(ToshiakiOpenLoad(refresh = true, bypassCache = true), toshiakiOpenLoad(afterPost = true, searchJump = true, reloadOnOpen = true))
        assertEquals(ToshiakiOpenLoad(refresh = true, bypassCache = false), toshiakiOpenLoad(afterPost = false, searchJump = true, reloadOnOpen = false))
        assertEquals(ToshiakiOpenLoad(refresh = true, bypassCache = false), toshiakiOpenLoad(afterPost = false, searchJump = false, reloadOnOpen = true))
        assertEquals(ToshiakiOpenLoad(refresh = false, bypassCache = false), toshiakiOpenLoad(afterPost = false, searchJump = false, reloadOnOpen = false))
    }

    @Test fun anOlderCompleteCopyDoesNotMakeATruncatedPageWhole() {
        val primary = page("100", "101", "102", "103", truncated = true)
        // Complete in itself, but it ends before the primary does: the gap the primary had is not known to be filled.
        val older = page("100", "101", "102")
        assertTrue(mergeCompatThreadPages(primary, listOf(older)).isTruncated)
        // A complete copy holding every post of the primary fills it.
        val whole = page("100", "101", "102", "103", "104")
        assertFalse(mergeCompatThreadPages(primary, listOf(whole)).isTruncated)
    }

    @Test fun mergedPostsFollowTheThreadsNumbers() {
        val primary = ThreadPage("123", "b", null, null, listOf(post("123", order = 0), post("125", order = 2)))
        val archive = ThreadPage("123", "b", null, null, listOf(post("124")))
        assertEquals(listOf("123", "124", "125"), mergeCompatThreadPages(primary, listOf(archive)).posts.map { it.id })
        // Without numbers (あいもげ's ids): the positions, then the order they came in.
        val named = ThreadPage("x", "b", null, null, listOf(post("a", order = 0), post("c", order = 2)))
        val more = ThreadPage("x", "b", null, null, listOf(post("b", order = 1), post("d")))
        assertEquals(listOf("a", "b", "c", "d"), mergeCompatThreadPages(named, listOf(more)).posts.map { it.id })
    }

    @Test fun quotesBetweenPostsThatMeetInTheMergeAreFound() {
        val primary = ThreadPage("123", "b", null, null, listOf(post("123", "スレ本文"), post("125", "&gt;&gt;124 それな")))
        val archive = ThreadPage("123", "b", null, null, listOf(post("124", "過去ログのレス")))
        val merged = mergeCompatThreadPages(primary, listOf(archive))
        assertEquals(1, merged.posts.single { it.id == "124" }.referencedCount)
    }

    @Test fun aSilentArchiveIsLeftForTheNextAndAWholeCopyEndsTheAsking() = runTest {
        val asked = mutableListOf<String>()
        val result = loadCompatThreadWithFallback(source, false, cache, archiveLoader = { url ->
            asked += url
            if (asked.size == 1) awaitCancellation() else page("123")
        }) { throw NetworkException("gone", statusCode = 404) }
        assertEquals(ToshiakiThreadFetchSource.ARCHIVE, result.getOrThrow().source)
        assertEquals(buildCompatArchiveThreadCandidates(source).take(2), asked)
        assertEquals(ARCHIVE_SILENCE_LIMIT_MILLIS, currentTime)
    }

    @Test fun silentArchivesAreToldAndArchivesWithoutTheThreadAreNot() = runTest {
        suspend fun told(archive: suspend (String) -> ThreadPage): String = loadCompatThreadWithFallback(source, false, cache, archiveLoader = archive) {
            throw NetworkException("HTTP error 404", statusCode = 404)
        }.exceptionOrNull()!!.toCompatUserMessage("失敗")
        assertTrue("過去ログから応答がありません" in told { awaitCancellation() })
        assertTrue("404" in told { throw ArchiveHttpStatusException(404) })
    }
}
