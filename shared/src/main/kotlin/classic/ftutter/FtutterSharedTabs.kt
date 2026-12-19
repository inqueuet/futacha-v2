package com.valoser.futacha.shared.classic.ftutter

import com.valoser.futacha.shared.classic.CLASSIC_SHARED_TAB_LIMIT_KEY
import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.classic.CLASSIC_TAB_VIEW_SHOWN_ONLY
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.classicRaisedTabLimit
import com.valoser.futacha.shared.classic.classicSharedTabLimit
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.classic.futaber.FutaberSharedTabsPlan
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey
import com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import com.valoser.futacha.shared.classic.futaber.futaberSharedTabsPlan
import com.valoser.futacha.shared.classic.futaber.futaberTabsFromStore
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlinx.coroutines.flow.first

/**
 * The migration stage's work: this mode's old tab rows not taken in yet go to the shared tabs ([ftutterAddLegacyTabs]),
 * and the record of what was taken in grows. Threads with no shared place stay in the rows (and in the bar).
 */
internal suspend fun migrateFtutterLegacyTabs(
    store: ClassicStore,
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    nowEpochMillis: Long
): FtutterLegacyTabsResult {
    val rows = listOf(FtutterKeys.TABS, FtutterKeys.PROTECTED, FtutterKeys.HISTORY_LIMIT)
        .mapNotNull { key -> store.loadPreference(key)?.let { key to it } }.toMap()
    val shared = store.loadSharedData()
    val consumed = ftutterConsumedTabs(shared)
    val fresh = parseFtutterTabs(rows).urls.filter { it !in consumed }
    if (fresh.isEmpty()) return FtutterLegacyTabsResult(emptyList(), 0, null)
    val result = ftutterAddLegacyTabs(
        store, boards, history, fresh, parseFtutterProtected(rows), nowEpochMillis,
        rows[FtutterKeys.HISTORY_LIMIT]?.let { ftutterHistoryLimit(rows) }
    )
    if (result.added.isEmpty() && result.unstarred == 0) return result
    val previousUnstarred = shared[FTUTTER_TABS_UNSTARRED_KEY]?.toIntOrNull() ?: 0
    store.saveSharedData(buildMap {
        put(FTUTTER_TABS_CONSUMED_KEY, encodeFtutterList((consumed + result.added).toList()))
        if (result.unstarred > 0) put(FTUTTER_TABS_UNSTARRED_KEY, (previousUnstarred + result.unstarred).toString())
    })
    return result
}

internal const val FTUTTER_TABS_CONSUMED_KEY = "shared.tabs-ftutter-v1.consumed"

internal const val FTUTTER_TABS_UNSTARRED_KEY = "shared.tabs-ftutter-v1.unstarred"

/** The URLs the migration already took in ([FTUTTER_TABS_CONSUMED_KEY]). */
internal fun ftutterConsumedTabs(sharedData: Map<String, String>): Set<String> =
    decodeFtutterList(sharedData[FTUTTER_TABS_CONSUMED_KEY]).orEmpty().toHashSet()

/** What [ftutterAddLegacyTabs] did. */
internal data class FtutterLegacyTabsResult(val added: List<String>, val unstarred: Int, val raisedLimitTo: Int?)

/**
 * Takes [urls] (this mode's old tab rows, or a backup's) into the shared tabs in one pass (plan 1-7): the shared tab limit
 * is raised once to hold them, the official boards are added, the tabs are added (an existing tab keeps its ★ and place),
 * the protected ones get the ★ up to the cap (the rest stay without it and are counted), and this mode's order keeps its
 * marks with the new ones appended in [urls]' order. A thread with no shared place is left out. Running it twice adds
 * nothing more.
 */
