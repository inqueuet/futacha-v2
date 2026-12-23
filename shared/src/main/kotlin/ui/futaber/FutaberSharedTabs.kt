package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.ClassicSharedTabView
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.mode.ExperienceProfile
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import com.valoser.futacha.shared.classic.futaber.futaberTabsFromStore
import com.valoser.futacha.shared.classic.futaber.FUTABER_TAB_PROFILE
import com.valoser.futacha.shared.classic.futaber.futaberSharedTabsPlan
import com.valoser.futacha.shared.classic.futaber.futaberCompatTabKey
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey

/** The shared tab keys with a ★ among [tabs]: ふたばー風's bulk close keeps them as well as its own favourites (plan B5, Q7). */
internal fun futaberStarredTabKeys(tabs: List<ClassicTab>): Set<String> = tabs.filter { it.favorite }.mapTo(HashSet()) { it.key }

/*
 * Plan B8a (docs/shared-history-tabs-plan-2026-11-09.md §1-2, 1-7, Q1, Q3b): this mode's tab strip is a view of the
 * shared tabs. The tabs and this mode's order (`compat_tab_view` profile "futaber") live in the shared store; the old row
 * `compat.futaber.tabs` is only read for the threads with no shared place (a board that is not an official one) and, until
 * the migration stage `tabs-futaber-v1` took them in, the old tabs. Since B8b the reconcile does not read the row: writing
 * it closes nothing, and a shared tab's key leaves the row when this mode opens or closes that tab.
 */

/** Q3b: told only when the ★ and the open tabs alone fill the shared limit, so the tab added was trimmed at once. */
internal const val FUTABER_TAB_TRIMMED_NOTICE = "タブの上限を超えたため、このタブはふたばー風にだけ表示します"

/** What the stores say this mode's strip holds. */
internal data class FutaberTabSnapshot(
    /** The strip, in order: this mode's marks, then the shared tabs without its mark (oldest first), then the old row. */
    val keys: List<FutaberTabKey>,
    /** The shared tab behind each key that has one (its title and count when the history has no row, audit F1). */
    val shared: Map<FutaberTabKey, ClassicTab>
)

/** The registered official board a shared tab's board key names, by [futaberCompatBoardKey]. */
private fun futaberOfficialBoardsByKey(boards: List<BoardSummary>): Map<String, BoardSummary> =
    boards.filter { futaberNgScopeKey(it) != null }.associateBy { futaberCompatBoardKey(it) }

internal fun futaberTabSnapshot(
    sharedTabs: List<ClassicTab>,
    views: List<ClassicSharedTabView>,
    rowKeys: List<FutaberTabKey>,
    /** The migration's record; null until it was read, when only the rows that can have no shared tab are shown (audit L7). */
    consumed: Set<String>?,
    boards: List<BoardSummary>
): FutaberTabSnapshot {
    val boardsByKey = futaberOfficialBoardsByKey(boards)
    val byId = boards.associateBy { it.id }
    val byTabKey = sharedTabs.associateBy { it.key }
    fun keyOf(tab: ClassicTab): FutaberTabKey? {
        val board = boardsByKey[tab.boardKey] ?: return null
        return tab.threadNo.takeIf { it.isNotBlank() }?.let { FutaberTabKey(board.id, it) }
    }
    val shared = LinkedHashMap<FutaberTabKey, ClassicTab>()
    val own = views.filter { it.profile == FUTABER_TAB_PROFILE }.sortedBy { it.ordinal }
    val ownKeys = own.mapTo(HashSet()) { it.tabKey }
    own.mapNotNull { byTabKey[it.tabKey] }.forEach { tab -> keyOf(tab)?.let { val _ = shared.getOrPut(it) { tab } } }
    sharedTabs.filter { it.key !in ownKeys }.sortedBy { it.insertedAtEpochMillis }
        .forEach { tab -> keyOf(tab)?.let { val _ = shared.getOrPut(it) { tab } } }
    val sharedCompatKeys = byTabKey.keys
    val legacy = rowKeys.filter { key ->
        if (key in shared) return@filter false
        val board = byId[key.boardId] ?: return@filter false
        if (futaberNgScopeKey(board) == null) return@filter true
        if (consumed == null) return@filter false
        val compatKey = futaberCompatTabKey(board, key.threadId)
        compatKey !in sharedCompatKeys && compatKey !in consumed
    }
    return FutaberTabSnapshot((shared.keys + legacy).distinct(), shared)
}

/** How the strip's changes reach the stores. */
internal interface FutaberTabWriter {
    /** Makes the strip [next] from [current]: the tabs gone are closed, the tabs new are added at the end. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun apply(current: List<FutaberTabKey>, next: List<FutaberTabKey>)
    /** Brings back the newest closed tab this mode may bring back, or null (none, or the write was not taken and said so). */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun restore(): FutaberTabKey?
    /** How many closes [restore] can still bring back. */
    suspend fun restorableCount(): Int
}

