@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.TabReplyCount
import com.valoser.futacha.shared.classic.ThreadSnapshotSave
import com.valoser.futacha.shared.classic.isCompatTabProtected
import com.valoser.futacha.shared.classic.toThreadPage
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.site.CanonicalThreadUrl
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.mergeCompatReopenedTab
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadOrigin
import com.valoser.futacha.shared.classic.ClassicEvent
import com.valoser.futacha.shared.classic.ClassicEffect
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.classic.distinctCompatTabs
import com.valoser.futacha.shared.classic.prependCompatTab
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.classic.SelectorPresentation
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.site.siteThreadUrlOnBoard
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.reduceCompatibilityWorkspace
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.service.toThreadPage
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope

internal fun dispatchToshiakiEvent(
    requested: ClassicEvent, keepMixReturn: Boolean,
    appNavigation: ToshiakiAppNavigationState,
    catalogSelectorOpenRef: StateRef<Boolean>,
    appDialogs: ToshiakiAppDialogState,
    deleteCompatHistoryRows: suspend (List<ClassicHistoryEntry>) -> Unit,
    latestThreadScrollAnchors: MutableMap<String, ScrollAnchor>,
    launchStoreSafelyFn: (String, String?, suspend () -> Unit) -> Job,
    mixOverlayIdRef: StateRef<String?>,
    onExitApplication: () -> Unit,
    preferencesRef: StateRef<Map<String, String>>,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    store: ClassicStore,
    threadSelectorOpenRef: StateRef<Boolean>,
    undoneCloseBatchIds: MutableSet<String>,
) {
    var catalogExplicitOpen by appNavigation.catalogExplicitOpenState
    var catalogSelectorOpen by catalogSelectorOpenRef
    var deepLinkError by appDialogs.deepLinkErrorState
    fun launchStoreSafely(operation: String, userMessage: String? = null, block: suspend () -> Unit): Job = launchStoreSafelyFn(operation, userMessage, block)
    var mixOverlayId by mixOverlayIdRef
    var preferences by preferencesRef
    var scrollToBottomRequest by appNavigation.scrollToBottomRequestState
    var state by stateRef
    var threadSelectorOpen by threadSelectorOpenRef
    var workspaceRecord by appNavigation.workspaceRecordState

    val event = when (requested) {
        is ClassicEvent.CloseTab -> {
            if (preferences.isCompatTabProtected(requested.tabKey)) return
            requested
        }
        is ClassicEvent.CloseTabs -> {
            val keys = requested.tabKeys.filterNot(preferences::isCompatTabProtected).toSet()
            if (keys.isEmpty()) return
            requested.copy(tabKeys = keys)
        }
        else -> requested
    }
    mixOverlayId = toshiakiMixIdAfterNavigation(mixOverlayId, event, keepMixReturn)
    if (
        event == ClassicEvent.Back &&
        state.drawerPage == null &&
        state.selectorPresentation == SelectorPresentation.OVER
    ) {
        val activeSelectorOpen = when (state.host) {
            is ClassicHost.Catalog -> catalogSelectorOpen
            is ClassicHost.ThreadWorkspace -> threadSelectorOpen
            else -> false
        }
        if (activeSelectorOpen) {
            when (state.host) {
                is ClassicHost.Catalog -> catalogSelectorOpen = false
                is ClassicHost.ThreadWorkspace -> threadSelectorOpen = false
                else -> Unit
            }
            state = state.copy(selectorOpen = false)
            return
        }
        // selectorOpen is retained in the pure reducer for its Back-order
        // tests. Keep it synchronized with the active surface before the
        // reducer handles navigation; another surface may have been the
        // last one to toggle its independent selector.
        state = state.copy(selectorOpen = false)
    }
    if (event == ClassicEvent.UndoClose) {
        val batch = state.pendingClose ?: return
        undoneCloseBatchIds += batch.id
        // Do not expose the restored tab before SQLite has restored its draft. Doing
        // so lets Post read an empty draft during the small transaction/Flow window.
        state = state.copy(pendingClose = null)
        scope.launch {
            try {
                store.restoreClosedTabs(batch)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                state = state.copy(pendingClose = batch)
                deepLinkError = "タブを元に戻せませんでした: ${failure.message.orEmpty()}"
            }
        }
        return
    }
    val closingTabKeys = when (event) {
        is ClassicEvent.CloseTab -> setOf(event.tabKey)
        is ClassicEvent.CloseTabs -> event.tabKeys
        else -> emptySet()
    }
    if (closingTabKeys.isNotEmpty()) {
        state = state.copy(
            tabs = state.tabs.map { tab ->
                latestThreadScrollAnchors[tab.key]?.let { anchor -> tab.copy(scrollAnchor = anchor) } ?: tab
            }
        )
    }
    val closingTabUrls = state.tabs.filter { it.key in closingTabKeys }.map { it.canonicalUrl }.toSet()
    val reduction = reduceCompatibilityWorkspace(state, event)
    if (reduction.state.host is ClassicHost.Catalog &&
        (state.host != reduction.state.host || event is ClassicEvent.OpenCatalog)) {
        catalogExplicitOpen = event is ClassicEvent.OpenCatalog
    }
    state = reduction.state.copy(tabs = distinctCompatTabs(reduction.state.tabs))
    closingTabKeys.forEach(latestThreadScrollAnchors::remove)
    reduction.effects.forEach { effect ->
        when (effect) {
            is ClassicEffect.PersistActiveTab -> launchStoreSafely("active tab persistence") {
                store.selectTab(effect.tabKey)
            }
            is ClassicEffect.PersistCatalogHost -> launchStoreSafely("catalog host persistence") {
                val next = workspaceRecord.copy(
                    activeTabKey = state.activeTabKey,
                    catalogHostBoardKey = effect.boardKey,
                    generation = workspaceRecord.generation + 1L
                )
                workspaceRecord = next
                store.updateWorkspace(next)
            }
            is ClassicEffect.PersistClosedTabs -> {
                // The reducer's provisional batch. Undo may clear it (and queue the
                // restore) before this write returns; the durable batch must then
                // not bring the Undo notice back for a second restore.
                val provisionalCloseId = state.pendingClose?.id
                launchStoreSafely("closed tab persistence", "タブの保存に失敗しました") {
                    val persisted = store.closeTabs(
                        effect.tabKeys,
                        effect.nowEpochMillis,
                        effect.finalScrollAnchors,
                        closedBy = com.valoser.futacha.shared.mode.ExperienceProfile.TOSHIAKI_COMPAT.persistedValue
                    )
                    if (persisted == null) return@launchStoreSafely
                    if (provisionalCloseId != null && undoneCloseBatchIds.remove(provisionalCloseId)) {
                        // Undo wins even when its restore reached the store first.
                        if (store.tabs.first().none { it.key in effect.tabKeys }) {
                            store.restoreClosedTabs(persisted)
                        }
                    } else if (state.pendingClose?.id == provisionalCloseId) {
                        state = state.copy(pendingClose = persisted)
                    }
                    // Optional link (review 2026-11-11, off by default): closing a tab also deletes its history.
                    if (toshiakiTabCloseDeletesHistory(store.preferences.first()) && closingTabUrls.isNotEmpty()) {
                        deleteCompatHistoryRows(toshiakiHistoryRowsForClosedTabs(closingTabUrls, store.history.first()))
                    }
                }
            }
            is ClassicEffect.RestoreClosedTabs -> launchStoreSafely("closed tab restore") {
                store.restoreClosedTabs(effect.batch)
            }
            is ClassicEffect.FinishApplication -> onExitApplication()
            ClassicEffect.HideIme -> Unit
            is ClassicEffect.ScrollTabToBottom -> {
                scrollToBottomRequest = effect.tabKey to Clock.System.now().toEpochMilliseconds()
            }
        }
    }

}

