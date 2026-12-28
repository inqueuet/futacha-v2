package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.util.inTurn
import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.classic.CLASSIC_CLOSED_BATCH_MAX
import com.valoser.futacha.shared.classic.CLASSIC_TAB_VIEW_SHOWN_ONLY
import com.valoser.futacha.shared.classic.CLASSIC_UNTITLED_TAB_TITLE
import com.valoser.futacha.shared.classic.ClassicSharedTabView
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.classic.classicSharedTabLimit
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.ftutterAddLegacyTabs
import com.valoser.futacha.shared.classic.ftutter.ftutterHistoryLimit
import com.valoser.futacha.shared.classic.ftutter.parseFtutterProtected
import com.valoser.futacha.shared.classic.ftutter.parseFtutterTabs
import com.valoser.futacha.shared.classic.ftutter.FTUTTER_TAB_PROFILE
import com.valoser.futacha.shared.classic.ftutter.ftutterSharedTabsPlan
import com.valoser.futacha.shared.classic.ftutter.ftutterStarCap

/** Migration stage id; its record of the URLs already taken in, and the protections it could not turn into ★. */
internal const val FTUTTER_TABS_STAGE_ID = "tabs-ftutter-v1"

internal fun ftutterStarLimitNotice(cap: Int): String = "保護できるのは${cap}件までです（タブの上限−10件）"

internal fun ftutterUnstarredNotice(count: Int): String =
    "保護していたタブのうち${count}件は、保護の上限を超えるため保護せずに残しました"

/** What the stores say this mode's tab bar holds. */
internal data class FtutterTabSnapshot(
    /** Shared tabs in this mode's order: tabs without this mode's mark newest first, then its marks in order. */
    val shared: List<String>,
    /** Threads only in this mode's old rows (no shared place, or not taken in yet), in their old order. */
    val legacy: List<String>,
    /** ★ of the shared tabs, and the old protections not taken in yet. */
    val protected: Set<String>
) {
    val all: List<String> get() = shared + legacy
}

internal fun ftutterTabSnapshot(
    sharedTabs: List<ClassicTab>,
    views: List<ClassicSharedTabView>,
    legacyTabs: List<String>,
    legacyProtected: Set<String>,
    /** The migration's record; null until it was read, when no old row can be told from a tab already taken in (audit L7). */
    consumed: Set<String>?
): FtutterTabSnapshot {
    val byKey = sharedTabs.associateBy { it.key }
    val own = views.filter { it.profile == FTUTTER_TAB_PROFILE }.sortedBy { it.ordinal }
    val ownKeys = own.mapTo(HashSet()) { it.tabKey }
    val unmarked = sharedTabs.filter { it.key !in ownKeys }.sortedByDescending { it.insertedAtEpochMillis }.map { it.canonicalUrl }
    val shared = (unmarked + own.mapNotNull { byKey[it.tabKey]?.canonicalUrl }).distinct()
    val sharedSet = shared.toHashSet()
    val legacy = if (consumed == null) emptyList() else legacyTabs.filter { it !in consumed && it !in sharedSet }.distinct()
    val stars = sharedTabs.filter { it.favorite }.mapTo(HashSet()) { it.canonicalUrl }
    return FtutterTabSnapshot(shared, legacy, if (consumed == null) stars else stars + legacyProtected.filter { it !in consumed })
}

/** How the tab bar's changes reach the stores. */
internal interface FtutterTabWriter {
    /**
     * Adds [url]'s tab (the shared one when it has a place, else the old row) and puts it first in this mode's order unless
     * it is a tab already. [seed] fills what the history cannot say yet: the tab is written before a first opening's row.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun open(url: String, seed: FtutterTabSeed? = null)
    /** This mode's order after a drag: [shown] (every tab shown, in order) first, the tabs not shown after them. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun move(shown: List<String>)
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun close(urls: List<String>)
    /** False when the ★ was refused (the cap) or not written; the reason has been told. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun protect(url: String, on: Boolean): Boolean
    /** Brings back the newest closed tab this mode may bring back. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun restore(): FtutterTabRestore
    /** [url]'s page was read: [page] fills what its tab could not say when it was added (audit round 6: a link has no title). */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun pageRead(url: String, page: FtutterTabSeed) {}
    /** The closed threads with no shared place this session can still bring back (they are not in the shared record). */
    val legacyClosedCount: Int get() = 0
}

