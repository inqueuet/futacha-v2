package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.CatalogSnapshotSave
import com.valoser.futacha.shared.classic.CatalogDroppedTracking
import com.valoser.futacha.shared.classic.probeVanishedThreadsGone
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.classicCatalogExtraModePreferenceKey
import com.valoser.futacha.shared.classic.diffCompatCatalogGenerations
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.normalizeWatchWords
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.board.catalog.loadCatalogItemsForMode
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.withContext

/*
 * The catalog orders "そ順" and "監視" in としあき(仮) (feature-parity batch 5). ClassicCatalogSort is not extended: a new
 * value in the stored catalog preference would make older versions unable to read a backup. A board's extra order is
 * kept apart, in "compat.catalog.extraMode.<boardKey>" ("SO" / "WATCH"); without it the board uses its own order as
 * before, and choosing one of the six orders removes it. Snapshots and the fetch-count key stay those of the board's
 * own order (ClassicCatalogSnapshot.sort is the enum): a list of an extra order is shown for the session only and is
 * never saved as, nor compared with, the board's snapshot ([commitCompatCatalogRefresh]).
 */

internal enum class ToshiakiCatalogExtraMode(val storedValue: String, val label: String) {
    SO("SO", "そ順"),
    WATCH("WATCH", "監視")
}

internal fun toshiakiCatalogExtraModeKey(boardKey: String): String = classicCatalogExtraModePreferenceKey(boardKey)

/**
 * One of the six orders chosen for [boardKey] outside the catalog's dialog (the AI's SetCatalogMode). It is saved as the
 * board's own order and, as the dialog does, the board's extra order is removed: the screen shows an extra order first,
 * so a kept "そ順"/"監視" would hide the new order.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun saveCompatCatalogSortChoice(store: ClassicStore, boardKey: String, sort: ClassicCatalogSort) {
    val current = store.loadCatalogPreference(boardKey)
    store.saveCatalogPreference(current.copy(sort = sort))
    store.savePreferences(mapOf(toshiakiCatalogExtraModeKey(boardKey) to null))
}

/** The board's extra order, or null (the board's own order) for a missing or unknown value. */
internal fun toshiakiCatalogExtraMode(preferences: Map<String, String>, boardKey: String): ToshiakiCatalogExtraMode? {
    val stored = preferences[toshiakiCatalogExtraModeKey(boardKey)] ?: return null
    return ToshiakiCatalogExtraMode.entries.firstOrNull { it.storedValue == stored }
}

/**
 * The words of "監視": the board's patrol (巡回) keywords, then its catalog extraction words (監視ワード of the
 * catalog menu), each once.
 */
internal fun toshiakiCatalogWatchModeWords(
    patrolWords: List<String>,
    boardCatalogRules: List<ClassicNgRule>
): List<String> = (patrolWords + boardCatalogRules.filter { it.kind == ClassicNgKind.CATALOG_EXTRACT }.map { it.normalizedValue })
    .map(String::trim)
    .filter(String::isNotEmpty)
    .distinct()

/** The catalog mode an extra order fetches, or null for "監視" (several catalogs, see [fetchCompatCatalogItems]). */
internal fun ToshiakiCatalogExtraMode.fetchMode(): CatalogMode? = when (this) {
    ToshiakiCatalogExtraMode.SO -> CatalogMode.So
    ToshiakiCatalogExtraMode.WATCH -> null
}

/**
 * The catalog of [boardUrl] in [baseMode], or in the board's [extraMode]. "監視" reads the shared watch-source
 * catalogs (as ふたちゃ's 監視 does) and keeps the threads whose titles contain [watchWords], best matches first;
 * without words it is empty, as in ふたちゃ.
 */