internal fun openToshiakiHistory(
    entry: ClassicHistoryEntry,
    closeDrawerForNavigation: () -> Unit,
    appDialogs: ToshiakiAppDialogState,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    optimisticOpenTabs: LinkedHashMap<String, ClassicTab>,
    restoreOptimisticTab: (String, List<ClassicTab>) -> Unit,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    store: ClassicStore,
) {
    var deepLinkError by appDialogs.deepLinkErrorState
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false) = dispatchFn(requested, keepMixReturn)
    var state by stateRef

    val now = Clock.System.now().toEpochMilliseconds()
    val tab = ClassicTab(
        key = compatTabKey(entry.canonicalUrl),
        canonicalUrl = entry.canonicalUrl,
        originalUrl = entry.originalUrl,
        boardKey = entry.boardKey,
        boardName = entry.boardName,
        threadNo = entry.threadNo,
        title = entry.title,
        thumbnailUrl = entry.thumbnailUrl,
        replyCount = entry.replyCount,
        insertedAtEpochMillis = now,
        contentUpdatedAtEpochMillis = entry.contentUpdatedAtEpochMillis,
        scrollAnchor = entry.scrollAnchor
    )
    val origin = when (val host = state.host) {
        ClassicHost.Main -> ClassicThreadOrigin.MAIN
        is ClassicHost.Catalog -> ClassicThreadOrigin.CATALOG
        is ClassicHost.ThreadWorkspace -> host.origin
        else -> ClassicThreadOrigin.MAIN
    }
    val previousTabs = state.tabs
    // An already open tab keeps its favourite, read count and dead state.
    val durableTab = mergeCompatReopenedTab(previousTabs.firstOrNull { it.key == tab.key }, tab)
    // Until openTab commits, store emissions must neither drop this tab nor
    // select the previous thread (which would record a visit to it).
    optimisticOpenTabs[tab.key] = durableTab
    state = state.copy(tabs = previousTabs.prependCompatTab(durableTab))
    // Close the logical surface and navigate immediately. The history
    // write is persistence, not a prerequisite for rendering the thread;
    // waiting for SQLite here made a drawer tap look dead on devices where
    // the compatibility database was briefly busy.
    closeDrawerForNavigation()
    dispatch(ClassicEvent.OpenThread(tab.key, origin))
    scope.launch {
        try {
            // Merge onto the stored tab at write time: the UI copy can lag.
            val stored = store.tabs.first().firstOrNull { it.key == tab.key }
            store.openTab(mergeCompatReopenedTab(stored, tab), entry)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            restoreOptimisticTab(tab.key, previousTabs)
            deepLinkError = "履歴のスレッドを開けませんでした: ${failure.message.orEmpty()}"
            Logger.e("CompatibilityApp", "Failed to open history thread", failure)
        } finally {
            optimisticOpenTabs.remove(tab.key)
        }
    }

}

