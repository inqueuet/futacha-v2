@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.board.catalog

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass
import com.valoser.futacha.shared.classic.ClassicDroppedCatalogItem
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.diffCompatCatalogGenerations
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.site.boardSiteOf
import com.valoser.futacha.shared.ui.LastingWork
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.rememberLastingWork
import com.valoser.futacha.shared.ui.toshiaki.LocalCompatibilityPalette
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiDroppedCatalogScreen
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPalette
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.util.lruMap
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The sorts that list every thread of the board (a count limit aside). Momentum and そうだね are not known to. */
private val WHOLE_BOARD_MODES = setOf(CatalogMode.Catalog, CatalogMode.New, CatalogMode.Old, CatalogMode.Many, CatalogMode.Few)

/**
 * Whether a thread missing from [page] is not on the board's list at all: read whole, in a sort that lists every thread,
 * and with fewer threads than were asked for ([askedThreads], the settings' `approximateThreadCount`; past it the rest may
 * be there all the same).
 */
internal fun catalogListsWholeBoard(page: CatalogPageContent, mode: CatalogMode, askedThreads: Int): Boolean =
    catalogCameUncut(page) && mode in WHOLE_BOARD_MODES &&
        page.items.size < askedThreads

private fun catalogCameUncut(page: CatalogPageContent): Boolean =
    !page.parseWarning.isTruncated && page.parseWarning.skippedItemCount == 0

/**
 * The threads of [previous] that are proven to have left the list now read as [catalog]. A list cut by the count proves
 * it only in the order of the newest, for a thread newer than its last one: in the others a thread that went past the
 * count looked like an isolated one.
 */
internal suspend fun threadsThatLeft(previous: List<CatalogItem>, catalog: ReadCatalog): LeftThreads = withContext(AppDispatchers.parsing) {
    val listed = catalog.listed
    val whole = catalogListsWholeBoard(catalog.page, catalog.mode, catalog.askedThreads)
    if (!whole && !(catalog.mode == CatalogMode.New && catalogCameUncut(catalog.page))) return@withContext LeftThreads(emptyList(), emptyList())
    // Not cut by the count: a thread older than the last one is told as fallen too.
    val diff = diffCompatCatalogGenerations(listed, previous, if (whole) listed.size + 1 else listed.size, enabled = true)
    LeftThreads(diff.vanishedWithin, if (whole) diff.vanishedBottom else emptyList())
}

/** [within]: left though threads older than them are still listed. [bottom]: the oldest ones, which fall off by themselves. */
internal class LeftThreads(val within: List<CatalogItem>, val bottom: List<CatalogItem>)

/**
 * Records the threads that left the catalogs of ふたばー風 and ふたったー風 where ふたちゃ and としあき(仮) record theirs, so the list
 * of the isolated threads is one list. Only while 「スレ落ち・隔離判定を行う」 is on.
 *
 * Each catalog is compared with the one read before it in the same order and count while the app runs, not with the
 * generations the store keeps: those are of the other modes' counts, and the threads between two counts looked gone.
 * A thread is 隔離 only when the site says that it is still there; one it says nothing of (a busy server, past the time)
 * is not recorded.
 */
