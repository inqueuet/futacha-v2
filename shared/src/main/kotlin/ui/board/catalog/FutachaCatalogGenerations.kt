@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.board.catalog

import com.valoser.futacha.shared.classic.CatalogDroppedTracking
import com.valoser.futacha.shared.classic.CatalogSaveAfterRead
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.buildCompatCatalogReplyDeltas
import com.valoser.futacha.shared.classic.diffCompatCatalogGenerations
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.withContext

/** How ふたちゃ tracks the threads that left the list: up to [requestedCount] threads, those gone found by [probeGone]. */
internal class FutachaDroppedTracking(
    val requestedCount: Int,
    val probeGone: suspend (vanished: List<CatalogItem>) -> Set<String>,
)

/** What [saveFutachaCatalogGeneration] did. */
internal sealed interface FutachaCatalogGeneration {
    /** Kept as the newest generation, at the [revision] the store gave. */
    data class Saved(val revision: Long) : FutachaCatalogGeneration

    /** The list is the stored one: nothing written. */
    data object Same : FutachaCatalogGeneration

    /** Other catalogs were saved each time this one was about to be (another screen keeps saving): the store keeps theirs. */
    data object Superseded : FutachaCatalogGeneration
}

/**
 * Keeps an accepted catalog ([items]) as the newest generation of the board and sort. The reply marks ([onReplyDeltas])
 * and the threads that left are computed against the generation stored now, off the main thread, and the save lands only
 * on that generation (the store refuses it when another was saved meanwhile; it is then read and computed again). The
 * store gives the revision, after the stored one: [nowEpochMillis] only dates it.
 *
 * Before 2026-12-15 the revision was the device time, and a catalog dated before the stored one was refused without
 * anyone reading the answer: with the clock set back the history and the marks stayed old until the clock caught up. The
 * marks and the list's differences were also computed on the main thread (thousands of items, several generations).
 *
 * The list is marked as taken before this ends, so it is not cut by leaving the catalog (the list was then in no history).
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun saveFutachaCatalogGeneration(
    store: ClassicStore,
    boardKey: String,
    sort: ClassicCatalogSort,
    items: List<CatalogItem>,
    nowEpochMillis: Long,
    tracking: FutachaDroppedTracking?,
    onReplyDeltas: (Map<String, Int>) -> Unit,
): FutachaCatalogGeneration {
    var probedGone: Set<String>? = null
    repeat(FUTACHA_CATALOG_SAVE_ATTEMPTS) {
        val stored = store.loadCatalogSnapshot(boardKey, sort)
        val read = withContext(AppDispatchers.parsing) {
            val vanished = if (tracking != null && stored != null) {
                diffCompatCatalogGenerations(items, stored.items, tracking.requestedCount, true).vanishedWithin
            } else emptyList()
            Triple(buildCompatCatalogReplyDeltas(items, stored?.items.orEmpty()), stored?.items == items, vanished)
        }
        val (deltas, same, vanished) = read
        onReplyDeltas(deltas)
        if (same) return FutachaCatalogGeneration.Same
        // Probed once (up to 5 s): a later try keeps what was found; a thread that left only since is not taken as gone.
        val gone = if (tracking != null && stored != null) probedGone ?: tracking.probeGone(vanished).also { probedGone = it } else emptySet()
        val dropped = if (tracking != null) CatalogDroppedTracking.On(tracking.requestedCount, gone) else CatalogDroppedTracking.Off
        val snapshot = ClassicCatalogSnapshot(boardKey, sort, nowEpochMillis, nowEpochMillis, items)
        when (val saved = store.saveCatalogSnapshotAfter(stored?.revision, snapshot, dropped)) {
            is CatalogSaveAfterRead.Saved -> return FutachaCatalogGeneration.Saved(saved.revision)
            // Another catalog was saved meanwhile: read it and compute again.
            is CatalogSaveAfterRead.Changed -> Unit
        }
    }
    return FutachaCatalogGeneration.Superseded
}

private const val FUTACHA_CATALOG_SAVE_ATTEMPTS = 3
