package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.coroutines.flow.first
import kotlin.test.assertEquals
import com.valoser.futacha.shared.site.compatTabKey

/** Exercise the same store/synchronization boundary used when switching mobile modes. */
internal suspend fun verifyLargeBoardRoundTrip(
    store: ClassicStore,
    bootstrap: Boolean,
    reopen: suspend () -> ClassicStore
) {
    val modern = (0..200).map { index ->
        BoardSummary("modern-$index", "板$index", "分類", "https://may.2chan.net/board$index/", "説明", index % 7 == 0)
    }
    if (bootstrap) {
        store.bootstrapBoardsIfNeeded(modern)
        store.importModernBoards(modern)
    } else store.upsertBoards(modernBoardsToCompatibility(modern))
    assertEquals(201, store.boards.first().size)
    assertEquals(modern, synchronizeModernBoardsFromCompatibility(modern, store.boards.first(), store.holdsBundledTutorialBoard))
    // The settings backup holds every board (D-B1: it refused more than 100, so with 101 boards none could be saved).
    val backup = store.exportSettingsBackup()
    assertEquals(201, decodeCompatSettingsBackup(backup).boards.size)

    val last = store.boards.first().last()
    val thread = "${last.canonicalUrl}res/123456.htm"
    val tab = ClassicTab(compatTabKey(thread), thread, thread, last.key, last.name, "123456", "末尾の板のスレ",
        insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1)
    store.openTab(tab)
    store.upsertHistory(ClassicHistoryEntry(thread, thread, last.key, last.name, "123456", "履歴", contentUpdatedAtEpochMillis = 1))
    val preference = classicCatalogExtraModePreferenceKey(last.key)
    store.savePreference(preference, "WATCH")
    val restarted = reopen()
    assertEquals(modern, synchronizeModernBoardsFromCompatibility(modern, restarted.boards.first(), restarted.holdsBundledTutorialBoard))
    assertEquals(tab.key, restarted.tabs.first().single().key)
    assertEquals(thread, restarted.history.first().single().canonicalUrl)
    assertEquals("WATCH", restarted.preferences.first()[preference])

    restarted.deleteBoard(restarted.boards.first().first().key)
    assertEquals(modern.drop(1), synchronizeModernBoardsFromCompatibility(modern, restarted.boards.first(), restarted.holdsBundledTutorialBoard))
    // Restoring that backup brings the deleted board back, with the 200 others.
    assertEquals(201, restarted.importSettingsBackup(backup).boardsImported)
    assertEquals(201, restarted.boards.first().size)
}