/** What the screen knows of a thread when its tab is added, before the history has a row for it (audit round 5, N1). */
internal data class FtutterTabSeed(
    val title: String, val thumbnailUrl: String, val replyCount: Int,
    /** Names of the tab that are a reply's words ([ftutterTitlesOfReplies]): [title] takes their place. */
    val wrongTitles: Set<String> = emptySet()
)

internal fun ClassicTab.withFtutterSeed(seed: FtutterTabSeed?): ClassicTab {
    if (seed == null) return this
    val replies = if (replyCount > 0) replyCount else seed.replyCount.coerceAtLeast(0)
    return copy(
        title = if (title == CLASSIC_UNTITLED_TAB_TITLE || title in seed.wrongTitles) seed.title.ifBlank { title } else title,
        thumbnailUrl = thumbnailUrl ?: seed.thumbnailUrl.ifBlank { null },
        replyCount = replies,
        checkedReplyCount = if (replyCount > 0) checkedReplyCount else replies
    )
}

/** What a read page says of its thread, for [FtutterTabWriter.pageRead]; null for a page with no posts. [storedTitle] wins, as in the history row. */
internal fun ftutterTabSeedFromPage(storedTitle: String, posts: List<Post>, wrongTitles: Set<String> = emptySet()): FtutterTabSeed? =
    posts.firstOrNull()?.let { first ->
        FtutterTabSeed(ftutterThreadTitle(storedTitle.takeUnless { it in wrongTitles }, first), first.thumbnailUrl.orEmpty(), (posts.size - 1).coerceAtLeast(0), wrongTitles)
    }

/** What bringing a closed tab back came to. */
internal sealed interface FtutterTabRestore {
    /** [tab] is the shared tab (null for a thread only in this mode's old rows). */
    data class Back(val url: String, val tab: ClassicTab?) : FtutterTabRestore
    /** No closed tab is left to bring back. */
    data object Nothing : FtutterTabRestore
    /** The write was not taken (told by the write): the tab is still closed and can be brought back again. */
    data object NotSaved : FtutterTabRestore
}

/** The writes of this mode's tabs waiting and running together; one more is refused and told as a failure. */
private const val FTUTTER_TAB_WRITES_MAX = 256

/**
 * The one queue of this mode's tab writes (as long as the app, as the tabs are): the tab bar's changes and an import's
 * tabs, one at a time in the order asked (CLAUDE.md, asynchronous 2). FtutterTabWritesArchitectureTest keeps every
 * write of the tabs in this file on it.
 */
internal val ftutterTabWrites = WorkQueue("ftutter-tabs", FTUTTER_TAB_WRITES_MAX)

