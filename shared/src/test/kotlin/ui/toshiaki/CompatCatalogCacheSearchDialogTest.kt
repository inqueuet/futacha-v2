package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule

class CompatCatalogCacheSearchDialogTest {
    @get:Rule val never = NeverCalled()

    @Test
    fun modeLabelsMatchTheReferenceRadioButtons() {
        assertEquals("OR検索", toshiakiCatalogCacheSearchModeLabel(ToshiakiCatalogCacheSearchMode.OR))
        assertEquals("AND検索", toshiakiCatalogCacheSearchModeLabel(ToshiakiCatalogCacheSearchMode.AND))
    }

    @Test
    fun legacyResponseUsesCatalogThumbnailFieldAndMapsMetadata() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) {
                    respond(
                        """
                        {"l":[{"u":"http://may.2chan.net/b/res/123.htm","t":"猫 test","C":"37","c":"http://may.2chan.net/b/thumb/123s.jpg","e":"120","f":"80"}]}
                        """.trimIndent(),
                        200,
                        mapOf("Content-Type" to "application/json")
                    )
        }
        try {
            val result = searchLegacyCompatCatalogCache(
                client.http,
                "https://may.2chan.net/b/",
                "猫"
            ).getOrThrow()

            assertEquals(1, result.size)
            assertEquals("123", result.single().id)
            assertEquals("猫 test", result.single().title)
            assertEquals("https://may.2chan.net/b/thumb/123s.jpg", result.single().thumbnailUrl)
            assertEquals(120, result.single().thumbnailWidth)
            assertEquals(80, result.single().thumbnailHeight)
            assertEquals(37, result.single().replyCount)
        } finally {
            client.close()
        }
    }

    @Test
    fun cacheResultsSupportOrAndFilteringLikeLegacySearch() {
        val items = listOf(
            cacheItem("1", "猫 犬"),
            cacheItem("2", "猫 鳥"),
            cacheItem("3", "犬 鳥")
        )

        assertEquals(
            listOf("1", "2", "3"),
            filterLegacyCompatCatalogCache(
                items,
                "猫 鳥",
                ToshiakiCatalogCacheSearchMode.OR
            ).map(CatalogItem::id)
        )
        assertEquals(
            listOf("2"),
            filterLegacyCompatCatalogCache(
                items,
                "猫 鳥",
                ToshiakiCatalogCacheSearchMode.AND
            ).map(CatalogItem::id)
        )
        assertTrue(
            filterLegacyCompatCatalogCache(
                items,
                "999",
                ToshiakiCatalogCacheSearchMode.OR
            ).isEmpty()
        )
        assertEquals(
            listOf("1"),
            filterLegacyCompatCatalogCache(
                listOf(cacheItem("1", "ガッツポーズ"), cacheItem("2", "別")),
                "ｶﾞｯﾂ",
                ToshiakiCatalogCacheSearchMode.OR
            ).map(CatalogItem::id)
        )
    }

    @Test
    fun keywordHistoryMatchesReferenceNormalizationAndLimits() {
        assertEquals(
            listOf("猫 犬", "鳥"),
            normalizeCompatCacheSearchHistory(" 猫　犬\n猫 犬\r\n鳥\n")
        )
        assertEquals(
            listOf("鳥", "猫", "犬"),
            rememberCompatCacheSearchKeyword(listOf("猫", "鳥", "犬"), "鳥")
        )
        assertEquals(
            listOf("猫 犬", "猫"),
            toshiakiCacheSearchSuggestions(listOf("猫 犬", "犬", "猫"), "猫")
        )
        assertEquals(
            50,
            rememberCompatCacheSearchKeyword((1..50).map { "old$it" }, "new").size
        )
    }

    @Test
    fun switchingFromAndBackToOrUsesStableBaseResults() {
        val base = listOf(
            cacheItem("1", "猫 犬"),
            cacheItem("2", "猫 鳥"),
            cacheItem("3", "犬 鳥")
        )
        val andResults = filterLegacyCompatCatalogCache(
            base,
            "猫 鳥",
            ToshiakiCatalogCacheSearchMode.AND
        )

        assertEquals(listOf("2"), andResults.map(CatalogItem::id))
        assertEquals(
            listOf("1", "2", "3"),
            filterLegacyCompatCatalogCache(
                base,
                "猫 鳥",
                ToshiakiCatalogCacheSearchMode.OR
            ).map(CatalogItem::id)
        )
    }

    @Test
    fun remoteCacheResultsMergeMatchingLocalHistoryForCurrentBoardOnly() {
        val remote = listOf(cacheItem("1", "猫 remote"))
        val local = listOf(
            historyItem("1", "猫 duplicate", "may-b"),
            historyItem("2", "猫 local", "may-b"),
            historyItem("3", "猫 other board", "img-b"),
            historyItem("4", "犬", "may-b")
        )

        val merged = mergeCompatCacheSearchResults(remote, local, "may-b", "猫")

        assertEquals(listOf("1", "2"), merged.map(CatalogItem::id))
        assertEquals("猫 remote", merged.first().title)
    }

    @Test
    fun cachedDroppedThreadBodyParticipatesInOrAndSearchWithoutChangingItsTitle() {
        val local = listOf(historyItem("2", "題名にはない", "may-b"))
        val body = toshiakiCacheSearchBodyText(
            ClassicThreadSnapshot(
                tabKey = "thread-2",
                revision = 1L,
                fetchedAtEpochMillis = 1L,
                posts = listOf(
                    ClassicPostSnapshot(
                        position = 0,
                        postNo = "2",
                        subject = "被写体",
                        timestamp = "now",
                        messageHtml = "<b>猫</b> と 犬"
                    )
                )
            )
        )
        val merged = mergeCompatCacheSearchResults(
            remoteResults = emptyList(),
            localHistory = local,
            boardKey = "may-b",
            query = "猫 犬",
            bodyTextByThreadId = mapOf("2" to body)
        )

        assertEquals("題名にはない", merged.single().title)
        assertEquals(
            listOf("2"),
            filterLegacyCompatCatalogCache(
                merged,
                "猫 犬",
                ToshiakiCatalogCacheSearchMode.AND,
                supplementalTextById = mapOf("2" to body)
            ).map(CatalogItem::id)
        )
    }

    @Test
    fun emptyQueryShowsNewestHistorySuggestionsLikeReferenceDialog() {
        assertEquals(
            listOf("猫", "犬"),
            toshiakiCacheSearchSuggestions(listOf("猫", "犬"), "")
        )
    }

    @Test
    fun preNormalizedBodiesGiveTheSameResultsAsRawBodies() {
        val local = listOf(
            historyItem("2", "ＡＢＣ 題名", "may-b"),
            historyItem("3", "無関係", "may-b"),
            historyItem("4", "題名なし", "may-b")
        )
        val raw = mapOf("3" to "<b>ｶﾀｶﾅ</b> と ABC", "4" to "犬")
        val normalized = raw.mapValues { com.valoser.futacha.shared.text.normalizeCompatSearchText(it.value) }
        listOf("abc", "カタカナ 犬", "ABC カタカナ", "4").forEach { query ->
            val merged = mergeCompatCacheSearchResults(emptyList(), local, "may-b", query, raw)
            assertEquals(
                merged,
                mergeCompatCacheSearchResultsNormalized(emptyList(), local, "may-b", query, normalized)
            )
            ToshiakiCatalogCacheSearchMode.entries.forEach { mode ->
                assertEquals(
                    filterLegacyCompatCatalogCache(merged, query, mode, raw),
                    filterLegacyCompatCatalogCacheNormalized(merged, query, mode, normalized)
                )
            }
        }
    }

    @Test
    fun theCacheSearchAsksTheArchiveSearchPerTermFirstAndOpensTheOriginalThread() = runBlocking {
        val asked = mutableListOf<String>()
        var legacyAsked = false
        val matched = mutableMapOf<String, MutableSet<String>>()
        val result = searchCompatCatalogCacheRemote(
            httpClient = FakeHttp(HttpStack.OkHttp) { never("no network") }.http,
            boardUrl = "https://may.2chan.net/b/futaba.php",
            query = "猫  鳥",
            searchArchive = { term, scope ->
                asked += "${scope.server}/${scope.board}/$term"
                listOf(
                    ArchiveSearchItem(
                        threadId = if (term == "猫") "11" else "12",
                        server = "may",
                        board = "b",
                        title = "スレの題名",
                        htmlUrl = "https://may.inqueuet.com/b/$term.htm",
                        thumbUrl = "https://may.inqueuet.com/thumb.jpg",
                        replyCount = 120
                    )
                )
            },
            searchLegacy = { legacyAsked = true; Result.success(emptyList()) },
            onRemoteTermMatch = { id, term -> matched.getOrPut(id) { mutableSetOf() }.add(term) }
        ).getOrThrow()

        assertEquals(listOf("may/b/猫", "may/b/鳥"), asked)
        assertEquals(listOf("11", "12"), result.map(CatalogItem::id))
        assertEquals("https://may.2chan.net/b/res/11.htm", result.first().threadUrl)
        assertEquals(120, result.first().replyCount)
        assertEquals(mapOf("11" to setOf("猫"), "12" to setOf("鳥")), matched)
        assertTrue(!legacyAsked, "the old server is only a quiet fallback")
    }

    @Test
    fun theOldServersForbiddenAnswerIsNeverWhatTheScreenShows() = runBlocking {
        val forbidden = FakeHttp(HttpStack.OkHttp) { respond("Forbidden", 403) }
        try {
            // The archive search finds nothing and the old server answers 403 (as it did on 2026-11-08): no error.
            val empty = searchCompatCatalogCacheRemote(
                httpClient = forbidden.http,
                boardUrl = "https://may.2chan.net/b/",
                query = "猫",
                searchArchive = { _, _ -> emptyList() }
            )
            assertTrue(empty.isSuccess)
            assertTrue(empty.getOrThrow().isEmpty())

            // The archive search fails too: its reason is shown, not the old server's 403.
            val failed = searchCompatCatalogCacheRemote(
                httpClient = forbidden.http,
                boardUrl = "https://may.2chan.net/b/",
                query = "猫",
                searchArchive = { _, _ -> throw IllegalStateException("過去ログ検索に失敗しました (HTTP 503)") }
            )
            assertEquals("過去ログ検索に失敗しました (HTTP 503)", failed.exceptionOrNull()?.message)

            // When the old server answers again, its results are still used.
            val legacy = searchCompatCatalogCacheRemote(
                httpClient = forbidden.http,
                boardUrl = "https://may.2chan.net/b/",
                query = "猫",
                searchArchive = { _, _ -> emptyList() },
                searchLegacy = { Result.success(listOf(cacheItem("7", "猫"))) }
            ).getOrThrow()
            assertEquals(listOf("7"), legacy.map(CatalogItem::id))
        } finally {
            forbidden.close()
        }
    }

    @Test
    fun aStalledArchiveSearchEndsTheWholeSearchWithinItsTimeLimit() = runBlocking {
        val asked = mutableListOf<String>()
        var legacyAsked = false
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val result = searchCompatCatalogCacheRemote(
            httpClient = FakeHttp(HttpStack.OkHttp) { never("no network") }.http,
            boardUrl = "https://may.2chan.net/b/",
            query = "猫 鳥 犬",
            searchArchive = { term, _ -> asked += term; kotlinx.coroutines.awaitCancellation() },
            searchLegacy = { legacyAsked = true; kotlinx.coroutines.awaitCancellation() },
            totalTimeoutMillis = 300
        )
        assertTrue(started.elapsedNow().inWholeMilliseconds < 5_000, "the search must not wait past its limit")
        assertTrue(result.exceptionOrNull() is ToshiakiCacheSearchTimeoutException)
        assertEquals(listOf("猫"), asked, "the remaining terms are not searched after the time is used up")
        assertTrue(!legacyAsked)

        // A board without an archive scope goes to the old server under the same limit.
        val legacyOnly = searchCompatCatalogCacheRemote(
            httpClient = FakeHttp(HttpStack.OkHttp) { never("no network") }.http,
            boardUrl = "tutorial",
            query = "猫",
            searchLegacy = { kotlinx.coroutines.awaitCancellation() },
            totalTimeoutMillis = 300
        )
        assertTrue(legacyOnly.exceptionOrNull() is ToshiakiCacheSearchTimeoutException)
    }

    private fun cacheItem(id: String, title: String) = CatalogItem(
        id = id,
        threadUrl = "https://may.2chan.net/b/res/$id.htm",
        title = title,
        thumbnailUrl = null,
        fullImageUrl = null,
        replyCount = 0
    )

    private fun historyItem(id: String, title: String, boardKey: String) = ClassicHistoryEntry(
        canonicalUrl = "https://may.2chan.net/b/res/$id.htm",
        originalUrl = "https://may.2chan.net/b/res/$id.htm",
        boardKey = boardKey,
        boardName = boardKey,
        threadNo = id,
        title = title,
        replyCount = 1,
        contentUpdatedAtEpochMillis = 1L
    )
}