/** [FutaberTabWriter] on the shared store; without one (previews) every tab stays in the old row. */
internal class FutaberStoreTabWriter(
    private val store: ClassicStore?,
    private val boards: () -> List<BoardSummary>,
    private val history: () -> List<ThreadHistoryEntry>,
    /**
     * Edits the old row (as keys) as one change; true once the row holds it (also when it already did). A write not taken
     * is told there. What this writer remembers is set only after a true answer.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen private val editRow: suspend ((List<FutaberTabKey>) -> List<FutaberTabKey>) -> Boolean,
    private val notice: (String) -> Unit,
    private val now: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() }
) : FutaberTabWriter {
    private val profile = FUTABER_TAB_PROFILE

    private fun compatKeyOf(key: FutaberTabKey): String? =
        boards().firstOrNull { it.id == key.boardId }?.takeIf { futaberNgScopeKey(it) != null }?.let { futaberCompatTabKey(it, key.threadId) }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    override suspend fun apply(current: List<FutaberTabKey>, next: List<FutaberTabKey>) {
        val removed = current.filter { it !in next }
        if (removed.isNotEmpty()) close(removed, current)
        next.filter { it !in current }.forEach { open(it) }
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun close(keys: List<FutaberTabKey>, strip: List<FutaberTabKey>) {
        val store = store
        val present = store?.tabs?.first()?.mapTo(HashSet()) { it.key }.orEmpty()
        val shared = keys.mapNotNull { key -> compatKeyOf(key)?.takeIf { it in present }?.let { key to it } }
        val sharedKeys = shared.mapTo(HashSet()) { it.first }
        // A shared tab's key leaves the old row first if it is there (a thread added while it had no shared place): left
        // there, the tab came back from it once the shared one was closed (plan B8b: nothing else edits the row any more).
        // When the row does not take the change (told there) nothing is closed.
        if (sharedKeys.isNotEmpty() && !editRow { row -> if (row.none { it in sharedKeys }) row else row.filter { it !in sharedKeys } }) return
        if (store != null && shared.isNotEmpty()) {
            store.closeTabs(shared.mapTo(HashSet()) { it.second }, now(), closedBy = ExperienceProfile.FUTABER.persistedValue)
        }
        val rest = keys.filter { it !in sharedKeys }.toSet()
        if (rest.isEmpty()) return
        val stamp = now()
        // Not written: the tabs are still open, so there is nothing to bring back.
        if (!editRow { row -> row.filter { it !in rest } }) return
        rest.forEach { key -> legacyClosed.addLast(FutaberLegacyClosed(key, strip.indexOf(key).coerceAtLeast(0), stamp)) }
        while (legacyClosed.size > FUTABER_MAX_CLOSED_TABS) legacyClosed.removeFirst()
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun open(key: FutaberTabKey) {
        val store = store
        val boards = boards()
        val tab = store?.let { futaberSharedTabsPlan(listOf(key), boards, history(), now()).tabs.firstOrNull() }
        if (store == null || tab == null) {
            val _ = editRow { row -> if (key in row) row else row + key }
            return
        }
        if (store.boards.first().none { it.key == tab.boardKey }) {
            store.importModernBoards(boards.filter { futaberNgScopeKey(it) != null && futaberCompatBoardKey(it) == tab.boardKey })
        }
        if (!store.openSharedTab(tab, profile = profile)) {
            val _ = editRow { row -> if (key in row) row else row + key }
            notice(FUTABER_TAB_TRIMMED_NOTICE)
            return
        }
        // The thread has a shared place now: a row entry from a time it had none is not a second copy (plan B8b).
        val _ = editRow { row -> if (key in row) row.filter { it != key } else row }
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    override suspend fun restore(): FutaberTabKey? {
        // The newest of the two records, by when each still there was closed: one brought back no longer counts.
        val legacySince = legacyClosed.lastOrNull()?.closedAt ?: Long.MIN_VALUE
        val tab = store?.popClosedTabBatch(profile, now(), closedSinceEpochMillis = legacySince)?.tabs?.firstOrNull()?.tab
        val key = tab?.let { restored -> futaberOfficialBoardsByKey(boards())[restored.boardKey]?.let { FutaberTabKey(it.id, restored.threadNo) } }
        return key ?: restoreLegacy()
    }

    override suspend fun restorableCount(): Int = (store?.countClosedTabBatches(profile, now()) ?: 0) + legacyClosed.size

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun restoreLegacy(): FutaberTabKey? {
        val closed = legacyClosed.lastOrNull() ?: return null
        val back = editRow { row -> if (closed.key in row) row else row.toMutableList().apply { add(minOf(closed.index, size), closed.key) } }
        // Forgotten only once the row holds it: before, a failed write lost the tab from both.
        if (!back) return null
        val _ = legacyClosed.remove(closed)
        return closed.key
    }

    /** Closed threads with no shared tab: memory only, this run (they have no shared record). */
    private val legacyClosed = ArrayDeque<FutaberLegacyClosed>()
}

private data class FutaberLegacyClosed(val key: FutaberTabKey, val index: Int, val closedAt: Long)

/** The strip as the stores hold it now (read inside the screen's tab write lock, so a change applies to the latest strip). */
internal suspend fun futaberStoreTabSnapshot(store: ClassicStore, boards: List<BoardSummary>, consumed: Set<String>?): FutaberTabSnapshot =
    futaberTabSnapshot(
        store.tabs.first(), store.loadTabViews(FUTABER_TAB_PROFILE),
        futaberTabsFromStore(store.loadPreference(FutaberPreferenceKeys.TABS), boards), consumed, boards
    )