internal fun openToshiakiCanonicalThread(
    parsed: CanonicalThreadUrl, board: ClassicBoard, origin: ClassicThreadOrigin, title: String?, keepMixReturn: Boolean, onOpened: (() -> Unit)?,
    appDialogs: ToshiakiAppDialogState,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    restoreOptimisticTab: (String, List<ClassicTab>) -> Unit,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    store: ClassicStore,
) {
    var deepLinkError by appDialogs.deepLinkErrorState
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false) = dispatchFn(requested, keepMixReturn)
    var state by stateRef

    val now = Clock.System.now().toEpochMilliseconds()
    val tab = ClassicTab(
        key = compatTabKey(parsed.canonicalUrl),
        canonicalUrl = parsed.canonicalUrl,
        originalUrl = parsed.canonicalUrl,
        boardKey = board.key,
        boardName = board.name,
        threadNo = parsed.threadNo,
        title = title?.takeIf { it.isNotBlank() } ?: "No.${parsed.threadNo}",
        insertedAtEpochMillis = now,
        contentUpdatedAtEpochMillis = now
    )
    val entry = ClassicHistoryEntry(
        canonicalUrl = tab.canonicalUrl,
        originalUrl = tab.originalUrl,
        boardKey = tab.boardKey,
        boardName = tab.boardName,
        threadNo = tab.threadNo,
        title = tab.title,
        contentUpdatedAtEpochMillis = now
    )
    val previousTabs = state.tabs
    val durableTab = mergeCompatReopenedTab(previousTabs.firstOrNull { it.key == tab.key }, tab)
    state = state.copy(tabs = previousTabs.prependCompatTab(durableTab))
    scope.launch {
        // A deep link may introduce a board at the same time as its first
        // tab.  The Android store enforces compat_tab.board_key as a
        // foreign key, so the board must be committed before the tab.
        // Keeping both writes in this coroutine also removes the race that
        // used to crash when "追加して開く" was tapped on a new board.
        try {
            store.upsertBoard(board)
            val stored = store.tabs.first().firstOrNull { it.key == tab.key }
            store.openTab(mergeCompatReopenedTab(stored, tab), entry)
            dispatch(ClassicEvent.OpenThread(tab.key, origin), keepMixReturn = keepMixReturn)
            onOpened?.invoke()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            restoreOptimisticTab(tab.key, previousTabs)
            deepLinkError = "スレッドを開けませんでした: ${failure.message.orEmpty()}"
            Logger.e("CompatibilityApp", "Failed to open deep-linked thread", failure)
        }
    }

}

