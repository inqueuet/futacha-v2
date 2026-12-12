package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicTab
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Review 2026-11-11 (としあき(仮)): optional link between closing a tab and deleting its history,
 * and the clear button at the right end of the search fields.
 */
class ToshiakiTabHistoryAndSearchClearTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private fun src(path: String) = File(root, "shared/src/main/kotlin/$path").readText()

    private fun url(n: Int) = "https://may.2chan.net/b/res/$n.htm"
    private fun tab(n: Int) = ClassicTab(key = "tab$n", canonicalUrl = url(n), originalUrl = url(n), boardKey = "b", boardName = "二次元裏", threadNo = "$n", title = "題$n", insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L)
    private fun history(n: Int) = ClassicHistoryEntry(canonicalUrl = url(n), originalUrl = url(n), boardKey = "b", boardName = "二次元裏", threadNo = "$n", title = "題$n", contentUpdatedAtEpochMillis = 1L)

    @Test
    fun bothSwitchesAreOffUnlessTurnedOn() {
        assertFalse(toshiakiTabCloseDeletesHistory(emptyMap()))
        assertFalse(toshiakiHistoryDeleteClosesTab(emptyMap()))
        assertFalse(toshiakiTabCloseDeletesHistory(mapOf(TOSHIAKI_TAB_CLOSE_DELETES_HISTORY_STORAGE_KEY to "OFF")))
        assertTrue(toshiakiTabCloseDeletesHistory(mapOf(TOSHIAKI_TAB_CLOSE_DELETES_HISTORY_STORAGE_KEY to "ON")))
        assertTrue(toshiakiHistoryDeleteClosesTab(mapOf(TOSHIAKI_HISTORY_DELETE_CLOSES_TAB_STORAGE_KEY to "ON")))
        val entries = toshiakiParityControlEntries().associateBy { it.preferenceKey }
        assertTrue(TOSHIAKI_TAB_CLOSE_DELETES_HISTORY_PREFERENCE_KEY in entries)
        assertTrue(TOSHIAKI_HISTORY_DELETE_CLOSES_TAB_PREFERENCE_KEY in entries)
        assertTrue(TOSHIAKI_TAB_CLOSE_DELETES_HISTORY_PREFERENCE_KEY in TOSHIAKI_PARITY_CONTROL_BOOLEAN_KEYS)
        assertTrue(TOSHIAKI_HISTORY_DELETE_CLOSES_TAB_PREFERENCE_KEY in TOSHIAKI_PARITY_CONTROL_BOOLEAN_KEYS)
    }

    @Test
    fun onlyTheClosedTabsHistoryRowsAndOnlyTheDeletedRowsTabsAreChosen() {
        val rows = toshiakiHistoryRowsForClosedTabs(setOf(url(1), url(3)), listOf(history(1), history(2), history(3)))
        assertEquals(listOf(url(1), url(3)), rows.map { it.canonicalUrl })
        assertEquals(setOf("tab2"), toshiakiTabKeysForDeletedHistory(url(2), listOf(tab(1), tab(2), tab(3))))
        assertEquals(emptySet(), toshiakiTabKeysForDeletedHistory(url(9), listOf(tab(1))))
    }

    @Test
    fun theAppWiresBothSwitchesThroughTheSharedStore() {
        val app = CompatAppSources.text()
        assertTrue("toshiakiTabCloseDeletesHistory(" in app)
        assertTrue("toshiakiHistoryDeleteClosesTab(" in app)
        assertTrue("deleteCompatHistoryRows(" in app)
    }

    @Test
    fun theSearchFieldsHaveAClearButton() {
        val bars = src("ui/toshiaki/ToshiakiTopBars.kt")
        assertTrue("compat-thread-search-clear" in bars && "onQueryChanged(\"\")" in bars)
        assertTrue("compat-catalog-search-clear" in CompatAppSources.text())
        // Phase 14 7-6: the field is a TextFieldState; its clear button empties it and tells the caller.
        assertTrue("searchInputState.replaceText(\"\")" in src("ui/board/thread/ThreadTopLevelComponents.kt"))
        // Already present: ふたちゃ catalog, ふたばー風 catalog and menu search, ふたったー風 catalog and viewer.
        // The ふたちゃ button was found by its analytics name until the events were removed (owner 2026-12-08).
        assertTrue("onSearchQueryChange(\"\")" in src("ui/board/catalog/CatalogChromeComponents.kt"))
        assertTrue("検索ワードを消す" in src("ui/futaber/FutaberOperationMenu.kt"))
        assertTrue("語を消す" in src("ui/ftutter/FtutterCatalog.kt"))
    }
}
