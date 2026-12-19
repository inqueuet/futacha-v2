package com.valoser.futacha.shared.ui.ftutter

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
    suspend fun open(url: String, seed: FtutterTabSeed? = null)
    /** This mode's order after a drag: [shown] (every tab shown, in order) first, the tabs not shown after them. */
    suspend fun move(shown: List<String>)
    suspend fun close(urls: List<String>)
    /** False when the ★ was refused (the cap); the reason has been told. */
    suspend fun protect(url: String, on: Boolean): Boolean
    /** Brings back the newest closed tab this mode may bring back, or null. */
    suspend fun restore(): FtutterRestoredTab?
    /** [url]'s page was read: [page] fills what its tab could not say when it was added (audit round 6: a link has no title). */
    suspend fun pageRead(url: String, page: FtutterTabSeed) {}
    /** The closed threads with no shared place this session can still bring back (they are not in the shared record). */
    val legacyClosedCount: Int get() = 0
}

/** What the screen knows of a thread when its tab is added, before the history has a row for it (audit round 5, N1). */
internal data class FtutterTabSeed(val title: String, val thumbnailUrl: String, val replyCount: Int)

internal fun ClassicTab.withFtutterSeed(seed: FtutterTabSeed?): ClassicTab {
    if (seed == null) return this
    val replies = if (replyCount > 0) replyCount else seed.replyCount.coerceAtLeast(0)
    return copy(
        title = if (title == CLASSIC_UNTITLED_TAB_TITLE) seed.title.ifBlank { title } else title,
        thumbnailUrl = thumbnailUrl ?: seed.thumbnailUrl.ifBlank { null },
        replyCount = replies,
        checkedReplyCount = if (replyCount > 0) checkedReplyCount else replies
    )
}

/** What a read page says of its thread, for [FtutterTabWriter.pageRead]; null for a page with no posts. [storedTitle] wins, as in the history row. */
internal fun ftutterTabSeedFromPage(storedTitle: String, posts: List<Post>): FtutterTabSeed? =
    posts.firstOrNull()?.let { first ->
        FtutterTabSeed(ftutterThreadTitle(storedTitle, first), first.thumbnailUrl.orEmpty(), (posts.size - 1).coerceAtLeast(0))
    }

/** A tab brought back: [tab] is the shared tab (null for a thread only in this mode's old rows). */
internal data class FtutterRestoredTab(val url: String, val tab: ClassicTab?)