internal fun openToshiakiSavedThread(
    saved: SavedThread,
    boardsRef: StateRef<List<ClassicBoard>>,
    appDialogs: ToshiakiAppDialogState,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    fileSystem: FileSystem?,
    savedThreadRepository: SavedThreadRepository?,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    store: ClassicStore,
) {
    var boards by boardsRef
    var deepLinkError by appDialogs.deepLinkErrorState
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false) = dispatchFn(requested, keepMixReturn)
    var state by stateRef

    val repositoryForSavedThread = savedThreadRepository
    val fs = fileSystem
    if (repositoryForSavedThread == null || fs == null) {
        deepLinkError = "保存済みスレッドの保存先を利用できません"
        return
    }
    scope.launch {
        try {
            val metadata = repositoryForSavedThread
                .loadThreadMetadata(saved.threadId, saved.boardId)
                .getOrThrow()
            val rawUrl = siteThreadUrlOnBoard(metadata.boardUrl, metadata.threadId)
            val parsed = canonicalizeSiteThreadUrlAsLegacy(rawUrl)
                ?: error("保存済みスレッドのURLを復元できませんでした")
            val board = boards.firstOrNull { it.canonicalUrl == parsed.canonicalBoardUrl }
                ?: ClassicBoard(
                    key = compatBoardKey(parsed.canonicalBoardUrl),
                    name = metadata.boardName.ifBlank { parsed.boardPath.substringAfterLast('/') },
                    canonicalUrl = parsed.canonicalBoardUrl,
                    originalUrl = metadata.boardUrl,
                    sortOrder = boards.size
                ).also { store.upsertBoard(it) }
            val now = Clock.System.now().toEpochMilliseconds()
            val tab = ClassicTab(
                key = compatTabKey(parsed.canonicalUrl),
                canonicalUrl = parsed.canonicalUrl,
                originalUrl = parsed.canonicalUrl,
                boardKey = board.key,
                boardName = metadata.boardName.ifBlank { board.name },
                threadNo = metadata.threadId,
                title = metadata.title,
                // The reply count leaves out the opening post (as everywhere else); what is saved is what was read.
                replyCount = (metadata.posts.size - 1).coerceAtLeast(0),
                checkedReplyCount = (metadata.posts.size - 1).coerceAtLeast(0),
                insertedAtEpochMillis = now,
                contentUpdatedAtEpochMillis = metadata.savedAt
            )
            // Converting every saved post (and resolving its local media
            // paths) is not UI work; keep both steps off the main thread.
            val snapshot = withContext(AppDispatchers.parsing) {
                metadata.toThreadPage(
                    fileSystem = fs,
                    baseDirectory = MANUAL_SAVE_DIRECTORY
                ).toCompatThreadSnapshot(tab.key, metadata.savedAt)
            }
            // A retained fresher cache gets the saved local media (E-4).
            val snapshotChoice = com.valoser.futacha.shared.classic.chooseCompatSavedThreadSnapshot(
                store.loadThreadSnapshot(tab.key), snapshot
            )
            val mergedTab = mergeCompatReopenedTab(store.tabs.first().firstOrNull { it.key == tab.key }, tab)
            store.openTab(
                mergedTab,
                ClassicHistoryEntry(
                    canonicalUrl = tab.canonicalUrl,
                    originalUrl = tab.originalUrl,
                    boardKey = tab.boardKey,
                    boardName = tab.boardName,
                    threadNo = tab.threadNo,
                    title = tab.title,
                    replyCount = tab.replyCount,
                    contentUpdatedAtEpochMillis = now
                )
            )
            // The Android store validates snapshot ownership against the
            // tab table. Persist the tab first; saving the snapshot before
            // openTab() caused saved-thread launches to fail with
            // "Unknown compatibility tab" on real databases (#29).
            // The tab keeps the replies it was opened with (2026-12-15: the save wrote the number of posts, one more).
            if (snapshotChoice.needsSave) when (store.saveThreadSnapshot(snapshotChoice.snapshot, TabReplyCount.Kept)) {
                is ThreadSnapshotSave.Saved -> Unit
                // A fresher body is stored: the tab points to it, and the thread opens on it.
                is ThreadSnapshotSave.Stale -> Unit
            }
            val durableTab = mergeCompatReopenedTab(
                state.tabs.firstOrNull { it.key == tab.key }, mergedTab
            )
            state = state.copy(tabs = state.tabs.prependCompatTab(durableTab))
            dispatch(ClassicEvent.OpenThread(tab.key, ClassicThreadOrigin.MAIN))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            deepLinkError = "保存済みスレッドを開けませんでした: ${error.message.orEmpty()}"
        }
    }

}

