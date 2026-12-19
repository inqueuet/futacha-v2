package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.model.CatalogItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Phase 14 stage 5 (7-2 B): the decisions taken out of ToshiakiCatalogScreen's and ToshiakiThreadScreen's effects. The tables are what the
 * effects answered before (the same expressions, now named).
 */
class CompatScreenDecisionsTest {
    private fun item(id: String, title: String? = "スレ$id", replies: Int = 3, thumb: String? = null, full: String? = null) =
        CatalogItem(id = id, threadUrl = "https://img.2chan.net/b/res/$id.htm", title = title,
            thumbnailUrl = thumb, fullImageUrl = full, replyCount = replies)

    @Test fun phashCandidatesTakeEachImageOnceInCatalogOrder() {
        val items = listOf(
            item("1", thumb = "https://img.2chan.net/b/cat/1s.jpg", full = "https://img.2chan.net/b/src/1.jpg"),
            item("2", thumb = "https://img.2chan.net/b/cat/2s.jpg", full = "https://img.2chan.net/b/src/2.mp4"),
            item("3"),
            item("4", thumb = "https://img.2chan.net/b/cat/4s.jpg", full = " "),
            item("5", thumb = "https://img.2chan.net/b/cat/x.jpg", full = "https://img.2chan.net/b/src/1.jpg"),
        )
        assertEquals(
            listOf(
                "1" to "https://img.2chan.net/b/src/1.jpg",
                "2" to "https://img.2chan.net/b/cat/2s.jpg", // a video: its thumbnail
                "4" to "https://img.2chan.net/b/cat/4s.jpg", // a blank original: the thumbnail
            ),
            toshiakiCatalogPhashCandidates(items),
        )
    }

    @Test fun everyThreadIsAPhashCandidateAndOnly256AreFetched() = kotlinx.coroutines.runBlocking {
        val items = (1..300).map { item("$it", full = "https://img.2chan.net/b/src/$it.jpg") }
        val candidates = toshiakiCatalogPhashCandidates(items)
        assertEquals(300, candidates.size)
        val lookups = lookUpImagePhashes(candidates, { emptyMap() })
        assertEquals(256, lookups.toFetch.size)
        assertEquals("256", lookups.toFetch.last().first)
    }

    @Test fun onlyValidStoredHashesCount() {
        val candidates = listOf("1" to "https://a/1.jpg", "2" to "https://a/2.jpg", "3" to "https://a/3.jpg", "4" to "https://a/4.jpg")
        val stored = mapOf(
            classicImagePhashCachePreferenceKey("https://a/1.jpg") to "0123456789abcdef",
            classicImagePhashCachePreferenceKey("https://a/2.jpg") to "0123",
            classicImagePhashCachePreferenceKey(" https://a/3.jpg ") to "FEDCBA9876543210", // the key trims the URL
            classicImagePhashCachePreferenceKey("https://a/4.jpg") to "0123456789abcdeg",
        )
        val known = kotlinx.coroutines.runBlocking { lookUpImagePhashes(candidates, { keys -> stored.filterKeys { it in keys } }).known }
        assertEquals(mapOf("1" to "0123456789abcdef", "3" to "FEDCBA9876543210"), known)
    }

    @Test fun titleLookupTakesReplyCountTitlesNotYetLookedUp() {
        val items = listOf(
            item("1", title = "5", replies = 5),
            item("2", title = "普通の題", replies = 5),
            item("3", title = "", replies = 0),
            item("4", title = null, replies = 2),
            item("5", title = "7", replies = 7),
        )
        val resolved = mapOf("5" to "見つけた題", "4" to " ")
        assertEquals(listOf("1", "3", "4"), toshiakiCatalogTitleLookupCandidates(items, resolved).map { it.id })
    }

    @Test fun titleLookupStopsAt12() {
        val items = (1..20).map { item("$it", title = "$it", replies = it) }
        assertEquals((1..12).map { "$it" }, toshiakiCatalogTitleLookupCandidates(items, emptyMap()).map { it.id })
    }

    private fun post(no: String) = com.valoser.futacha.shared.classic.ClassicPostSnapshot(
        position = no.toInt(), postNo = no, timestamp = "", messageHtml = "")
    private fun rule(value: String, kind: com.valoser.futacha.shared.classic.ClassicNgKind, regex: Boolean = false) =
        com.valoser.futacha.shared.classic.ClassicNgRule(id = value, kind = kind, scopeKey = "*", normalizedValue = value,
            createdAtEpochMillis = 0L, isRegex = regex)

    @Test fun phashHidesPostsWithinTheThreshold() {
        val phash = com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_IMAGE_PHASH
        val posts = listOf(post("1"), post("2"), post("3"), post("4"))
        val hashes = mapOf(
            "1" to "0000000000000000", // the rule itself
            "2" to "000000000000000f", // 4 bits apart
            "3" to "00000000000000ff", // 8 bits apart
            "5" to "0000000000000000", // not in the thread
        )
        val rules = listOf(rule("0000000000000000", phash))
        assertEquals(setOf("1", "2", "3"), toshiakiThreadPhashHiddenPostNos(posts, hashes, rules, threshold = 8))
        assertEquals(setOf("1", "2"), toshiakiThreadPhashHiddenPostNos(posts, hashes, rules, threshold = 4))
        assertEquals(setOf("1"), toshiakiThreadPhashHiddenPostNos(posts, hashes, rules, threshold = -3)) // clamped to 0
        assertEquals(emptySet(), toshiakiThreadPhashHiddenPostNos(posts, hashes, emptyList(), threshold = 16))
    }

    @Test fun theThreadNgFilterRunsOnMainOnlyForAShortThreadWithoutARegex() {
        val word = com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_WORD
        val plain = listOf(rule("a", word))
        val regex = listOf(rule("b.*", word, regex = true))
        assertTrue(toshiakiThreadNgFiltersOnMain(TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT, plain, emptyList()))
        assertFalse(toshiakiThreadNgFiltersOnMain(TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT + 1, plain, emptyList()))
        assertFalse(toshiakiThreadNgFiltersOnMain(1, regex, emptyList()))
        assertFalse(toshiakiThreadNgFiltersOnMain(1, plain, regex))
        assertTrue(toshiakiThreadNgFiltersOnMain(0, emptyList(), emptyList()))
    }

    @Test fun viewedFirstIsClearedOnlyOnceTheOrderIsKnownAndHasChanged() {
        assertTrue(toshiakiViewedFirstIsStale(preferenceLoaded = true, heldTag = "a", currentTag = "b"))
        assertFalse(toshiakiViewedFirstIsStale(preferenceLoaded = false, heldTag = "a", currentTag = "b"))
        assertFalse(toshiakiViewedFirstIsStale(preferenceLoaded = true, heldTag = null, currentTag = "b"))
        assertFalse(toshiakiViewedFirstIsStale(preferenceLoaded = true, heldTag = "b", currentTag = "b"))
    }
}
