package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The per-board "そ順"/"監視" key of としあき(仮) (2026-10-13 全体検証 3.4): an order chosen by the AI replaces it, as the
 * catalog's dialog does, and deleting the board removes it, so the board added again starts in its own order.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatCatalogExtraModeStoreTest {
    private val mayUrl = "https://may.2chan.net/b/"
    private val may = ClassicBoard(compatBoardKey(mayUrl), "may", mayUrl, mayUrl, 0)
    private val imgUrl = "https://img.2chan.net/b/"
    private val img = ClassicBoard(compatBoardKey(imgUrl), "img", imgUrl, imgUrl, 1)

    private fun withStore(block: suspend (AndroidCompatibilityStore) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("catalog-extra-mode").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            store.upsertBoards(listOf(may, img))
            block(store)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun anOrderChosenByTheAiReplacesTheExtraOrder() = withStore { store ->
        store.savePreference(toshiakiCatalogExtraModeKey(may.key), ToshiakiCatalogExtraMode.SO.storedValue)
        store.savePreference(toshiakiCatalogExtraModeKey(img.key), ToshiakiCatalogExtraMode.WATCH.storedValue)
        saveCompatCatalogSortChoice(store, may.key, ClassicCatalogSort.NEW)
        assertEquals(ClassicCatalogSort.NEW, store.loadCatalogPreference(may.key).sort)
        val preferences = store.preferences.first()
        // What the screen shows first is now the chosen order.
        assertNull(toshiakiCatalogExtraMode(preferences, may.key))
        assertNull(preferences[toshiakiCatalogExtraModeKey(may.key)])
        // Another board keeps its own.
        assertEquals(ToshiakiCatalogExtraMode.WATCH, toshiakiCatalogExtraMode(preferences, img.key))
    }

    @Test
    fun deletingTheBoardRemovesItsExtraOrderAndTheBoardAddedAgainStartsWithoutIt() = withStore { store ->
        store.savePreference(toshiakiCatalogExtraModeKey(may.key), ToshiakiCatalogExtraMode.SO.storedValue)
        store.savePreference(toshiakiCatalogExtraModeKey(img.key), ToshiakiCatalogExtraMode.WATCH.storedValue)
        store.deleteBoard(may.key)
        assertNull(store.preferences.first()[toshiakiCatalogExtraModeKey(may.key)])
        store.upsertBoard(may)
        val preferences = store.preferences.first()
        assertNull(toshiakiCatalogExtraMode(preferences, may.key))
        assertEquals(ToshiakiCatalogExtraMode.WATCH, toshiakiCatalogExtraMode(preferences, img.key))
    }
}