internal suspend fun fetchCompatCatalogItems(
    repository: BoardRepository,
    boardUrl: String,
    baseMode: CatalogMode,
    extraMode: ToshiakiCatalogExtraMode?,
    settings: CatalogFetchSettings,
    watchWords: () -> List<String>
): List<CatalogItem> = when (extraMode) {
    null -> repository.getCatalogWithSettings(board = boardUrl, mode = baseMode, settings = settings)
    ToshiakiCatalogExtraMode.SO -> repository.getCatalogWithSettings(board = boardUrl, mode = CatalogMode.So, settings = settings)
    ToshiakiCatalogExtraMode.WATCH -> {
        // The words come from the screen's state, so they are read here; merging the catalogs, matching the words
        // and ordering the threads run away from the caller (the screen's thread), with the same result (L43).
        val words = watchWords()
        withContext(AppDispatchers.parsing) {
            if (normalizeWatchWords(words).isEmpty()) {
                emptyList()
            } else {
                val page = loadCatalogItemsForMode(boardUrl, CatalogMode.WatchWords, words) { url, mode ->
                    repository.getCatalogPageWithSettings(url, mode, settings)
                }
                CatalogMode.WatchWords.applyClientTransform(page.items, words)
            }
        }
    }
}

/**
 * The list a refresh counts the new replies ("+N") against. The board's own order compares with its saved snapshot, as
 * before. A list of an extra order is never saved, so it compares with the list of the same extra order shown before it
 * in this session, or else with the board's snapshot (only the threads in both are counted; nothing is written).
 */
internal fun toshiakiCatalogReplyDeltaBaseline(
    fetchedExtraMode: ToshiakiCatalogExtraMode?,
    shownExtraMode: ToshiakiCatalogExtraMode?,
    shownItems: List<CatalogItem>,
    boardSnapshotItems: List<CatalogItem>
): List<CatalogItem> =
    if (fetchedExtraMode != null && fetchedExtraMode == shownExtraMode && shownItems.isNotEmpty()) shownItems
    else boardSnapshotItems

/** What became of the board's stored catalog after a refresh. */
internal enum class CatalogRefreshCommit {
    SAVED,

    /** A newer one is stored. */
    STALE,

    /** Could not be written; the one before stands, with the size it was fetched with. */
    FAILED,

    /** An extra order's list, which is never the board's. */
    NOT_THE_BOARDS,
}

/**
 * Saves the result of a refresh as the board's snapshot of its own order ([snapshot].sort), after asking which of the
 * threads that left [previousSnapshot] are still alive. A list of an extra order ([extraMode], "そ順"/"監視") is not the
 * board's order: it is neither saved over the snapshot nor compared with it, so "監視" does not make every thread
 * without a watched word "dropped" and does not probe them. Returns what became of the board's snapshot.
 */
internal suspend fun commitCompatCatalogRefresh(
    store: ClassicStore,
    snapshot: ClassicCatalogSnapshot,
    extraMode: ToshiakiCatalogExtraMode?,
    previousSnapshot: ClassicCatalogSnapshot?,
    trackDropped: Boolean,
    requestedThreadCount: Int,
    probeMaxItems: Int,
    probeTimeoutMillis: Long,
    probe: suspend (CatalogItem) -> ThreadPresence
): CatalogRefreshCommit {
    if (extraMode != null) return CatalogRefreshCommit.NOT_THE_BOARDS
    val probedGoneThreadIds = previousSnapshot?.takeIf { trackDropped }?.let { previous ->
        val vanished = withContext(AppDispatchers.parsing) {
            diffCompatCatalogGenerations(
                current = snapshot.items,
                previous = previous.items,
                requestedThreadCount = requestedThreadCount,
                enabled = true
            ).vanishedWithin
        }
        probeVanishedThreadsGone(vanished, probeMaxItems, probeTimeoutMillis, probe)
    }.orEmpty()
    return runSuspendCatchingPreservingCancellation {
        when (store.saveCatalogSnapshot(
            snapshot,
            dropped = if (trackDropped) CatalogDroppedTracking.On(requestedThreadCount, probedGoneThreadIds) else CatalogDroppedTracking.Off,
        )) {
            CatalogSnapshotSave.Saved -> CatalogRefreshCommit.SAVED
            is CatalogSnapshotSave.Stale -> CatalogRefreshCommit.STALE
        }
    }.getOrElse { failure ->
        com.valoser.futacha.shared.util.Logger.e("ToshiakiCatalog", "The catalog was not saved", failure)
        CatalogRefreshCommit.FAILED
    }
}

/** Why "前の状態に戻す" does nothing in [extraMode], or null when it can go back (re-audit L14). */
internal fun toshiakiCatalogRollbackRefusal(extraMode: ToshiakiCatalogExtraMode?): String? =
    if (extraMode == null) null else "「${extraMode.label}」の一覧は前の状態に戻せません"
