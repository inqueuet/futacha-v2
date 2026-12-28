package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class FutachaCatalogReentryTest {
    @Test fun reentryUsesSessionCacheButManualRefreshAndReloadSettingFetch() = runBlocking {
        val preferences = MutableStateFlow<Map<String, String>>(emptyMap())
        var diskReads = 0
        val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader,
            arrayOf(ClassicStore::class.java)) { _, method, _ ->
            when (method.name) {
                "getPreferences" -> preferences
                "loadCatalogSnapshot" -> { diskReads++; null }
                else -> error("Unexpected call: ${method.name}")
            }
        } as ClassicStore
        var fetches = 0
        val source = object : BoardRepository by FakeBoardRepository() {
            override suspend fun getCatalogPage(board: String, mode: CatalogMode): CatalogPageContent {
                fetches++
                return CatalogPageContent(emptyList())
            }
        }
        val cache = FutachaCatalogMemoryCache()
        val board = "https://example.com/b/"
        val mode = CatalogMode.entries.first { it.sharedCatalogSort() != null }
        val firstScreen = FutachaSharedBoardRepository(source, store, null, cache, entryRefreshOffered = true)
        firstScreen.getCatalogPage(board, mode)
        assertEquals(1, fetches)
        val returnedScreen = FutachaSharedBoardRepository(source, store, null, cache, entryRefreshOffered = true)
        returnedScreen.getCatalogPage(board, mode)
        assertEquals(1, fetches)
        assertEquals(0, diskReads, "An unset reload setting must not show a possibly days-old disk snapshot")
        returnedScreen.getCatalogPage(board, mode)
        assertEquals(2, fetches, "Explicit refresh must bypass both caches")
        preferences.value = mapOf(classicPreferenceStorageKey("catalog", "catalogOpenWithReload") to "ON")
        FutachaSharedBoardRepository(source, store, null, cache, entryRefreshOffered = true).getCatalogPage(board, mode)
        assertEquals(3, fetches)
        preferences.value = emptyMap()
        FutachaSharedBoardRepository(source, store, null, cache, entryRefreshOffered = true).getCatalogPage("https://example.com/other/", mode)
        assertEquals(4, fetches, "A different board cannot reuse this catalog")
        preferences.value = mapOf(classicPreferenceStorageKey("catalog", "catalogOpenWithReload") to "OFF")
        FutachaSharedBoardRepository(source, store, null, FutachaCatalogMemoryCache(), entryRefreshOffered = true).getCatalogPage(board, mode)
        assertEquals(1, diskReads, "An explicit OFF may use the stored snapshot")
        assertEquals(5, fetches, "No stored snapshot falls back to fetching")
    }

    /** 「板一覧から開いた時だけ更新して先頭へ」：opening the board asks the site whatever 「開いた時リロード」 says. */
    @Test fun openingFromTheBoardsFetchesWhenThatSettingIsOn() = runBlocking {
        val preferences = MutableStateFlow(mapOf(classicPreferenceStorageKey("catalog", "catalogOpenWithReload") to "OFF",
            classicPreferenceStorageKey("catalog", "catalogRefreshOnlyOnEntry") to "ON"))
        val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { _, method, _ ->
            if (method.name == "getPreferences") preferences else error("Unexpected call: ${method.name}")
        } as ClassicStore
        var fetches = 0
        val source = object : BoardRepository by FakeBoardRepository() {
            override suspend fun getCatalogPage(board: String, mode: CatalogMode): CatalogPageContent {
                fetches++
                return CatalogPageContent(emptyList())
            }
        }
        val cache = FutachaCatalogMemoryCache()
        val mode = CatalogMode.entries.first { it.sharedCatalogSort() != null }
        repeat(2) { FutachaSharedBoardRepository(source, store, null, cache, entryRefreshOffered = true).getCatalogPage("https://example.com/b/", mode) }
        assertEquals(2, fetches)
        // ふたばー風 and ふたったー風 do not show it: a list already seen is reused, as before.
        FutachaSharedBoardRepository(source, store, null, cache, entryRefreshOffered = false).getCatalogPage("https://example.com/b/", mode)
        assertEquals(2, fetches)
        val opening = com.valoser.futacha.shared.ui.board.catalog.CatalogRuntimeViewModel()
        assertEquals(listOf(true, false, false), List(3) { opening.takeOpening() }, "an order chosen later is not an opening")
    }
}