internal fun openToshiakiMhtThread(
    opened: com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtOpened,
    boardsRef: StateRef<List<ClassicBoard>>,
    appDialogs: ToshiakiAppDialogState,
    dispatchFn: (ClassicEvent, Boolean) -> Unit,
    scope: CoroutineScope,
    stateRef: StateRef<ClassicWorkspaceState>,
    store: ClassicStore,
) {
    var boards by boardsRef
    var deepLinkError by appDialogs.deepLinkErrorState
    fun dispatch(requested: ClassicEvent, keepMixReturn: Boolean = false) = dispatchFn(requested, keepMixReturn)
    var state by stateRef

    scope.launch {
        try {
            val thread = opened.thread
            val rawUrl = thread.threadUrl
                ?: thread.boardUrl?.let { siteThreadUrlOnBoard(it, thread.threadId) }
                ?: error("スレッドのURLがファイルにありません")
            val parsed = canonicalizeSiteThreadUrlAsLegacy(rawUrl)
                ?: error("スレッドのURLを復元できませんでした")
            // The file's own thread number and its address must agree: the tab is named by the address.
            if (parsed.threadNo != thread.threadId) error("スレッド番号がURLと一致しません")
            val boardName = thread.boardName.orEmpty()
            val board = boards.firstOrNull { it.canonicalUrl == parsed.canonicalBoardUrl }
                ?: ClassicBoard(
                    key = compatBoardKey(parsed.canonicalBoardUrl),
                    name = boardName.ifBlank { parsed.boardPath.substringAfterLast('/') },
                    canonicalUrl = parsed.canonicalBoardUrl,
                    originalUrl = thread.boardUrl ?: parsed.canonicalBoardUrl,
                    sortOrder = boards.size
                ).also { store.upsertBoard(it) }
            val now = Clock.System.now().toEpochMilliseconds()
            val savedAt = thread.savedAtMillis?.takeIf { it > 0L }
            val tab = ClassicTab(
                key = compatTabKey(parsed.canonicalUrl),
                canonicalUrl = parsed.canonicalUrl,
                originalUrl = parsed.canonicalUrl,
                boardKey = board.key,
                boardName = boardName.ifBlank { board.name },
                threadNo = thread.threadId,
                title = thread.title,
                // The reply count leaves out the opening post (as everywhere else); what is in the file is what was read.
                replyCount = (opened.page.posts.size - 1).coerceAtLeast(0),
                checkedReplyCount = (opened.page.posts.size - 1).coerceAtLeast(0),
                insertedAtEpochMillis = now,
                // When the file was saved, not now: a body fetched after that is fresher and must not be replaced by it.
                contentUpdatedAtEpochMillis = savedAt ?: now
            )
            val snapshot = withContext(AppDispatchers.parsing) {
                opened.page.toCompatThreadSnapshot(tab.key, savedAt ?: 1L)
            }
            val snapshotChoice = com.valoser.futacha.shared.classic.chooseCompatSavedThreadSnapshot(
                store.loadThreadSnapshot(tab.key), snapshot
            )
            val mergedTab = mergeCompatReopenedTab(store.tabs.first().firstOrNull { it.key == tab.key }, tab)
            store.openTab(
                mergedTab,
                ClassicHistoryEntry(
                    canonicalUrl = tab.canonicalUrl,
                    originalUrl = tab.originalUrl,
                    boardKey = tab.boardKey,
                    boardName = tab.boardName,
                    threadNo = tab.threadNo,
                    title = tab.title,
                    replyCount = tab.replyCount,
                    contentUpdatedAtEpochMillis = now
                )
            )
            // The tab must exist before its snapshot (see openSavedThread); it keeps the replies it was opened with.
            if (snapshotChoice.needsSave) when (store.saveThreadSnapshot(snapshotChoice.snapshot, TabReplyCount.Kept)) {
                is ThreadSnapshotSave.Saved -> Unit
                // A fresher body is stored: the tab points to it, and the thread opens on it.
                is ThreadSnapshotSave.Stale -> Unit
            }
            val durableTab = mergeCompatReopenedTab(
                state.tabs.firstOrNull { it.key == tab.key }, mergedTab
            )
            state = state.copy(tabs = state.tabs.prependCompatTab(durableTab))
            dispatch(ClassicEvent.OpenThread(tab.key, ClassicThreadOrigin.MAIN))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            deepLinkError = "MHTファイルを開けませんでした: ${error.message.orEmpty()}"
        }
    }

}
