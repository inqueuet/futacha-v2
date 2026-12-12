package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompatCatalogExtraModeTest {
    private val board = "compat_board_abc"

    @Test
    fun theExtraOrderIsAKeyOfItsOwnAndTheEnumIsUntouched() {
        assertEquals("compat.catalog.extraMode.$board", toshiakiCatalogExtraModeKey(board))
        assertTrue(toshiakiCatalogExtraModeKey(board) < "compat.ownpost.")
        assertEquals(listOf("CATALOG", "NEW", "OLD", "MANY", "FEW", "LIVELY"), ClassicCatalogSort.entries.map { it.name })
        assertNull(toshiakiCatalogExtraMode(emptyMap(), board))
        assertNull(toshiakiCatalogExtraMode(mapOf(toshiakiCatalogExtraModeKey(board) to "BOGUS"), board))
        assertEquals(ToshiakiCatalogExtraMode.SO, toshiakiCatalogExtraMode(mapOf(toshiakiCatalogExtraModeKey(board) to "SO"), board))
        assertEquals(ToshiakiCatalogExtraMode.WATCH, toshiakiCatalogExtraMode(mapOf(toshiakiCatalogExtraModeKey(board) to "WATCH"), board))
        // Another board's value does not leak.
        assertNull(toshiakiCatalogExtraMode(mapOf(toshiakiCatalogExtraModeKey("compat_board_other") to "SO"), board))
        assertEquals(listOf("そ順", "監視"), ToshiakiCatalogExtraMode.entries.map { it.label })
    }

    @Test
    fun soFetchesSortEightAndWatchHasNoSingleMode() {
        assertEquals(CatalogMode.So, ToshiakiCatalogExtraMode.SO.fetchMode())
        assertEquals("8", ToshiakiCatalogExtraMode.SO.fetchMode()?.sortParam)
        assertNull(ToshiakiCatalogExtraMode.WATCH.fetchMode())
    }

    @Test
    fun watchWordsArePatrolWordsThenCatalogExtractionWordsOfTheBoard() {
        fun rule(kind: ClassicNgKind, value: String) = ClassicNgRule("id-$value", kind, board, value, 0L)
        val words = toshiakiCatalogWatchModeWords(
            patrolWords = listOf("猫", " 犬 ", ""),
            boardCatalogRules = listOf(
                rule(ClassicNgKind.CATALOG_EXTRACT, "鳥"),
                rule(ClassicNgKind.CATALOG_EXTRACT, "猫"),
                rule(ClassicNgKind.CATALOG_IGNORE, "隠す")
            )
        )
        assertEquals(listOf("猫", "犬", "鳥"), words)
    }

    private class RecordingRepository(private val items: List<CatalogItem>) : com.valoser.futacha.shared.repo.BoardRepository by FakeBoardRepository() {
        val modes = mutableListOf<CatalogMode>()
        override suspend fun getCatalogWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings): List<CatalogItem> {
            modes += mode
            return items
        }
        override suspend fun getCatalogPageWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings) =
            com.valoser.futacha.shared.model.CatalogPageContent(getCatalogWithSettings(board, mode, settings))
    }

    private fun item(id: String, title: String, replies: Int = 1) =
        CatalogItem(id, "https://may.2chan.net/b/res/$id.htm", title, null, null, replyCount = replies)

    @Test
    fun theFetchUsesTheBoardOrderTheExtraOrderOrTheWatchCatalogs() = runBlocking {
        val items = listOf(item("1", "猫の話", 5), item("2", "犬の話", 3), item("3", "鳥の話", 9))
        val settings = CatalogFetchSettings()

        val plain = RecordingRepository(items)
        assertEquals(items, fetchCompatCatalogItems(plain, "https://may.2chan.net/b/", CatalogMode.New, null, settings) { emptyList() })
        assertEquals(listOf(CatalogMode.New), plain.modes)

        val so = RecordingRepository(items)
        assertEquals(items, fetchCompatCatalogItems(so, "https://may.2chan.net/b/", CatalogMode.New, ToshiakiCatalogExtraMode.SO, settings) { emptyList() })
        assertEquals(listOf(CatalogMode.So), so.modes)

        val watch = RecordingRepository(items)
        val watched = fetchCompatCatalogItems(watch, "https://may.2chan.net/b/", CatalogMode.New, ToshiakiCatalogExtraMode.WATCH, settings) { listOf("猫", "鳥") }
        assertEquals(listOf("3", "1"), watched.map { it.id })
        assertEquals(CatalogMode.watchSourceModes.toSet(), watch.modes.toSet())

        // No words: empty, and nothing is fetched (as ふたちゃ's 監視).
        val none = RecordingRepository(items)
        assertEquals(emptyList(), fetchCompatCatalogItems(none, "https://may.2chan.net/b/", CatalogMode.New, ToshiakiCatalogExtraMode.WATCH, settings) { emptyList() })
        assertEquals(emptyList(), none.modes)
    }

    /** Re-audit L14: "前の状態に戻す" says it cannot go back in "そ順"/"監視" instead of showing the board's own order. */
    @Test
    fun theExtraOrdersRefuseGoingBack() {
        kotlin.test.assertNull(toshiakiCatalogRollbackRefusal(null))
        kotlin.test.assertEquals("「監視」の一覧は前の状態に戻せません", toshiakiCatalogRollbackRefusal(ToshiakiCatalogExtraMode.WATCH))
    }
}
