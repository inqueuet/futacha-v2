package com.valoser.futacha.shared.classic.futaber

import com.valoser.futacha.shared.classic.CLASSIC_SHARED_TAB_LIMIT_KEY
import com.valoser.futacha.shared.classic.CLASSIC_UNTITLED_TAB_TITLE
import com.valoser.futacha.shared.classic.ClassicSharedTabView
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.classicRaisedTabLimit
import com.valoser.futacha.shared.classic.classicSharedTabLimit
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.serializer

/** Migration stage id and its record of the shared tab keys already taken in. */
internal const val FUTABER_TABS_STAGE_ID = "tabs-futaber-v1"

/**
 * The migration stage's work: this mode's old row's tabs not taken in yet go to the shared tabs with this mode's marks in
 * the row's order (an existing tab keeps its ★ and place), the shared tab limit is raised once to hold them (plan 1-7),
 * and the record of what was taken in grows. Threads with no shared place stay in the row (and in the strip). Returns the
 * keys taken in.
 */
internal suspend fun migrateFutaberLegacyTabs(
    store: ClassicStore,
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    nowEpochMillis: Long
): List<String> {
    val rowKeys = futaberTabsFromStore(store.loadPreference(FutaberPreferenceKeys.TABS), boards)
    val shared = store.loadSharedData()
    val consumed = futaberConsumedTabs(shared)
    val plan = futaberSharedTabsPlan(rowKeys, boards, history, nowEpochMillis)
    val fresh = plan.tabs.filter { it.key !in consumed }
    if (fresh.isEmpty()) return emptyList()
    val before = store.tabs.first()
    val union = (before.map { it.key } + fresh.map { it.key }).toHashSet().size
    val stars = before.count { it.favorite }
    val current = classicSharedTabLimit(store.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY)?.let { mapOf(CLASSIC_SHARED_TAB_LIMIT_KEY to it) }.orEmpty())
    val target = classicRaisedTabLimit(current, union, stars)
    if (target > current) store.savePreference(CLASSIC_SHARED_TAB_LIMIT_KEY, target.toString())
    val boardKeys = fresh.mapTo(HashSet()) { it.boardKey }
    val stored = store.boards.first().mapTo(HashSet()) { it.key }
    val missing = boards.filter { futaberNgScopeKey(it) != null && futaberCompatBoardKey(it) in boardKeys && futaberCompatBoardKey(it) !in stored }
    if (missing.isNotEmpty()) store.importModernBoards(missing)
    store.addTabsIfAbsent(fresh)
    val present = store.tabs.first().mapTo(HashSet()) { it.key }
    val views = store.loadTabViews(FUTABER_TAB_PROFILE).sortedBy { it.ordinal }
    val have = views.mapTo(HashSet()) { it.tabKey }
    val appended = plan.views.filter { it.tabKey !in have && it.tabKey in present && fresh.any { tab -> tab.key == it.tabKey } }
    if (appended.isNotEmpty()) {
        store.replaceTabViews(FUTABER_TAB_PROFILE, (views + appended).mapIndexed { index, view -> view.copy(ordinal = index) })
    }
    val added = fresh.filter { it.key in present }.map { it.key }
    store.saveSharedData(mapOf(FUTABER_TABS_CONSUMED_KEY to encodeFutaberKeyList(consumed + added)))
    return added
}

/** D-B4: the name this mode's marks go under on the shared tabs (`compat_tab_view.profile`). */
internal const val FUTABER_TAB_PROFILE = "futaber"

/**
 * The shared tabs for this mode's strip ([tabKeys]). Only official boards have a place in the shared store, so a thread of
 * any other board stays in this mode's own lists. Titles come from the history; counts are replies (the others' unit), the
 * stored ones being posts.
 *
 * This mode's favourites are not written here (plan B5, decision Q5): they are bookmarks of their own, apart from the
 * shared ★, so closing a tab never takes a favourite (audit H1) and a ★ taken off elsewhere never takes one either.
 */
internal fun futaberSharedTabsPlan(
    tabKeys: List<FutaberTabKey>,
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    nowEpochMillis: Long,
    profile: String = FUTABER_TAB_PROFILE
): FutaberSharedTabsPlan {
    val byId = boards.associateBy { it.id }
    val rows = futaberHistoryRowsFor(tabKeys.toHashSet(), history)
    fun tabFor(key: FutaberTabKey): ClassicTab? {
        val board = byId[key.boardId]?.takeIf { futaberNgScopeKey(it) != null } ?: return null
        val row = rows[key]
        val url = futaberCompatThreadUrl(board, key.threadId)
        val replies = futaberShownReplyCount(row?.replyCount ?: 0)
        return ClassicTab(
            key = futaberCompatTabKey(board, key.threadId),
            canonicalUrl = url,
            originalUrl = url,
            boardKey = futaberCompatBoardKey(board),
            boardName = row?.boardName?.ifBlank { null } ?: board.name,
            threadNo = key.threadId,
            title = row?.title?.ifBlank { null } ?: CLASSIC_UNTITLED_TAB_TITLE,
            thumbnailUrl = row?.titleImageUrl?.ifBlank { null },
            replyCount = replies,
            checkedReplyCount = replies,
            insertedAtEpochMillis = nowEpochMillis,
            contentUpdatedAtEpochMillis = nowEpochMillis
        )
    }
    val tabs = LinkedHashMap<String, ClassicTab>()
    val views = ArrayList<ClassicSharedTabView>()
    tabKeys.forEach { key ->
        val tab = tabFor(key) ?: return@forEach
        val _ = tabs.getOrPut(tab.key) { tab }
        views += ClassicSharedTabView(tab.key, profile, views.size, nowEpochMillis)
    }
    return FutaberSharedTabsPlan(tabs.values.toList(), views)
}

internal const val FUTABER_TABS_CONSUMED_KEY = "shared.tabs-futaber-v1.consumed"

/** The shared tab keys the migration already took in ([FUTABER_TABS_CONSUMED_KEY]). */
internal fun futaberConsumedTabs(sharedData: Map<String, String>): Set<String> =
    decodeFutaberKeyList(sharedData[FUTABER_TABS_CONSUMED_KEY]).toHashSet()

internal fun encodeFutaberKeyList(keys: Collection<String>): String =
    kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(String.serializer()), keys.toList())

/** What this mode's tab strip is, in the shared store's terms. */
internal data class FutaberSharedTabsPlan(
    val tabs: List<ClassicTab>,
    /** The strip, in its order: only these tabs show in this mode's strip. */
    val views: List<ClassicSharedTabView>
)

internal fun decodeFutaberKeyList(stored: String?): List<String> =
    if (stored.isNullOrBlank()) emptyList()
    else runCatching<List<String>> { kotlinx.serialization.json.Json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(String.serializer()), stored) }
        .getOrNull().orEmpty()
