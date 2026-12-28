package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.saturatingEpochAdd

sealed interface ClassicHost {
    data object Main : ClassicHost
    data class Catalog(val boardKey: String) : ClassicHost
    data class ThreadWorkspace(val origin: ClassicThreadOrigin) : ClassicHost
    /**
     * [threadOrigin] is how the thread workspace this screen was opened from was reached, so Back
     * returns to that workspace (and from there to the main screen or the right catalog) instead of
     * always assuming it came from a catalog.
     */
    data class Post(
        val tabKey: String,
        val threadOrigin: ClassicThreadOrigin = ClassicThreadOrigin.CATALOG
    ) : ClassicHost
    data class PostBuild(val boardKey: String) : ClassicHost
    data class PostDrawing(val origin: ClassicHost) : ClassicHost
    data class Gallery(
        val tabKey: String,
        /** Gallery item to restore when returning from the viewer. */
        val index: Int = 0,
        /** Stable media identity used before the index when the snapshot changed. */
        val postNo: String? = null,
        val threadOrigin: ClassicThreadOrigin = ClassicThreadOrigin.CATALOG,
        /** Opened from the thread toolbar: start at the first media at or after this post (18-20). */
        val readingPostNo: String? = null,
        /** Put the restored item in the middle of the screen (18-20). */
        val centerOnOpen: Boolean = false
    ) : ClassicHost
    data class Viewer(
        val tabKey: String,
        val index: Int,
        val caller: ClassicViewerCaller,
        val chromeVisible: Boolean = true,
        /** Stable identity of the post that opened the viewer. Indexes can move after a refresh/NG filter. */
        val postNo: String? = null,
        /** Media opened directly from a filename while uploader gallery display is disabled. */
        val directMediaUrl: String? = null,
        /** Original thread position used by the viewer's source-post action. */
        val directSourcePosition: Int? = null,
        val threadOrigin: ClassicThreadOrigin = ClassicThreadOrigin.CATALOG
    ) : ClassicHost
    data class ToolbarEditor(
        val surface: ClassicToolbarSurface,
        val origin: ClassicHost
    ) : ClassicHost
    data class SavedThreads(val origin: ClassicHost = Main) : ClassicHost
    data class ChangeLog(val origin: ClassicHost = Main) : ClassicHost
    data class License(val origin: ClassicHost = Main) : ClassicHost
    data class Help(val origin: ClassicHost = Main) : ClassicHost
    data class Settings(
        val path: String = "root",
        val origin: ClassicHost = Main,
        /**
         * A child opened from AppSettingActivity returns to its settings root.
         * The same child Activity opened directly from Catalog/Thread/Viewer
         * finishes back to that caller instead.  Preserve that distinction in
         * the single-Activity Compose host.
         */
        val returnToRoot: Boolean = path == "root"
    ) : ClassicHost
}

enum class ClassicThreadOrigin { MAIN, CATALOG, DEEP_LINK }
enum class ClassicViewerCaller { THREAD, GALLERY }
enum class ClassicDrawerPage { TABS, HISTORY, WATCHER }

sealed interface ClassicOverlay {
    data class Dialog(val key: String) : ClassicOverlay
    data class ContextMenu(val key: String) : ClassicOverlay
    data class Quote(val postNo: String) : ClassicOverlay
    data class Extraction(val key: String) : ClassicOverlay
}

data class ClassicSearchState(
    val query: String = "",
    val matches: List<Int> = emptyList(),
    val currentMatch: Int = 0,
    val imeVisible: Boolean = false,
    val focused: Boolean = false
)

data class ClassicWorkspaceState(
    val host: ClassicHost = ClassicHost.Main,
    /** Catalog that launched the current thread workspace. */
    val catalogHostBoardKey: String? = null,
    val activeTabKey: String? = null,
    val tabs: List<ClassicTab> = emptyList(),
    val selectorOpen: Boolean = false,
    val selectorPresentation: SelectorPresentation = SelectorPresentation.ABOVE,
    val search: ClassicSearchState? = null,
    val drawerPage: ClassicDrawerPage? = null,
    /** Last drawer tab selected by the user; reopening must not reset it. */
    val lastDrawerPage: ClassicDrawerPage? = null,
    val overlays: List<ClassicOverlay> = emptyList(),
    val pendingClose: ClosedTabBatch? = null
)