internal suspend fun ftutterAddLegacyTabs(
    store: ClassicStore,
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    urls: List<String>,
    protected: Set<String>,
    nowEpochMillis: Long,
    savedHistoryLimit: Int? = null
): FtutterLegacyTabsResult {
    val plan = ftutterSharedTabsPlan(urls, boards, history, nowEpochMillis)
    if (plan.tabs.isEmpty()) return FtutterLegacyTabsResult(emptyList(), 0, null)
    val before = store.tabs.first()
    val beforeByKey = before.associateBy { it.key }
    val toStar = plan.tabs.filter { it.canonicalUrl in protected && beforeByKey[it.key]?.favorite != true }
    val futaberRows = futaberTabsFromStore(store.loadPreference(FutaberPreferenceKeys.TABS), boards).size
    val union = (beforeByKey.keys + plan.tabs.map { it.key }).size + futaberRows
    val starsAfter = before.count { it.favorite } + toStar.size
    val current = classicSharedTabLimit(store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY)?.let { mapOf(CLASSIC_SHARED_TAB_LIMIT_KEY to it) }.orEmpty())
    val target = classicRaisedTabLimit(current, union, starsAfter, savedHistoryLimit ?: 0)
    val raised = target.takeIf { it > current }
    if (raised != null) store.savePreference(CLASSIC_SHARED_TAB_LIMIT_KEY, raised.toString())
    val boardKeys = plan.tabs.mapTo(HashSet()) { it.boardKey }
    val stored = store.boards.first().mapTo(HashSet()) { it.key }
    val missing = boards.filter { futaberNgScopeKey(it) != null && futaberCompatBoardKey(it) in boardKeys && futaberCompatBoardKey(it) !in stored }
    if (missing.isNotEmpty()) store.importModernBoards(missing)
    store.addTabsIfAbsent(plan.tabs)
    var stars = store.tabs.first().count { it.favorite }
    val cap = ftutterStarCap(target)
    var unstarred = 0
    toStar.forEach { tab ->
        if (stars >= cap) unstarred++
        else when (store.updateTabIfPresent(tab.key) { it.takeIf { !it.favorite }?.copy(favorite = true) }) {
            TabUpdate.Written -> stars++
            // Starred already (counted in stars), or closed meanwhile.
            TabUpdate.Unchanged, TabUpdate.Gone -> Unit
        }
    }
    val present = store.tabs.first().mapTo(HashSet()) { it.key }
    val views = store.loadTabViews(FTUTTER_TAB_PROFILE).sortedBy { it.ordinal }
    val have = views.mapTo(HashSet()) { it.tabKey }
    // A tab that was shared before this is another mode's too: the mark only holds its place here (audit round 6, as L2).
    val appended = plan.views.sortedBy { it.ordinal }.filter { it.tabKey !in have && it.tabKey in present }
        .map { view -> if (view.tabKey in beforeByKey) view.copy(addedAtEpochMillis = CLASSIC_TAB_VIEW_SHOWN_ONLY) else view }
    if (appended.isNotEmpty()) {
        store.replaceTabViews(FTUTTER_TAB_PROFILE, (views + appended).mapIndexed { index, view -> view.copy(ordinal = index) })
    }
    return FtutterLegacyTabsResult(plan.tabs.filter { it.key in present }.map { it.canonicalUrl }, unstarred, raised)
}

/** D-B5: the name this mode's marks go under on the shared tabs (`compat_tab_view.profile`). */
internal const val FTUTTER_TAB_PROFILE = "ftutter"

/**
 * This mode's tab strip (thread URLs, in order) as shared tabs, by the same rules as the futaber mode's. A URL whose board
 * is not registered, or not an official one, stays only in this mode. Protection stays with this mode (it is not a star).
 */
internal fun ftutterSharedTabsPlan(
    urls: List<String>,
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    nowEpochMillis: Long
): FutaberSharedTabsPlan {
    val keys = urls.mapNotNull { url ->
        val board = ftutterBoardForUrl(boards, url) ?: return@mapNotNull null
        val threadId = ftutterThreadIdFromUrl(url) ?: return@mapNotNull null
        FutaberTabKey(board.id, threadId)
    }
    return futaberSharedTabsPlan(keys, boards, history, nowEpochMillis, FTUTTER_TAB_PROFILE)
}

/*
 * Plan B7a (docs/shared-history-tabs-plan-2026-11-09.md §1-2, 1-7): this mode's tab bar is a view of the shared tabs.
 * The tabs, their order (`compat_tab_view` profile "ftutter") and the protection (= the shared ★) live in the shared
 * store; the old rows `compat.ftutter.tabs` / `protected` keep the threads that have no shared place
 * (a board that is not an official one) and, until the migration stage `tabs-ftutter-v1` took them in, the old tabs.
 */

/** The ★ cap (plan 1-3): the shared tab limit less 10. */
internal fun ftutterStarCap(limit: Int): Int = (limit - 10).coerceAtLeast(0)