/** [FtutterTabWriter] on the shared store; without one (previews) every tab stays in the old rows. */
internal class FtutterStoreTabWriter(
    private val store: ClassicStore?,
    private val boards: () -> List<BoardSummary>,
    private val history: () -> List<ThreadHistoryEntry>,
    /** Edits one of this mode's old rows (a URL list) as one change. */
    private val editRow: (String, (List<String>) -> List<String>) -> Unit,
    private val notice: (String) -> Unit,
    private val now: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() }
) : FtutterTabWriter {
    private val profile = FTUTTER_TAB_PROFILE

    private suspend fun order(store: ClassicStore): Pair<List<ClassicTab>, List<String>> {
        val tabs = store.tabs.first()
        return tabs to ftutterTabSnapshot(tabs, store.loadTabViews(profile), emptyList(), emptySet(), emptySet()).shared
    }

    /**
     * Every tab shown gets a mark, for its place. Only a tab this mode opened itself ([openedKey]) is dated: the trim's
     * first group is "only ふたったー風 opened it", and a tab another mode opened is merely shown here (audit L2).
     */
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

    override suspend fun open(url: String, seed: FtutterTabSeed?) {
        val store = store
        val boards = boards()
        val tab = store?.let { ftutterSharedTabsPlan(listOf(url), boards, history(), now()).tabs.firstOrNull() }?.withFtutterSeed(seed)
        if (store == null || tab == null) {
            editRow(FtutterKeys.TABS) { ftutterPushTab(it, url) }
            return
        }
        if (store.boards.first().none { it.key == tab.boardKey }) {
            store.importModernBoards(boards.filter { futaberNgScopeKey(it) != null && futaberCompatBoardKey(it) == tab.boardKey })
        }
        val isNew = store.tabs.first().none { it.key == tab.key }
        if (!store.openSharedTab(tab, profile = null)) {
            editRow(FtutterKeys.TABS) { ftutterPushTab(it, url) }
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

    private suspend fun fillFromPage(store: ClassicStore, url: String, page: FtutterTabSeed) {
        // The key as [open] makes it: the screen's address and the tab's canonical one can be written differently.
        val key = ftutterSharedTabsPlan(listOf(url), boards(), history(), now()).tabs.firstOrNull()?.key ?: return
        when (store.updateTabIfPresent(key) { current -> current.withFtutterSeed(page).takeIf { it != current } }) {
            // Filled, filled already, or closed meanwhile (a page never opens a tab again).
            TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> Unit
        }
    }

    override suspend fun pageRead(url: String, page: FtutterTabSeed) {
        lastPageRead = url to page
        store?.let { fillFromPage(it, url, page) }
    }

    override suspend fun move(shown: List<String>) {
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
            editRow(FtutterKeys.TABS) { row ->
                val inRow = legacy.filter { it in row }
                if (inRow.size < 2) return@editRow row
                val next = inRow.iterator()
                val inRowSet = inRow.toHashSet()
                row.map { if (it in legacySet && it in inRowSet) next.next() else it }
            }
        }
    }

    override suspend fun close(urls: List<String>) {
        if (urls.isEmpty()) return
        val store = store
        val tabs = store?.tabs?.first().orEmpty()
        val shared = tabs.filter { it.canonicalUrl in urls }
        if (store != null && shared.isNotEmpty()) {
            store.closeTabs(shared.mapTo(HashSet()) { it.key }, now(), closedBy = ExperienceProfile.FTUTTER.persistedValue)
        }
        // The rest are only in the old rows; taking them out there closes no shared tab.
        val sharedUrls = shared.mapTo(HashSet()) { it.canonicalUrl }
        // A shared tab's URL also leaves the old rows if it is there (a thread whose board was added after the migration),
        // so it does not come back from them once the shared tab is gone (audit L1).
        if (sharedUrls.isNotEmpty()) {
            editRow(FtutterKeys.TABS) { row -> if (row.none { it in sharedUrls }) row else row.filter { it !in sharedUrls } }
            editRow(FtutterKeys.PROTECTED) { row -> if (row.none { it in sharedUrls }) row else row.filter { it !in sharedUrls } }
        }
        if (shared.isNotEmpty()) lastSharedClose = now()
        val rest = urls.filter { it !in sharedUrls }.toSet()
        if (rest.isNotEmpty()) {
            val stamp = now()
            editRow(FtutterKeys.TABS) { row ->
                // The edit may run again (a store that retries); the same close is recorded once.
                row.forEachIndexed { index, url ->
                    if (url in rest && legacyClosed.none { it.url == url && it.closedAt == stamp }) legacyClosed.addLast(FtutterLegacyClosed(url, index, stamp))
                }
                while (legacyClosed.size > CLASSIC_CLOSED_BATCH_MAX) legacyClosed.removeFirst()
                row - rest
            }
            editRow(FtutterKeys.PROTECTED) { it - rest }
        }
    }

    override suspend fun protect(url: String, on: Boolean): Boolean {
        val store = store
        val tab = store?.tabs?.first()?.firstOrNull { it.canonicalUrl == url }
        if (store == null || tab == null) {
            editRow(FtutterKeys.PROTECTED) { if (on) (it + url).distinct() else it - url }
            return true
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
        if (!on) editRow(FtutterKeys.PROTECTED) { it - url }
        return true
    }

    override suspend fun restore(): FtutterRestoredTab? {
        val legacy = legacyClosed.lastOrNull()
        if (legacy != null && legacy.closedAt > lastSharedClose) return restoreLegacy()
        val tab = store?.popClosedTabBatch(profile, now())?.tabs?.firstOrNull()?.tab
        return tab?.let { FtutterRestoredTab(it.canonicalUrl, it) } ?: restoreLegacy()
    }

    private fun restoreLegacy(): FtutterRestoredTab? {
        val closed = legacyClosed.removeLastOrNull() ?: return null
        // Back at its place in the old row; the protection does not come back (the original).
        editRow(FtutterKeys.TABS) { row -> if (closed.url in row) row else row.toMutableList().apply { add(minOf(closed.index, size), closed.url) } }
        return FtutterRestoredTab(closed.url, null)
    }

    /** Closed threads with no shared place: memory only, as the original's undo (they have no shared record). */
    private val legacyClosed = ArrayDeque<FtutterLegacyClosed>()
    private var lastSharedClose = Long.MIN_VALUE
    override val legacyClosedCount: Int get() = legacyClosed.size
}

private data class FtutterLegacyClosed(val url: String, val index: Int, val closedAt: Long)

/** The tab keys of a `.ftt` import that are not written as settings (plan B7a). */
internal val FTUTTER_IMPORT_TAB_KEYS: Set<String> = setOf(FtutterKeys.TABS, FtutterKeys.PROTECTED, FtutterKeys.OPENING)

/**
 * A `.ftt` import's tabs (audit L1): the ones with a shared place go to the shared tabs as the migration does
 * ([ftutterAddLegacyTabs]); the rest are added to this mode's old rows. Returns how many protections could not get a ★.
 */
internal suspend fun ftutterImportTabs(
    store: ClassicStore?,
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
    imported: Map<String, String>,
    nowEpochMillis: Long,
    editRow: (String, (List<String>) -> List<String>) -> Unit
): Int {
    val urls = parseFtutterTabs(imported).urls
    if (urls.isEmpty()) return 0
    val protected = parseFtutterProtected(imported)
    val result = store?.let {
        ftutterAddLegacyTabs(it, boards, history, urls, protected, nowEpochMillis,
            imported[FtutterKeys.HISTORY_LIMIT]?.let { ftutterHistoryLimit(imported) })
    }
    val added = result?.added.orEmpty().toHashSet()
    val rest = urls.filter { it !in added }
    if (rest.isNotEmpty()) {
        editRow(FtutterKeys.TABS) { (it + rest).distinct() }
        rest.filter { it in protected }.takeIf { it.isNotEmpty() }?.let { kept -> editRow(FtutterKeys.PROTECTED) { (it + kept).distinct() } }
    }
    return result?.unstarred ?: 0
}