internal class LeftThreadsRecorder(private val nowEpochMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    private data class Order(val boardKey: String, val mode: CatalogMode, val askedThreads: Int)
    private class Taken(val items: List<CatalogItem>, val atEpochMillis: Long)

    /** Touched only on the thread the catalogs are shown on. */
    private val taken = lruMap<Order, Taken>(MOST_ORDERS_KEPT)

    /** One catalog after another, in the order they were read: an older one never puts back a thread listed again since. */
    private val recording = WorkQueue("left-threads", MOST_CATALOGS_WAITING)

    /** Called as a catalog came, on the thread that shows it; the rest runs on [work], whatever becomes of the screen. */
    fun onCatalog(work: LastingWork, target: LeftThreadsBoard, catalog: ReadCatalog) {
        val now = nowEpochMillis()
        val before = taken.put(Order(target.boardKey, catalog.mode, catalog.askedThreads), Taken(catalog.listed, now)) ?: return
        val _ = work.launch(start = CoroutineStart.UNDISPATCHED) { // in the order the catalogs came
            recording.run(WorkQueue.CallerCancel.FreeAtOnce) { record(target, before.items, before.atEpochMillis, catalog, now) }.onFailure {
                // The catalog is shown all the same: only this record is missing.
                Logger.w("LeftThreads", "The threads that left the catalog were not recorded (${it::class.simpleName})")
            }
        }
    }

    private suspend fun record(target: LeftThreadsBoard, previous: List<CatalogItem>, previousAt: Long, catalog: ReadCatalog, now: Long) {
        suspend fun on() = target.store.preferences.first()[TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY] == "ON"
        if (!on()) return
        val left = threadsThatLeft(previous, catalog)
        val classes = LinkedHashMap<CatalogItem, ClassicCatalogDroppedClass>()
        withTimeoutOrNull(PROBE_TIME_LIMIT_MILLIS) {
            for (item in left.within.take(MOST_PROBES)) when (target.presenceOf(item)) {
                ThreadPresence.ALIVE -> classes[item] = ClassicCatalogDroppedClass.ISOLATED
                ThreadPresence.GONE -> classes[item] = ClassicCatalogDroppedClass.DELETED
                ThreadPresence.UNKNOWN -> Unit
            }
        }
        left.bottom.forEach { classes[it] = ClassicCatalogDroppedClass.DIE }
        // Turned off while the site was asked: nothing more is recorded.
        if (!on()) return
        target.store.recordDroppedCatalogItems(
            target.boardKey, listedThreadIds = catalog.listed.mapTo(HashSet()) { it.id },
            dropped = classes.map { (item, kind) -> ClassicDroppedCatalogItem(target.boardKey, item, now, previousAt, kind) }
        )
    }

    private suspend fun LeftThreadsBoard.presenceOf(item: CatalogItem): ThreadPresence = try {
        repository.probeThread(item.threadUrl)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (@Suppress("TooGenericExceptionCaught") _: Exception) { // a probe that failed says nothing of the thread
        ThreadPresence.UNKNOWN
    }

    companion object {
        private const val MOST_ORDERS_KEPT = 4
        private const val MOST_CATALOGS_WAITING = 8
        private const val MOST_PROBES = 64
        private const val PROBE_TIME_LIMIT_MILLIS = 5_000L

        /** As long as the app: the catalog read before is remembered while threads are read in between. */
        val shared: LeftThreadsRecorder by lazy { LeftThreadsRecorder() }
    }
}

/** A board whose threads that left are recorded, and the site to ask about them. */
internal class LeftThreadsBoard(val store: ClassicStore, val repository: BoardRepository, val boardKey: String, val boardName: String)

/** One read of a catalog: [page] as the site sent it, [listed] with the threads the screen added to it. */
internal class ReadCatalog(val mode: CatalogMode, val askedThreads: Int, val page: CatalogPageContent, val listed: List<CatalogItem> = page.items)

/** The board for [LeftThreadsRecorder], or null where no thread is isolated (another site, the practice board) or nothing is stored. */
internal fun leftThreadsBoardOf(board: BoardSummary, store: ClassicStore?, repository: BoardRepository): LeftThreadsBoard? {
    if (store == null || boardSiteOf(board.url) != BoardSite.FUTABA) return null
    return LeftThreadsBoard(store, repository, futaberNgScopeKey(board) ?: return null, board.name)
}

/** The isolated threads of [target], recorded in any mode: the list ふたちゃ opens with 「隔離」, in the caller's [palette]. */
@Composable
internal fun IsolatedThreadsDialog(
    target: LeftThreadsBoard, palette: ToshiakiPalette, onOpenThread: (CatalogItem) -> Unit, onNotice: (String) -> Unit, onDismiss: () -> Unit,
) {
    val lastingWork = rememberLastingWork()
    val preferences by remember(target.store) { target.store.preferences }.collectAsStateWithLifecycle(null)
    val tracking = preferences?.get(TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY) == "ON"
    val latestNotice by rememberUpdatedState(onNotice)
    val entries by produceState(emptyList<ClassicDroppedCatalogItem>(), target) {
        try {
            value = target.store.loadDroppedCatalogItems(target.boardKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) { // told; the screen stays
            latestNotice("隔離されたスレを読み込めませんでした")
        }
    }
    val turnOn: () -> Unit = {
        val _ = lastingWork.launch {
            try {
                target.store.savePreference(TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY, "ON")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") _: Throwable) { // told; the button stays
                onNotice("設定を保存できませんでした")
            }
        }
    }
    FutachaAppLockAwareWindow {
        Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            CompositionLocalProvider(LocalCompatibilityPalette provides palette) {
                ToshiakiDroppedCatalogScreen(
                    target.boardName, entries, onBack = onDismiss, onOpenThread = { onDismiss(); onOpenThread(it) },
                    onDeleteDieEntries = {}, // not offered from the list of the isolated ones
                    isolatedOnly = true, onEnableTracking = turnOn.takeIf { preferences != null && !tracking }
                )
            }
        }
    }
}

/** What opens [IsolatedThreadsDialog] in the menus of ふたばー風 and ふたったー風. */
internal const val ISOLATED_THREADS_LABEL = "隔離されたスレ"