sealed interface ClassicEvent {
    /**
     * [pendingTabs] are optimistic tabs whose store write has not committed yet.
     * A store emission from before that commit must not drop them (or move the
     * selection back to the previously active thread).
     */
    data class ReplaceTabs(
        val tabs: List<ClassicTab>,
        val activeTabKey: String?,
        val pendingTabs: List<ClassicTab> = emptyList()
    ) : ClassicEvent
    data class OpenCatalog(val boardKey: String) : ClassicEvent
    data class OpenThread(val tabKey: String, val origin: ClassicThreadOrigin) : ClassicEvent
    data class OpenDrawer(val page: ClassicDrawerPage) : ClassicEvent
    data object CloseDrawer : ClassicEvent
    data class SetSelector(val open: Boolean, val presentation: SelectorPresentation) : ClassicEvent
    data class SelectTab(val tabKey: String) : ClassicEvent
    data class CloseTab(val tabKey: String, val nowEpochMillis: Long) : ClassicEvent
    data class CloseTabs(val tabKeys: Set<String>, val nowEpochMillis: Long) : ClassicEvent
    data object UndoClose : ClassicEvent
    data class OpenSearch(val imeVisible: Boolean = true) : ClassicEvent
    data class UpdateSearch(val query: String, val matches: List<Int>) : ClassicEvent
    data object ClearSearchFocus : ClassicEvent
    data class PushOverlay(val overlay: ClassicOverlay) : ClassicEvent
    data object PopOverlay : ClassicEvent
    data class OpenHost(val host: ClassicHost) : ClassicEvent
    data object Back : ClassicEvent
}

sealed interface ClassicEffect {
    data class PersistActiveTab(val tabKey: String?) : ClassicEffect
    data class PersistCatalogHost(val boardKey: String?) : ClassicEffect
    data class PersistClosedTabs(
        val tabKeys: Set<String>,
        val nowEpochMillis: Long,
        val finalScrollAnchors: Map<String, ScrollAnchor>
    ) : ClassicEffect
    data class RestoreClosedTabs(val batch: ClosedTabBatch) : ClassicEffect
    data class ScrollTabToBottom(val tabKey: String) : ClassicEffect
    data object HideIme : ClassicEffect
    data object FinishApplication : ClassicEffect
}

data class ClassicReduction(
    val state: ClassicWorkspaceState,
    val effects: List<ClassicEffect> = emptyList()
)

/**
 * A board is represented by one stable key throughout compatibility mode.
 * Persisted stores enforce this invariant, but UI-facing Flow implementations
 * and an in-flight reorder can still briefly hand Compose a repeated key.
 */
internal fun distinctCompatBoards(boards: List<ClassicBoard>): List<ClassicBoard> =
    boards.distinctByKeepingInstance(ClassicBoard::key)

/**
 * [distinctBy] that returns the receiver itself when it is already distinct.
 * These helpers run on every recomposition and store emission; keeping the
 * instance lets Compose skip children that receive the list.
 */
internal inline fun <T, K> List<T>.distinctByKeepingInstance(selector: (T) -> K): List<T> {
    if (size < 2) return this
    val seen = HashSet<K>(size * 2)
    for (item in this) {
        if (!seen.add(selector(item))) return distinctBy(selector)
    }
    return this
}

/**
 * A thread is represented by one stable tab key throughout compatibility mode.
 * Keep this invariant at every state/UI boundary: a duplicate key is not just
 * redundant, it is an unrecoverable Compose LazyLayout exception.
 */
internal fun distinctCompatTabs(tabs: List<ClassicTab>): List<ClassicTab> =
    tabs.distinctByKeepingInstance(ClassicTab::key)

internal fun List<ClassicTab>.prependCompatTab(tab: ClassicTab): List<ClassicTab> =
    distinctCompatTabs(listOf(tab) + filterNot { it.key == tab.key })

/**
 * Merge the latest catalog row into an existing tab without discarding the
 * thread-local read baseline and restoration state. Opening a row for viewing
 * marks the count already shown by that catalog as read; adding it in the
 * background keeps the previous unread baseline.
 */
