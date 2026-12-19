package com.valoser.futacha.shared.mix

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The catalog cache tells board sets apart by their boards, and keeps a bounded number of catalogs and finish times. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MixCatalogCacheKeyTest {
    // "Aa" and "BB" have the same hash, so the two sets' joined URLs do too.
    private val first = BoardSummary("aa", "aa", "", "https://may.2chan.net/Aa/", "")
    private val second = BoardSummary("bb", "bb", "", "https://may.2chan.net/BB/", "")

    private fun result(mix: ResolvedMix, token: Long, at: Long = 1_000) = MixFetchResult(token, mix.boards.map {
        MixEntry(it, CatalogItem("1", "${it.url}res/1.htm", it.name, null, null, replyCount = 0),
            MixEntryKey(it.url, "1"), null, false, 0, 1)
    }, emptySet(), emptyMap(), mix.skipped, at)

    @Test fun twoBoardSetsWithTheSameHashAreFetchedEachAndShowTheirOwnBoards() = runTest {
        assertEquals(first.url.hashCode(), second.url.hashCode(), "the sets collide under a hash")
        val cache = MixCatalogSessionCache()
        val fetched = mutableListOf<List<String>>()
        fun session() = MixCatalogSession(backgroundScope, cache, { 1_000 },
            resolve = { def, all -> resolveMixMembers(def, all, true, { false }, { false }) },
            fetch = { mix, token -> fetched += mix.boards.map { it.url }; result(mix, token) })
        val boards = listOf(first, second)
        for (board in listOf(first, second)) {
            val s = session()
            s.show(MixDefinition("mix-1", "m", listOf(board.url), MixOrderKind.NEW, 1), boards)
            runCurrent()
            assertEquals(listOf(board.url), s.state.value.result?.entries?.map { it.board.url })
            s.close()
        }
        assertEquals(listOf(listOf(first.url), listOf(second.url)), fetched)
    }

    @Test fun catalogsAndFinishTimesStayWithinTheLimitAndGoWithTheirMix() {
        val cache = MixCatalogSessionCache(maxEntries = 4)
        fun r(at: Long) = MixFetchResult(1, emptyList(), emptySet(), emptyMap(), emptyMap(), at)
        repeat(50) { i ->
            cache.put(MixCacheKey("mix-$i", MixOrderKind.NEW, listOf(first.url)), r(1_000))
            cache.markFinished("mix-$i", 1_000)
        }
        assertEquals(4 to 4, cache.sizes())
        assertNotNull(cache.lastFinishedAt("mix-49"))
        assertNull(cache.lastFinishedAt("mix-0"))

        cache.retain(setOf("mix-48"))
        assertEquals(1 to 1, cache.sizes())
        cache.remove("mix-48")
        assertEquals(0 to 0, cache.sizes())

        // What can no longer be used goes as the next comes in.
        cache.put(MixCacheKey("old", MixOrderKind.NEW, listOf(first.url)), r(1_000))
        cache.markFinished("old", 1_000)
        cache.put(MixCacheKey("new", MixOrderKind.NEW, listOf(first.url)), r(1_000 + MIX_CACHE_REUSE_MILLIS))
        cache.markFinished("new", 1_000 + MIX_MANUAL_REFRESH_GAP_MILLIS)
        assertEquals(1 to 1, cache.sizes())
        assertTrue(cache.lastFinishedAt("old") == null)
    }
}