/** [FtutterTabWriter] on the shared store; without one (previews) every tab stays in the old rows. */
internal class FtutterStoreTabWriter(
    private val store: ClassicStore?,
    private val boards: () -> List<BoardSummary>,
    private val history: () -> List<ThreadHistoryEntry>,
    /**
     * Edits one of this mode's old rows (a URL list) as one change and answers what the write came to; one not taken is
     * told there. The change only computes the row: what this writer remembers is set once the answer says it is stored.
     */
    private val editRow: suspend (String, (List<String>) -> List<String>) -> FtutterStoredWrite,
    private val notice: (String) -> Unit,
    private val now: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() }
) : FtutterTabWriter {
    private val profile = FTUTTER_TAB_PROFILE

    /** True once the row holds the change (also when it already did). */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun rowHolds(key: String, change: (List<String>) -> List<String>): Boolean = when (editRow(key, change)) {
        FtutterStoredWrite.Written, FtutterStoredWrite.Unchanged -> true
        FtutterStoredWrite.Refused, FtutterStoredWrite.Failed -> false
    }

    // Every change runs in its turn on the one queue of this mode's tab writes: each reads the tabs and writes them
    // again, so two run side by side lost one (a close while an open was on its way left the tab open).
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    override suspend fun open(url: String, seed: FtutterTabSeed?) = ftutterTabWrites.inTurn { openInTurn(url, seed) }
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    override suspend fun pageRead(url: String, page: FtutterTabSeed) = ftutterTabWrites.inTurn { pageReadInTurn(url, page) }
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    override suspend fun move(shown: List<String>) = ftutterTabWrites.inTurn { moveInTurn(shown) }
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    override suspend fun close(urls: List<String>) = ftutterTabWrites.inTurn { closeInTurn(urls) }
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    override suspend fun protect(url: String, on: Boolean): Boolean = ftutterTabWrites.inTurn { protectInTurn(url, on) }
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    override suspend fun restore(): FtutterTabRestore = ftutterTabWrites.inTurn { restoreInTurn() }

    private suspend fun order(store: ClassicStore): Pair<List<ClassicTab>, List<String>> {
        val tabs = store.tabs.first()
        return tabs to ftutterTabSnapshot(tabs, store.loadTabViews(profile), emptyList(), emptySet(), emptySet()).shared
    }

    /**
     * Every tab shown gets a mark, for its place. Only a tab this mode opened itself ([openedKey]) is dated: the trim's
     * first group is "only ふたったー風 opened it", and a tab another mode opened is merely shown here (audit L2).
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun writeOrder(store: ClassicStore, tabs: List<ClassicTab>, urls: List<String>, openedKey: String? = null) {
        val byUrl = tabs.associateBy { it.canonicalUrl }
        val stamp = now()
        val marked = store.loadTabViews(profile).associateBy { it.tabKey }
        val keys = urls.mapNotNull { byUrl[it]?.key }.distinct()
        store.replaceTabViews(profile, keys.mapIndexed { index, key ->
            val addedAt = marked[key]?.addedAtEpochMillis ?: if (key == openedKey) stamp else CLASSIC_TAB_VIEW_SHOWN_ONLY
            ClassicSharedTabView(key, profile, index, addedAt)
        })
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun openInTurn(url: String, seed: FtutterTabSeed?) {
        val store = store
        val boards = boards()
        val tab = store?.let { ftutterSharedTabsPlan(listOf(url), boards, history(), now()).tabs.firstOrNull() }?.withFtutterSeed(seed)
        if (store == null || tab == null) {
            val _ = rowHolds(FtutterKeys.TABS) { ftutterPushTab(it, url) }
            return
        }
        if (store.boards.first().none { it.key == tab.boardKey }) {
            store.importModernBoards(boards.filter { futaberNgScopeKey(it) != null && futaberCompatBoardKey(it) == tab.boardKey })
        }
        val isNew = store.tabs.first().none { it.key == tab.key }
        if (!store.openSharedTab(tab, profile = null)) {
            val _ = rowHolds(FtutterKeys.TABS) { ftutterPushTab(it, url) }
            return
        }
        // The new tab is the newest without this mode's mark, so it is first; a known tab keeps its place. The whole
        // order is written so the tabs shown without a mark keep where they are from now on.
        val (tabs, shown) = order(store)
        writeOrder(store, tabs, ftutterPushTab(shown, tab.canonicalUrl), openedKey = tab.key.takeIf { isNew })
        // A page read while this write was on its way found no tab to fill.
        lastPageRead?.takeIf { it.first == url }?.let { (_, page) -> fillFromPage(store, url, page) }
    }

    /** The last page read; set before its tab is looked for, so either [pageRead] or the end of [open] fills the tab. */
    private var lastPageRead: Pair<String, FtutterTabSeed>? = null

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun fillFromPage(store: ClassicStore, url: String, page: FtutterTabSeed) {
        // The key as [open] makes it: the screen's address and the tab's canonical one can be written differently.
        val key = ftutterSharedTabsPlan(listOf(url), boards(), history(), now()).tabs.firstOrNull()?.key ?: return
        when (store.updateTabIfPresent(key) { current -> current.withFtutterSeed(page).takeIf { it != current } }) {
            // Filled, filled already, or closed meanwhile (a page never opens a tab again).
            TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit
        }
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun pageReadInTurn(url: String, page: FtutterTabSeed) {
        lastPageRead = url to page
        store?.let { fillFromPage(it, url, page) }
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun moveInTurn(shown: List<String>) {
        val store = store
        val current = if (store != null) order(store) else null
        val sharedSet = current?.second.orEmpty().toHashSet()
        if (store != null && current != null) {
            val shownSet = shown.toHashSet()
            writeOrder(store, current.first, shown.filter { it in sharedSet } + current.second.filter { it !in shownSet })
        }
        // Threads only in the old row keep their order there: the row's places they hold get them in the order shown
        // (no URL is added or removed, so no shared tab is closed by the reconcile).
        val legacy = shown.filter { it !in sharedSet }
        if (legacy.size > 1) {
            val legacySet = legacy.toHashSet()
            val _ = rowHolds(FtutterKeys.TABS) { row ->
                val inRow = legacy.filter { it in row }
                if (inRow.size < 2) return@rowHolds row
                val next = inRow.iterator()
                val inRowSet = inRow.toHashSet()
                row.map { if (it in legacySet && it in inRowSet) next.next() else it }
            }
        }
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun closeInTurn(urls: List<String>) {
        if (urls.isEmpty()) return
        val store = store
        val tabs = store?.tabs?.first().orEmpty()
        val shared = tabs.filter { it.canonicalUrl in urls }
        // The rest are only in the old rows; taking them out there closes no shared tab.
        val sharedUrls = shared.mapTo(HashSet()) { it.canonicalUrl }
        // A shared tab's URL leaves the old row first if it is there (a thread whose board was added after the migration):
        // left there, the tab came back from it once the shared one was closed (audit L1). When the row does not take the
        // change (told there) nothing is closed; when the close below fails, the shared tab is still open.
        if (sharedUrls.isNotEmpty() &&
            !rowHolds(FtutterKeys.TABS) { row -> if (row.none { it in sharedUrls }) row else row.filter { it !in sharedUrls } }) return
        if (store != null && shared.isNotEmpty()) {
            store.closeTabs(shared.mapTo(HashSet()) { it.key }, now(), closedBy = ExperienceProfile.FTUTTER.persistedValue)
            val _ = rowHolds(FtutterKeys.PROTECTED) { row -> if (row.none { it in sharedUrls }) row else row.filter { it !in sharedUrls } }
        }
        val rest = urls.filter { it !in sharedUrls }.toSet()
        if (rest.isNotEmpty()) {
            val stamp = now()
            var taken = emptyList<FtutterLegacyClosed>()
            val closed = rowHolds(FtutterKeys.TABS) { row ->
                taken = row.mapIndexedNotNull { index, url -> if (url in rest) FtutterLegacyClosed(url, index, stamp) else null }
                row - rest
            }
            // Not written: the tabs are still open, so there is nothing to bring back and their protection stays.
            if (!closed) return
            legacyClosed.addAll(taken)
            while (legacyClosed.size > CLASSIC_CLOSED_BATCH_MAX) legacyClosed.removeFirst()
            val _ = rowHolds(FtutterKeys.PROTECTED) { it - rest } // a failure is told by the edit
        }
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun protectInTurn(url: String, on: Boolean): Boolean {
        val store = store
        val tab = store?.tabs?.first()?.firstOrNull { it.canonicalUrl == url }
        if (store == null || tab == null) {
            return rowHolds(FtutterKeys.PROTECTED) { if (on) (it + url).distinct() else it - url }
        }
        if (on && !tab.favorite) {
            val cap = ftutterStarCap(classicSharedTabLimit(store.preferences.first()))
            if (store.tabs.first().count { it.favorite } >= cap) {
                notice(ftutterStarLimitNotice(cap))
                return false
            }
        }
        when (store.updateTabIfPresent(tab.key) { current -> current.takeIf { it.favorite != on }?.copy(favorite = on) }) {
            // Closed meanwhile: the protection below is the old row's, kept in step either way.
            TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit
        }
        // A protection not taken in yet is in the old row too.
        return on || rowHolds(FtutterKeys.PROTECTED) { it - url }
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun restoreInTurn(): FtutterTabRestore {
        // The newest of the two records, by when each still there was closed: one brought back no longer counts.
        val legacySince = legacyClosed.lastOrNull()?.closedAt ?: Long.MIN_VALUE
        val tab = store?.popClosedTabBatch(profile, now(), closedSinceEpochMillis = legacySince)?.tabs?.firstOrNull()?.tab
        return tab?.let { FtutterTabRestore.Back(it.canonicalUrl, it) } ?: restoreLegacy()
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    private suspend fun restoreLegacy(): FtutterTabRestore {
        val closed = legacyClosed.lastOrNull() ?: return FtutterTabRestore.Nothing
        // Back at its place in the old row; the protection does not come back (the original).
        val back = rowHolds(FtutterKeys.TABS) { row -> if (closed.url in row) row else row.toMutableList().apply { add(minOf(closed.index, size), closed.url) } }
        // Forgotten only once the row holds it: before, a failed write lost the tab from both.
        if (!back) return FtutterTabRestore.NotSaved
        val _ = legacyClosed.remove(closed)
        return FtutterTabRestore.Back(closed.url, null)
    }

    /** Closed threads with no shared place: memory only, as the original's undo (they have no shared record). */
    private val legacyClosed = ArrayDeque<FtutterLegacyClosed>()
    override val legacyClosedCount: Int get() = legacyClosed.size
}

private data class FtutterLegacyClosed(val url: String, val index: Int, val closedAt: Long)

/** What an import's tabs came to. [unstarred]: protections that could not get a ★; the others: rows the store did not take. */
internal data class FtutterImportedTabsResult(val unstarred: Int, val tabsNotSaved: Int, val protectionsNotSaved: Int, val openingNotSaved: Boolean) {
    val notice: String?
        get() = listOfNotNull(
            "タブ ${tabsNotSaved}件".takeIf { tabsNotSaved > 0 },
            "タブの保護 ${protectionsNotSaved}件".takeIf { protectionsNotSaved > 0 },
            "開いていたタブの選択".takeIf { openingNotSaved },
        ).takeIf { it.isNotEmpty() }?.joinToString("、", postfix = "を保存できませんでした")
}

/**
 * A `.ftt` import's tabs (audit L1): the ones with a shared place go to the shared tabs as the migration does
 * ([ftutterAddLegacyTabs]); the rest are added to this mode's old rows. [imported] is the file's own tabs only. The file's
 * open tab is taken when this mode has none open: the person's own choice is not replaced. [editRow] answers what the
 * write came to, and what was not written is told ([FtutterImportedTabsResult.notice]).
 */
internal suspend fun ftutterImportTabs(
    store: ClassicStore?,
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    imported: FtutterImportedTabs,
    historyLimit: Int?,
    nowEpochMillis: Long,
    editRow: suspend (String, com.valoser.futacha.shared.classic.StoredEdit) -> FtutterStoredWrite
): FtutterImportedTabsResult = ftutterTabWrites.inTurn { ftutterImportTabsInTurn(store, boards, history, imported, historyLimit, nowEpochMillis, editRow) }

private suspend fun ftutterImportTabsInTurn(
    store: ClassicStore?,
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    imported: FtutterImportedTabs,
    historyLimit: Int?,
    nowEpochMillis: Long,
    editRow: suspend (String, com.valoser.futacha.shared.classic.StoredEdit) -> FtutterStoredWrite
): FtutterImportedTabsResult {
    if (imported.urls.isEmpty()) return FtutterImportedTabsResult(0, 0, 0, openingNotSaved = false)
    suspend fun saved(key: String, edit: com.valoser.futacha.shared.classic.StoredEdit): Boolean = when (editRow(key, edit)) {
        FtutterStoredWrite.Written, FtutterStoredWrite.Unchanged -> true
        FtutterStoredWrite.Refused, FtutterStoredWrite.Failed -> false
    }
    suspend fun addRows(key: String, rows: List<String>): Boolean = saved(key) { stored ->
        val read = com.valoser.futacha.shared.classic.ftutter.readFtutterList(stored)
        com.valoser.futacha.shared.classic.StoredRewrite.from(read, encodeFtutterList((read.items + rows).distinct()))
    }
    val result = store?.let {
        ftutterAddLegacyTabs(it, boards, history, imported.urls, imported.protected, nowEpochMillis, historyLimit)
    }
    val added = result?.added.orEmpty().toHashSet()
    val rest = imported.urls.filter { it !in added }
    val restSaved = rest.isEmpty() || addRows(FtutterKeys.TABS, rest)
    val protections = if (restSaved) rest.filter { it in imported.protected } else emptyList()
    val protectionsSaved = protections.isEmpty() || addRows(FtutterKeys.PROTECTED, protections)
    val opening = imported.opening?.takeIf { it in added || restSaved }
    val openingSaved = opening == null || saved(FtutterKeys.OPENING) { stored ->
        if (stored.isNullOrBlank()) com.valoser.futacha.shared.classic.StoredRewrite.replacing(opening) else null
    }
    return FtutterImportedTabsResult(
        unstarred = result?.unstarred ?: 0,
        tabsNotSaved = if (restSaved) 0 else rest.size,
        protectionsNotSaved = if (protectionsSaved) 0 else protections.size,
        openingNotSaved = !openingSaved,
    )
}