internal fun mergeCompatCatalogTab(
    existing: ClassicTab?,
    candidate: ClassicTab,
    markCatalogCountRead: Boolean
): ClassicTab {
    val checkedReplyCount = when {
        markCatalogCountRead -> maxOf(existing?.checkedReplyCount ?: 0, candidate.replyCount)
        existing != null -> existing.checkedReplyCount
        else -> candidate.checkedReplyCount
    }
    if (existing == null) {
        return candidate.copy(checkedReplyCount = checkedReplyCount)
    }
    return candidate.copy(
        title = classicTitleOf(candidate.title, existing.title),
        thumbnailUrl = candidate.thumbnailUrl ?: existing.thumbnailUrl,
        replyCount = maxOf(existing.replyCount, candidate.replyCount),
        checkedReplyCount = checkedReplyCount,
        favorite = existing.favorite,
        insertedAtEpochMillis = existing.insertedAtEpochMillis,
        scrollAnchor = existing.scrollAnchor,
        snapshotRevision = existing.snapshotRevision
    )
}

private val placeholderPostNumber = Regex("No\\.\\p{Nd}+", RegexOption.IGNORE_CASE)

/** A title that only stands in for the thread's own (blank, `No.N`, or [CLASSIC_UNTITLED_TAB_TITLE]). */
fun isClassicPlaceholderTitle(title: String): Boolean {
    val trimmed = title.trim()
    return trimmed.isEmpty() || trimmed == CLASSIC_UNTITLED_TAB_TITLE || trimmed.matches(placeholderPostNumber)
}

/** The title to keep of a thread met again: a stand-in never takes the place of the title it is known by. */
internal fun classicTitleOf(incoming: String, known: String?): String =
    if (known != null && isClassicPlaceholderTitle(incoming) && !isClassicPlaceholderTitle(known)) known else incoming

/** The title of a tab made before anything could name its thread (audit round 5, N1): a real title replaces it. */
const val CLASSIC_UNTITLED_TAB_TITLE = "(無題)"

/**
 * Reopen a thread from history, the watcher or a link without discarding the
 * state of a tab that is already open: favourite, read baseline, dead/old/
 * deleted badges, snapshot revision, insertion time and scroll anchor all stay.
 * The candidate only fills in what the existing tab lacks.
 */
fun mergeCompatReopenedTab(existing: ClassicTab?, candidate: ClassicTab): ClassicTab {
    if (existing == null) return candidate
    val keepExistingTitle = !isClassicPlaceholderTitle(existing.title) || candidate.title.isBlank()
    return existing.copy(
        originalUrl = existing.originalUrl.ifBlank { candidate.originalUrl },
        boardName = existing.boardName.ifBlank { candidate.boardName },
        title = if (keepExistingTitle) existing.title else candidate.title,
        thumbnailUrl = existing.thumbnailUrl ?: candidate.thumbnailUrl,
        replyCount = maxOf(existing.replyCount, candidate.replyCount)
    )
}

/** Keep history keys unique at the UI boundary as well as in SQLite. */
internal fun distinctCompatHistory(history: List<ClassicHistoryEntry>): List<ClassicHistoryEntry> =
    history.distinctByKeepingInstance(ClassicHistoryEntry::canonicalUrl)

private fun ClassicWorkspaceState.hostAfterClosingLastTab(
    remaining: List<ClassicTab>,
    closed: List<ClassicTab>
): ClassicHost {
    if (remaining.isNotEmpty()) return host
    val threadHost = host as? ClassicHost.ThreadWorkspace ?: return host
    if (threadHost.origin != ClassicThreadOrigin.CATALOG) return ClassicHost.Main
    val launchingBoardKey = catalogHostBoardKey
        ?: closed.firstOrNull { it.key == activeTabKey }?.boardKey
        ?: closed.firstOrNull()?.boardKey
    return launchingBoardKey?.let(ClassicHost::Catalog) ?: ClassicHost.Main
}

