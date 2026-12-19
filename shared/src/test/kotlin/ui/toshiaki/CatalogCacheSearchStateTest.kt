package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.model.CatalogItem
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The cache search: a cached body that could not be read is counted, not taken as absent, and a search that matched
 * nothing then says it could not look at all; the bodies are read by two workers, not one waiting job per history row;
 * a finished search is one value, so nothing of an earlier search is left to come back.
 */
class CatalogCacheSearchStateTest {
    private fun body(text: String) = ClassicThreadSnapshot(
        tabKey = "t", revision = 1, fetchedAtEpochMillis = 1,
        posts = listOf(ClassicPostSnapshot(position = 0, postNo = "1", timestamp = "t", messageHtml = text)),
    )

    private val terms = toshiakiCacheSearchTerms("猫")

    @Test
    fun aBodyThatCannotBeReadIsCountedNotTakenAsAbsent() = runBlocking {
        val threads = listOf("1" to "a", "2" to "b", "3" to "c")
        val scan = scanToshiakiCachedBodies(threads, terms) { url ->
            when (url) {
                "a" -> body("猫がいる")
                "b" -> throw java.io.IOException("the database could not be read")
                else -> null
            }
        }
        assertEquals(mapOf("1" to setOf(0)), scan.matches)
        assertEquals(1, scan.unread, "the failed read, not the absent body")
        val failure = toshiakiCacheSearchFailure(remotePartFailed = false, remoteFailed = false, remoteMessage = null, noClient = false, localUnread = scan.unread)
        assertNotNull(failure, "a search that could not read all says so")
        assertNull(toshiakiCacheSearchFailure(remotePartFailed = false, remoteFailed = false, remoteMessage = null, noClient = false, localUnread = 0))
    }

    /** However long the history, only the workers are alive, and at most two bodies are read at once. */
    @Test
    fun theBodiesAreReadByTwoWorkersWhateverTheLengthOfTheHistory() = runBlocking {
        val threads = (1..300).map { "$it" to "u$it" }
        val reading = AtomicInteger()
        var mostReading = 0
        var mostAlive = 0
        val scan = scanToshiakiCachedBodies(threads, terms) { url ->
            val now = reading.incrementAndGet()
            mostReading = maxOf(mostReading, now)
            // The jobs alive beside this one: the workers, not one per thread.
            val siblings = currentCoroutineContext()[Job]?.parent?.children?.count() ?: 0
            mostAlive = maxOf(mostAlive, siblings)
            delay(1)
            reading.decrementAndGet()
            if (url == "u7") body("猫") else null
        }
        assertEquals(mapOf("7" to setOf(0)), scan.matches)
        assertTrue(mostReading <= TOSHIAKI_BODY_SCAN_WORKERS, "read at once: $mostReading")
        assertTrue(mostAlive <= TOSHIAKI_BODY_SCAN_WORKERS, "jobs alive: $mostAlive")
    }

    @Test
    fun aFailedSearchKeepsNothingOfTheSearchBefore() {
        val item = CatalogItem(id = "1", threadUrl = "https://may.2chan.net/b/res/1.htm", title = "猫", thumbnailUrl = null, fullImageUrl = null, replyCount = 1)
        val first = ToshiakiCacheSearchDone("猫", terms, listOf(item), emptyMap(), null)
        assertEquals(listOf(item), first.cacheSearchRows(ToshiakiCatalogCacheSearchMode.OR))
        val failed = ToshiakiCacheSearchDone("犬", toshiakiCacheSearchTerms("犬"), emptyList(), emptyMap(), "過去スレ検索に失敗しました")
        for (mode in ToshiakiCatalogCacheSearchMode.entries) assertEquals(emptyList(), failed.cacheSearchRows(mode), "$mode")
    }

    /** The intended split: a full-width space separates words as a half-width one does. */
    @Test
    fun aFullWidthSpaceSplitsTheWordsAsAHalfWidthOne() {
        assertEquals(listOf("猫", "犬"), toshiakiCacheSearchTerms(cleanCompatCacheSearchKeyword("猫　犬")).map { it.raw })
        assertEquals(listOf("猫", "犬"), toshiakiCacheSearchTerms(cleanCompatCacheSearchKeyword("猫 犬")).map { it.raw })
    }
}