fun reduceCompatibilityWorkspace(
    state: ClassicWorkspaceState,
    event: ClassicEvent
): ClassicReduction = when (event) {
    is ClassicEvent.ReplaceTabs -> {
        // Android's store refreshes tabs/workspace state fields one after the
        // other inside one SQLite transaction. A Flow combine can therefore
        // briefly deliver the new tab list with the previous active key. Do
        // not turn that short-lived mismatch into Main (or an empty thread):
        // retain the current key when possible, then fall back to the first
        // durable tab. Distinct keys also keep a stale/duplicated migration
        // row from producing duplicate selector items (#30/#33).
        val durableTabs = distinctCompatTabs(event.tabs)
        val durableKeys = durableTabs.mapTo(mutableSetOf()) { it.key }
        val uncommitted = event.pendingTabs.filterNot { it.key in durableKeys }
        val tabs = if (uncommitted.isEmpty()) durableTabs else distinctCompatTabs(uncommitted + durableTabs)
        val keys = tabs.mapTo(mutableSetOf()) { it.key }
        // The store's active key still names the previous thread until the
        // pending open is committed (also for a tab that was already stored);
        // keep the optimistic selection meanwhile.
        val pendingActive = state.activeTabKey?.takeIf { key -> event.pendingTabs.any { it.key == key } }
        val active = pendingActive
            ?: event.activeTabKey?.takeIf(keys::contains)
            ?: state.activeTabKey?.takeIf(keys::contains)
            ?: tabs.firstOrNull()?.key
        ClassicReduction(state.copy(tabs = tabs, activeTabKey = active))
    }
    is ClassicEvent.OpenCatalog -> ClassicReduction(
        state.copy(
            host = ClassicHost.Catalog(event.boardKey),
            catalogHostBoardKey = event.boardKey,
            drawerPage = null,
            overlays = emptyList(),
            search = null
        ),
        listOf(ClassicEffect.PersistCatalogHost(event.boardKey))
    )
    is ClassicEvent.OpenThread -> {
        val catalogHostBoardKey = if (event.origin == ClassicThreadOrigin.CATALOG) {
            (state.host as? ClassicHost.Catalog)?.boardKey ?: state.catalogHostBoardKey
        } else {
            state.catalogHostBoardKey
        }
        ClassicReduction(
            state.copy(
                host = ClassicHost.ThreadWorkspace(event.origin),
                catalogHostBoardKey = catalogHostBoardKey,
                activeTabKey = event.tabKey,
                drawerPage = null,
                overlays = emptyList(),
                search = null
            ),
            buildList {
                add(ClassicEffect.PersistActiveTab(event.tabKey))
                if (event.origin == ClassicThreadOrigin.CATALOG) {
                    add(ClassicEffect.PersistCatalogHost(catalogHostBoardKey))
                }
            }
        )
    }
    // The drawing screen has no way to close the drawer (its gestures are off), so a late open — an edge swipe
    // still settling when 手描き was pressed, or an AI command — must not reach it.
    is ClassicEvent.OpenDrawer -> if (state.host is ClassicHost.PostDrawing) {
        ClassicReduction(state)
    } else {
        ClassicReduction(state.copy(drawerPage = event.page, lastDrawerPage = event.page))
    }
    ClassicEvent.CloseDrawer -> ClassicReduction(state.copy(drawerPage = null))
    is ClassicEvent.SetSelector -> ClassicReduction(
        state.copy(selectorOpen = event.open, selectorPresentation = event.presentation)
    )
    is ClassicEvent.SelectTab -> {
        if (state.activeTabKey == event.tabKey) {
            ClassicReduction(state, listOf(ClassicEffect.ScrollTabToBottom(event.tabKey)))
        } else {
            ClassicReduction(
                state.copy(activeTabKey = event.tabKey, search = null),
                listOf(ClassicEffect.PersistActiveTab(event.tabKey))
            )
        }
    }
    is ClassicEvent.CloseTab -> {
        val tab = state.tabs.firstOrNull { it.key == event.tabKey }
            ?: return ClassicReduction(state)
        val index = state.tabs.indexOf(tab)
        val remaining = state.tabs.filterNot { it.key == tab.key }
        val newActive = if (state.activeTabKey == tab.key) {
            remaining.getOrNull(index.coerceAtMost(remaining.lastIndex))?.key
                ?: remaining.lastOrNull()?.key
        } else {
            state.activeTabKey
        }
        val batch = ClosedTabBatch(
            id = "close-${event.nowEpochMillis}-${tab.key}",
            tabs = listOf(ClosedCompatTab(tab, index)),
            selectedTabKey = state.activeTabKey,
            expiresAtEpochMillis = saturatingEpochAdd(event.nowEpochMillis, 7_000L)
        )
        ClassicReduction(
            state.copy(
                host = state.hostAfterClosingLastTab(remaining, listOf(tab)),
                tabs = remaining,
                activeTabKey = newActive,
                pendingClose = batch
            ),
            listOf(
                ClassicEffect.PersistClosedTabs(
                    setOf(tab.key),
                    event.nowEpochMillis,
                    mapOf(tab.key to tab.scrollAnchor)
                ),
                ClassicEffect.PersistActiveTab(newActive)
            )
        )
    }
    is ClassicEvent.CloseTabs -> {
        val closed = state.tabs.mapIndexedNotNull { index, tab ->
            ClosedCompatTab(tab, index).takeIf { tab.key in event.tabKeys }
        }
        if (closed.isEmpty()) return ClassicReduction(state)
        val remaining = state.tabs.filterNot { it.key in event.tabKeys }
        val activeIndex = state.tabs.indexOfFirst { it.key == state.activeTabKey }.coerceAtLeast(0)
        val newActive = state.activeTabKey?.takeIf { it !in event.tabKeys }
            ?: remaining.getOrNull(activeIndex.coerceAtMost(remaining.lastIndex))?.key
            ?: remaining.lastOrNull()?.key
        val batch = ClosedTabBatch(
            id = "close-${event.nowEpochMillis}-${closed.joinToString("-") { it.tab.key }}",
            tabs = closed,
            selectedTabKey = state.activeTabKey,
            expiresAtEpochMillis = saturatingEpochAdd(event.nowEpochMillis, 7_000L)
        )
        ClassicReduction(
            state.copy(
                host = state.hostAfterClosingLastTab(remaining, closed.map(ClosedCompatTab::tab)),
                tabs = remaining,
                activeTabKey = newActive,
                pendingClose = batch
            ),
            listOf(
                ClassicEffect.PersistClosedTabs(
                    event.tabKeys,
                    event.nowEpochMillis,
                    closed.associate { it.tab.key to it.tab.scrollAnchor }
                ),
                ClassicEffect.PersistActiveTab(newActive)
            )
        )
    }
    ClassicEvent.UndoClose -> {
        val batch = state.pendingClose ?: return ClassicReduction(state)
        val restored = state.tabs.toMutableList()
        batch.tabs.sortedBy { it.originalIndex }.forEach { closed ->
            restored.add(closed.originalIndex.coerceIn(0, restored.size), closed.tab)
        }
        val selected = batch.selectedTabKey?.takeIf { key -> restored.any { it.key == key } }
            ?: state.activeTabKey
        ClassicReduction(
            state.copy(tabs = distinctCompatTabs(restored), activeTabKey = selected, pendingClose = null),
            listOf(ClassicEffect.RestoreClosedTabs(batch), ClassicEffect.PersistActiveTab(selected))
        )
    }
    is ClassicEvent.OpenSearch -> ClassicReduction(
        state.copy(search = ClassicSearchState(imeVisible = event.imeVisible, focused = true))
    )
    is ClassicEvent.UpdateSearch -> {
        val current = state.search ?: ClassicSearchState()
        ClassicReduction(
            state.copy(search = current.copy(query = event.query, matches = event.matches, currentMatch = 0))
        )
    }
    ClassicEvent.ClearSearchFocus -> ClassicReduction(
        state.copy(search = state.search?.copy(imeVisible = false, focused = false))
    )
    is ClassicEvent.PushOverlay -> ClassicReduction(state.copy(overlays = state.overlays + event.overlay))
    ClassicEvent.PopOverlay -> ClassicReduction(state.copy(overlays = state.overlays.dropLast(1)))
    is ClassicEvent.OpenHost -> ClassicReduction(
        // A host transition must never leave the modal drawer logically open.
        // The UI closes the drawer animation before navigating when possible;
        // keeping this invariant here also covers toolbar/deep-link callers.
        state.copy(host = event.host, drawerPage = null)
    )
    ClassicEvent.Back -> reduceCompatibilityBack(state)
}

private fun reduceCompatibilityBack(state: ClassicWorkspaceState): ClassicReduction {
    val search = state.search
    // The reference app Activity dispatches Back to the open drawer before the event can
    // reach SearchView or the current screen. Keep this boundary explicit so
    // a simultaneous search/drawer state closes the drawer first.
    if (state.drawerPage != null) {
        return ClassicReduction(state.copy(drawerPage = null))
    }
    if (state.selectorOpen && state.selectorPresentation == SelectorPresentation.OVER) {
        return ClassicReduction(state.copy(selectorOpen = false))
    }
    if (state.overlays.lastOrNull() is ClassicOverlay.Dialog || state.overlays.lastOrNull() is ClassicOverlay.ContextMenu) {
        return ClassicReduction(state.copy(overlays = state.overlays.dropLast(1)))
    }
    if (state.overlays.lastOrNull() is ClassicOverlay.Quote) {
        return ClassicReduction(state.copy(overlays = state.overlays.dropLast(1)))
    }
    val extractionIndex = state.overlays.indexOfLast { it is ClassicOverlay.Extraction }
    if (extractionIndex >= 0) {
        return ClassicReduction(state.copy(overlays = state.overlays.take(extractionIndex)))
    }
    if (search?.imeVisible == true) {
        return ClassicReduction(
            state.copy(search = search.copy(imeVisible = false)),
            listOf(ClassicEffect.HideIme)
        )
    }
    if (search?.focused == true) {
        return ClassicReduction(state.copy(search = search.copy(focused = false)))
    }
    if (search != null) {
        return ClassicReduction(state.copy(search = null))
    }
    return when (val host = state.host) {
        is ClassicHost.Viewer -> ClassicReduction(
            state.copy(
                host = when (host.caller) {
                    ClassicViewerCaller.THREAD -> ClassicHost.ThreadWorkspace(host.threadOrigin)
                    ClassicViewerCaller.GALLERY -> ClassicHost.Gallery(host.tabKey, host.index, host.postNo, host.threadOrigin)
                }
            )
        )
        is ClassicHost.Gallery -> ClassicReduction(
            state.copy(host = ClassicHost.ThreadWorkspace(host.threadOrigin))
        )
        is ClassicHost.Post -> ClassicReduction(
            state.copy(host = ClassicHost.ThreadWorkspace(host.threadOrigin))
        )
        is ClassicHost.PostBuild -> ClassicReduction(state.copy(host = ClassicHost.Catalog(host.boardKey)))
        is ClassicHost.PostDrawing -> ClassicReduction(state.copy(host = host.origin))
        is ClassicHost.ToolbarEditor -> ClassicReduction(state.copy(host = host.origin))
        is ClassicHost.SavedThreads -> ClassicReduction(state.copy(host = host.origin))
        is ClassicHost.ChangeLog -> ClassicReduction(state.copy(host = host.origin))
        is ClassicHost.License -> ClassicReduction(state.copy(host = host.origin))
        is ClassicHost.Help -> ClassicReduction(state.copy(host = host.origin))
        is ClassicHost.Settings -> {
            if (host.path == "root") {
                ClassicReduction(state.copy(host = host.origin))
            } else if (host.returnToRoot) {
                ClassicReduction(state.copy(host = host.copy(path = "root")))
            } else {
                ClassicReduction(state.copy(host = host.origin))
            }
        }
        is ClassicHost.ThreadWorkspace -> when (host.origin) {
            ClassicThreadOrigin.MAIN -> ClassicReduction(state.copy(host = ClassicHost.Main))
            ClassicThreadOrigin.CATALOG -> {
                val boardKey = state.catalogHostBoardKey
                    ?: state.tabs.firstOrNull { it.key == state.activeTabKey }?.boardKey
                if (boardKey != null) ClassicReduction(state.copy(host = ClassicHost.Catalog(boardKey)))
                else ClassicReduction(state.copy(host = ClassicHost.Main))
            }
            ClassicThreadOrigin.DEEP_LINK -> ClassicReduction(state.copy(host = ClassicHost.Main))
        }
        is ClassicHost.Catalog -> ClassicReduction(state.copy(host = ClassicHost.Main))
        ClassicHost.Main -> ClassicReduction(state, listOf(ClassicEffect.FinishApplication))
    }
}
