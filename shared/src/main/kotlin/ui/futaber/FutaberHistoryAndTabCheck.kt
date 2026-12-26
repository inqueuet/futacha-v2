@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valoser.futacha.shared.util.BoundedSavedText
import com.valoser.futacha.shared.repo.aimoge.withAimogeAutomaticFetch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.CLASSIC_FOREGROUND_TICK_MILLIS
import com.valoser.futacha.shared.classic.CLASSIC_WATCH_EXTERNAL_KEY
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicWatchResult
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.refreshSharedFeatures
import com.valoser.futacha.shared.classic.sharedFeatureRefreshEnabled
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.boards.HistoryArchiveAction
import com.valoser.futacha.shared.ui.board.boards.HistoryArchiveActionDialog
import com.valoser.futacha.shared.ui.board.boards.HistoryExportSelectionDialog
import com.valoser.futacha.shared.ui.board.boards.HistoryImportErrorDialog
import com.valoser.futacha.shared.ui.board.boards.HistoryImportLoadingDialog
import com.valoser.futacha.shared.ui.board.boards.HistoryImportSelectionDialog
import com.valoser.futacha.shared.ui.board.boards.HistoryImportSelectionState
import com.valoser.futacha.shared.ui.board.boards.LatestOnlyLoad
import com.valoser.futacha.shared.ui.board.boards.buildBoardManagementHistoryArchiveFailureMessage
import com.valoser.futacha.shared.ui.board.enqueueViewedThreadArchiveReport
import com.valoser.futacha.shared.ui.board.boards.loadHistoryImportSelectionState
import com.valoser.futacha.shared.ui.clearHistory
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiExternalWatcher
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiExternalWatcherEntry
import com.valoser.futacha.shared.ui.toshiaki.PatrolResults
import com.valoser.futacha.shared.ui.toshiaki.ShownPatrolResult
import com.valoser.futacha.shared.ui.toshiaki.rememberPatrolResults
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiForegroundLifecycleEffect
import com.valoser.futacha.shared.util.isCompatWifiConnected
import com.valoser.futacha.shared.ui.toshiaki.rememberCompatExternalWatcher
import com.valoser.futacha.shared.ui.exportAllFutachaHistoryArchive
import com.valoser.futacha.shared.ui.exportSelectedFutachaHistoryArchive
import com.valoser.futacha.shared.ui.FutachaHistoryImportPick
import com.valoser.futacha.shared.ui.importLatestFutachaHistoryArchive
import com.valoser.futacha.shared.ui.isMockBoard
import com.valoser.futacha.shared.ui.loadLatestFutachaHistoryArchivePreview
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.futaber.futaberCompatThreadUrl
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey
import com.valoser.futacha.shared.util.fieldEdit
import com.valoser.futacha.shared.util.launchAlwaysCleaning

/*
 * The ふたばー風 mode's batches B4 (history and tabs) and B5 (patrol and the outside services) of the 3-mode feature
 * parity: ふたちゃ's history archive, "全件削除" of the history, a check of every tab, the patrol while this mode is on
 * screen, the external にじろぐ and "閲覧スレ通知". Everything but "閲覧スレ通知" sits behind an extension switch that is
 * off by default (設定 → 拡張機能); none of it sends analytics.
 */

private const val FUTABER_HISTORY_AND_TAB_CHECK_TAG = "FutaberHistoryAndTabCheck"

// ---- The history band's tools (H04 and "全件削除") ----

/** The history band's extra chips; a null one is not shown. */
internal class FutaberHistoryTools(
    val onClearAll: (() -> Unit)? = null,
    val onOpenArchive: (() -> Unit)? = null
)

internal sealed interface FutaberHistoryDialog {
    data object ConfirmClear : FutaberHistoryDialog
    data object ArchiveChooser : FutaberHistoryDialog
    data class ArchiveAction(val action: HistoryArchiveAction) : FutaberHistoryDialog
    data class ExportSelection(val history: List<ThreadHistoryEntry>) : FutaberHistoryDialog
    data class Import(val state: HistoryImportSelectionState) : FutaberHistoryDialog
}

/** What the person is told about an import here: the rows come back, the saved bodies open in ふたちゃ. */
internal const val FUTABER_HISTORY_IMPORT_NOTICE =
    "ふたばー風では履歴の一覧が戻ります。アーカイブに入っていたスレッドの本文は、ふたちゃで開けます。"

internal const val FUTABER_HISTORY_CLEAR_CONFIRMATION =
    "閲覧履歴をすべて削除しますか？\n" +
        "ふたちゃ・としあき(仮)の履歴、自分の書き込みの記録、自動保存したコピーも消えます。" +
        "タブ・お気に入り・保存箱は消えません（履歴の無いタブは、履歴が戻るまで表示されません）。"

internal const val FUTABER_HISTORY_CLEARED_NOTICE = "履歴をすべて削除しました"
internal const val FUTABER_HISTORY_CLEARED_PARTIAL_NOTICE = "履歴を削除しました。自動保存したコピーの一部は削除できませんでした"

/** The import's result line, with what this mode can and cannot open afterwards. */
internal fun futaberHistoryImportMessage(message: String): String =
    if (message.startsWith("履歴アーカイブを読み込みました")) "$message。$FUTABER_HISTORY_IMPORT_NOTICE" else message

internal const val FUTABER_HISTORY_BUSY_NOTICE = "履歴の処理中です。終わってからもう一度お試しください"

/**
 * The history archive (ふたちゃ's own: a fixed folder of the app, no file picker) and "全件削除", run on the screen's
 * scope; each result is one line for [onMessage]. Only one of them runs at a time.
 */
@Stable
internal class FutaberHistoryController(private val scope: com.valoser.futacha.shared.ui.LastingWork, private val stateStore: AppStateStore) {
    /** The open dialog and the load it waits for, owned together (see [DialogWithLoad]). */
    private val dialogs = com.valoser.futacha.shared.ui.board.boards.DialogWithLoad<FutaberHistoryDialog>()
    val dialog: FutaberHistoryDialog? get() = dialogs.shown
    var running by mutableStateOf(false)
        private set
    internal var fileSystem: FileSystem? = null
    internal var autoSavedThreadRepository: SavedThreadRepository? = null
    internal var savedRepository: SavedThreadRepository? = null
    internal var importedHistoryRepository: SavedThreadRepository? = null
    internal var compatibilityStore: ClassicStore? = null
    internal var appVersion: String? = null
    internal var onMessage: (String) -> Unit = {}

    /** Where the exported rows' saved bodies are copied from: every place "全件削除" purges, and the saved threads. */
    private val sources: com.valoser.futacha.shared.ui.HistoryArchiveSources
        get() = com.valoser.futacha.shared.ui.HistoryArchiveSources.of(autoSavedThreadRepository, savedRepository, importedHistoryRepository)

    fun openArchive() { if (!running) dialogs.show(FutaberHistoryDialog.ArchiveChooser) }
    fun openClear() { if (!running) dialogs.show(FutaberHistoryDialog.ConfirmClear) }
    fun openArchiveAction(action: HistoryArchiveAction) = dialogs.show(FutaberHistoryDialog.ArchiveAction(action))
    fun dismiss() = dialogs.dismiss()

    fun exportAll() = run("エクスポート") {
        exportAllFutachaHistoryArchive(stateStore, fileSystem, sources, appVersion)
    }

    fun openExportSelection() {
        // The dialog pressed stays while the history is read.
        dialogs.showAfter(
            scope = scope.asScope,
            waiting = dialogs.shown,
            load = { com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { stateStore.readHistory() } },
            result = { read ->
                read.fold(
                    onSuccess = { history -> FutaberHistoryDialog.ExportSelection(history) },
                    onFailure = { failure ->
                        onMessage(buildBoardManagementHistoryArchiveFailureMessage("エクスポート", failure))
                        null
                    }
                )
            }
        )
    }

    fun exportSelected(entries: List<ThreadHistoryEntry>) = run("エクスポート") {
        exportSelectedFutachaHistoryArchive(stateStore, fileSystem, sources, appVersion, entries)
    }

    fun importAll() = run("インポート") { futaberHistoryImportMessage(importLatest(null)) }

    fun openImportSelection() {
        dialogs.showAfter(
            scope = scope.asScope,
            waiting = FutaberHistoryDialog.Import(HistoryImportSelectionState.Loading),
            load = { loadHistoryImportSelectionState { loadLatestFutachaHistoryArchivePreview(stateStore, fileSystem, importPick) } },
            result = { FutaberHistoryDialog.Import(it) }
        )
    }

    fun importSelected(snapshotIds: Set<String>) = run("インポート") { futaberHistoryImportMessage(importLatest(snapshotIds)) }

    private suspend fun importLatest(snapshotIds: Set<String>?): String = importLatestFutachaHistoryArchive(
        stateStore = stateStore,
        fileSystem = fileSystem,
        destinationRepository = importedHistoryRepository,
        selectedSnapshotIds = snapshotIds,
        // The archive the dialog showed (null for 全件).
        archiveDirectory = snapshotIds?.let { importPick.previewedArchiveDirectory }
    )

    private val importPick = FutachaHistoryImportPick()

    /** "全件削除": what ふたちゃ's "全て削除する" does (the other modes' rows, the own-post records, the saved copies). */
    fun clearAll() = run("削除") {
        when (
            val cleared = clearHistory(
                stateStore = stateStore,
                autoSavedThreadRepository = autoSavedThreadRepository,
                importedHistoryRepository = importedHistoryRepository,
                compatibilityStore = compatibilityStore,
                onSkippedThreadsCleared = {},
            )
        ) {
            com.valoser.futacha.shared.ui.HistoryDeletion.Done -> FUTABER_HISTORY_CLEARED_NOTICE
            com.valoser.futacha.shared.ui.HistoryDeletion.NotWritten -> com.valoser.futacha.shared.ui.HISTORY_DELETION_NOT_WRITTEN_MESSAGE
            is com.valoser.futacha.shared.ui.HistoryDeletion.SavedCopiesLeft -> {
                cleared.failures.forEach {
                    Logger.e(FUTABER_HISTORY_AND_TAB_CHECK_TAG, "Failed to delete an auto-saved copy while clearing the history", it)
                }
                FUTABER_HISTORY_CLEARED_PARTIAL_NOTICE
            }
        }
    }

    private fun run(actionLabel: String, @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> String) {
        dialogs.dismiss()
        // Said, not dropped without a word (re-audit L7: "全件削除" and the AI's command did nothing while an export or an
        // import ran).
        if (running) {
            onMessage(FUTABER_HISTORY_BUSY_NOTICE)
            return
        }
        running = true
        scope.launchAlwaysCleaning(cleanUp = { running = false }) {
            val message = try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.e(FUTABER_HISTORY_AND_TAB_CHECK_TAG, "History $actionLabel failed", failure)
                buildBoardManagementHistoryArchiveFailureMessage(actionLabel, failure)
            }
            if (message.isNotBlank()) onMessage(message)
        }
    }
}

@Composable
internal fun rememberFutaberHistoryController(
    stateStore: AppStateStore,
    fileSystem: FileSystem?,
    autoSavedThreadRepository: SavedThreadRepository?,
    savedRepository: SavedThreadRepository?,
    compatibilityStore: ClassicStore?,
    appVersion: String,
    onMessage: (String) -> Unit
): FutaberHistoryController {
    // Its exports, imports and deletes are asked by the person: they run on lasting work, not the page's scope.
    val scope = com.valoser.futacha.shared.ui.rememberLastingWork()
    val controller = remember(stateStore, scope) { FutaberHistoryController(scope, stateStore) }
    val imported = remember(fileSystem) { com.valoser.futacha.shared.ui.buildImportedHistoryRepository(fileSystem) }
    SideEffect {
        controller.fileSystem = fileSystem
        controller.autoSavedThreadRepository = autoSavedThreadRepository
        controller.savedRepository = savedRepository
        controller.importedHistoryRepository = imported
        controller.compatibilityStore = compatibilityStore
        controller.appVersion = appVersion
        controller.onMessage = onMessage
    }
    return controller
}

/** The band's chips for the switches that are on (and nothing at all with both off). */
internal fun futaberHistoryTools(
    controller: FutaberHistoryController,
    clearEnabled: Boolean,
    archiveEnabled: Boolean
): FutaberHistoryTools = FutaberHistoryTools(
    onClearAll = if (clearEnabled) controller::openClear else null,
    onOpenArchive = if (archiveEnabled) controller::openArchive else null
)

/** The dialogs of [controller]. */
@Composable
internal fun FutaberHistoryDialogs(controller: FutaberHistoryController) {
    val colors = LocalFutaberColors.current
    when (val dialog = controller.dialog) {
        null -> Unit
        FutaberHistoryDialog.ConfirmClear -> FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = controller::dismiss,
            modifier = Modifier.testTag("futaber-history-clear-dialog"),
            containerColor = colors.bar,
            titleContentColor = colors.body,
            textContentColor = colors.body,
            title = { Text("履歴の全件削除") },
            text = { Text(FUTABER_HISTORY_CLEAR_CONFIRMATION) },
            confirmButton = {
                TextButton(onClick = controller::clearAll, modifier = Modifier.testTag("futaber-history-clear-confirm")) {
                    Text("すべて削除する", color = colors.link)
                }
            },
            dismissButton = { TextButton(onClick = controller::dismiss) { Text("キャンセル", color = colors.link) } }
        ) }
        FutaberHistoryDialog.ArchiveChooser -> FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = controller::dismiss,
            modifier = Modifier.testTag("futaber-history-archive-chooser"),
            containerColor = colors.bar,
            titleContentColor = colors.body,
            textContentColor = colors.body,
            title = { Text("履歴のエクスポート／インポート") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("ふたちゃと同じ履歴アーカイブを、アプリ内の決まった場所に書き出し・読み込みます。")
                    Text(FUTABER_HISTORY_IMPORT_NOTICE)
                    TextButton(
                        onClick = { controller.openArchiveAction(HistoryArchiveAction.Export) },
                        modifier = Modifier.testTag("futaber-history-archive-export")
                    ) { Text("エクスポート…", color = colors.link) }
                    TextButton(
                        onClick = { controller.openArchiveAction(HistoryArchiveAction.Import) },
                        modifier = Modifier.testTag("futaber-history-archive-import")
                    ) { Text("インポート…", color = colors.link) }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = controller::dismiss) { Text("閉じる", color = colors.link) } }
        ) }
        is FutaberHistoryDialog.ArchiveAction -> HistoryArchiveActionDialog(
            action = dialog.action,
            onDismiss = controller::dismiss,
            onAllClick = { if (dialog.action == HistoryArchiveAction.Export) controller.exportAll() else controller.importAll() },
            // Clearing is the band's own "全件削除".
            onExportThenClearClick = null,
            onSelectedClick = {
                if (dialog.action == HistoryArchiveAction.Export) controller.openExportSelection() else controller.openImportSelection()
            }
        )
        is FutaberHistoryDialog.ExportSelection -> HistoryExportSelectionDialog(
            history = dialog.history,
            onDismiss = controller::dismiss,
            onExport = controller::exportSelected
        )
        is FutaberHistoryDialog.Import -> when (val state = dialog.state) {
            HistoryImportSelectionState.Hidden -> Unit
            HistoryImportSelectionState.Loading -> HistoryImportLoadingDialog(onDismiss = controller::dismiss)
            is HistoryImportSelectionState.Error -> HistoryImportErrorDialog(
                message = state.message, onDismiss = controller::dismiss
            )
            is HistoryImportSelectionState.Ready -> HistoryImportSelectionDialog(
                preview = state.preview,
                onDismiss = controller::dismiss,
                onImport = controller::importSelected
            )
        }
    }
}

// ---- H08: a check of every tab ----

/** Its own cursor file: a partial list must not move the cursor of the history refresh. */
internal const val FUTABER_TAB_CHECK_CURSOR_NAMESPACE = "futaber_tabs"
private const val FUTABER_TAB_CHECK_TIMEOUT_MILLIS = 120_000L
private const val FUTABER_TAB_CHECK_RUN_BUDGET_MILLIS = 100_000L
private const val FUTABER_TAB_CHECK_THREAD_TIMEOUT_MILLIS = 10_000L

internal const val FUTABER_TAB_CHECK_NONE_NOTICE = "確認できるタブはありません（落ちたスレとチュートリアル板のタブは確認しません）"
internal const val FUTABER_TAB_CHECK_BUSY_NOTICE = "履歴の更新かタブの確認が実行中です。終わってからもう一度お試しください"
internal const val FUTABER_TAB_CHECK_TIMEOUT_NOTICE = "タブの確認が時間内に終わりませんでした。確認できた分は反映されています"
internal const val FUTABER_TAB_CHECK_RUNNING_NOTICE = "タブを確認しています…"

/**
 * The history rows of the tabs to check: a tab whose thread has a row, on a registered board that is read from the
 * server (the tutorial board's threads never fall), and that is not already known to have fallen.
 */
internal fun futaberTabCheckTargets(
    tabs: List<FutaberTabKey>,
    history: List<ThreadHistoryEntry>,
    boards: List<BoardSummary>
): List<ThreadHistoryEntry> = tabs.mapNotNull { key ->
    val board = boards.firstOrNull { it.id == key.boardId } ?: return@mapNotNull null
    if (board.isMockBoard()) return@mapNotNull null
    findFutaberHistoryEntry(history, board, key.threadId)?.takeUnless { it.isAutoRefreshDisabled }
}.distinctBy { it.boardId to it.threadId }

internal data class FutaberTabCheckOutcome(val checked: Int, val newlyFallen: Int, val failed: Int, val notReached: Int)

/** How many of [targets] were found fallen in [after] (the history once the check wrote it). */
internal fun futaberTabCheckOutcome(
    targets: List<ThreadHistoryEntry>,
    after: List<ThreadHistoryEntry>,
    result: HistoryRefresher.RefreshResult
): FutaberTabCheckOutcome = FutaberTabCheckOutcome(
    checked = (targets.size - result.notReached).coerceAtLeast(0),
    newlyFallen = targets.count { target ->
        after.any { it.boardId == target.boardId && it.threadId == target.threadId && it.isAutoRefreshDisabled }
    },
    failed = result.failedThreads.coerceIn(0, targets.size),
    notReached = result.notReached.coerceIn(0, targets.size)
)

internal fun futaberTabCheckMessage(outcome: FutaberTabCheckOutcome): String = buildString {
    append("タブを${outcome.checked}件確認しました")
    append(if (outcome.newlyFallen > 0) "（落ちたスレ ${outcome.newlyFallen}件）" else "（落ちたスレはありません）")
    val unknown = outcome.failed + outcome.notReached
    if (unknown > 0) append("。${unknown}件は確認できませんでした")
}

/**
 * "全タブを確認": the threads of the tabs are read once with the history refresh (no auto-save), which writes reply
 * counts and the fallen mark into the shared history, so the tab strip shows "落ち" by itself. Its own refresher keeps its
 * own cursor; a refresh already running anywhere in the app ([HistoryRefresher.RefreshAlreadyRunningException]) is told.
 */
@Stable
internal class FutaberTabChecker(
    private val scope: CoroutineScope,
    private val stateStore: AppStateStore,
    private val refresher: HistoryRefresher
) {
    var running by mutableStateOf(false)
        private set

    fun check(
        targets: List<ThreadHistoryEntry>,
        boards: List<BoardSummary>,
        /** F-B4 E2: called with the history once the check wrote it (not after a time-out or a failure). */
        onChecked: ((List<ThreadHistoryEntry>) -> Unit)? = null,
        onMessage: (String) -> Unit
    ) {
        if (running) {
            onMessage(FUTABER_TAB_CHECK_BUSY_NOTICE)
            return
        }
        if (targets.isEmpty()) {
            onMessage(FUTABER_TAB_CHECK_NONE_NOTICE)
            return
        }
        running = true
        onMessage(FUTABER_TAB_CHECK_RUNNING_NOTICE)
        scope.launchAlwaysCleaning(cleanUp = { running = false }) {
            val message = try {
                val completed = withSilenceLimitOrNull(FUTABER_TAB_CHECK_TIMEOUT_MILLIS) {
                    refresher.refresh(
                        boardsSnapshot = boards,
                        historySnapshot = targets,
                        autoSaveBudgetMillis = 0L,
                        maxAutoSavesPerRun = 0,
                        threadFetchTimeoutMillisOverride = FUTABER_TAB_CHECK_THREAD_TIMEOUT_MILLIS,
                        runBudgetMillis = FUTABER_TAB_CHECK_RUN_BUDGET_MILLIS
                    )
                }
                if (completed == null) {
                    FUTABER_TAB_CHECK_TIMEOUT_NOTICE
                } else {
                    val after = stateStore.readHistory()
                    onChecked?.invoke(after)
                    futaberTabCheckMessage(futaberTabCheckOutcome(targets, after, completed))
                }
            } catch (busy: HistoryRefresher.RefreshAlreadyRunningException) {
                FUTABER_TAB_CHECK_BUSY_NOTICE
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.e(FUTABER_HISTORY_AND_TAB_CHECK_TAG, "The tab check failed", failure)
                "タブを確認できませんでした：" + futaberFriendlyLoadError(failure, "スレッド", "通信を確認してください")
            }
            onMessage(message)
        }
    }
}

@Composable
internal fun rememberFutaberTabChecker(stateStore: AppStateStore, repository: BoardRepository): FutaberTabChecker {
    val scope = rememberCoroutineScope()
    return remember(stateStore, repository, scope) {
        FutaberTabChecker(
            scope, stateStore,
            HistoryRefresher(
                stateStore = stateStore,
                repository = repository,
                dispatcher = AppDispatchers.io,
                maxConcurrency = 2,
                cursorNamespace = FUTABER_TAB_CHECK_CURSOR_NAMESPACE
            )
        )
    }
}

/** The tab sheet's item (with the extension "まとめて閉じる時…" on), after the items that were there. */
internal fun futaberTabCheckAction(
    enabled: Boolean,
    checker: FutaberTabChecker,
    onCheck: () -> Unit
): FutaberPostAction? = if (!enabled) null else FutaberPostAction(
    "tab-check-all", if (checker.running) "全タブを確認（実行中）" else "全タブを確認", enabled = !checker.running, extra = true
) { onCheck() }

/** F-B4 E2: the tabs among [keys] whose thread [history] now marks as fallen. */
internal fun futaberFallenTabKeys(keys: List<FutaberTabKey>, history: List<ThreadHistoryEntry>): Set<FutaberTabKey> =
    futaberTabViews(keys, history).filter { it.fallen }.mapTo(HashSet()) { it.key }

/** F-B4 E2: the tab sheet's item that checks every tab and then closes the ones found fallen. */
internal fun futaberTabCloseFallenAction(
    enabled: Boolean,
    checker: FutaberTabChecker,
    onCheck: () -> Unit
): FutaberPostAction? = if (!enabled) null else FutaberPostAction(
    "tab-check-close", if (checker.running) "落ちたタブを確認して閉じる（実行中）" else "落ちたタブを確認して閉じる",
    enabled = !checker.running, extra = true
) { onCheck() }

// ---- W04: the patrol while this mode is on screen ----

/**
 * The shared patrol and tab checks every minute while the app is in front (what ふたちゃ runs from its shared features).
 * The intervals, the Wi-Fi conditions and the last-run times are the shared ones, kept in the store, so the background
 * work and this loop do not both run a check that is not due.
 */
@Composable
internal fun FutaberForegroundPatrol(
    enabled: Boolean,
    store: ClassicStore?,
    repository: BoardRepository,
    boards: List<BoardSummary>,
    preferences: Map<String, String>,
    notify: (String) -> Unit
) {
    if (!enabled || store == null) return
    var foreground by remember { mutableStateOf(true) }
    ToshiakiForegroundLifecycleEffect { foreground = it }
    val dueAnything by remember(preferences) { derivedStateOf { sharedFeatureRefreshEnabled(preferences) } }
    val latestBoards by rememberUpdatedState(boards)
    val latestNotify by rememberUpdatedState(notify)
    val context = coil3.compose.LocalPlatformContext.current
    LaunchedEffect(store, repository, foreground, dueAnything) {
        if (!foreground || !dueAnything) return@LaunchedEffect
        while (isActive) {
            try {
                // The patrol reads the boards of the shared store; this mode's boards are added there first.
                store.importModernBoards(latestBoards)
                withAimogeAutomaticFetch {
                    refreshSharedFeatures(store, repository, isCompatWifiConnected(context),
                        onNewMatches = { latestNotify(futaberPatrolMatchNotice(it.size)); true })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.e(FUTABER_HISTORY_AND_TAB_CHECK_TAG, "The foreground patrol failed", failure)
            }
            delay(CLASSIC_FOREGROUND_TICK_MILLIS)
        }
    }
}

internal fun futaberPatrolMatchNotice(count: Int): String = "巡回で${count}件のスレッドが見つかりました（管理画面の「通知」）"

// ---- W06: the external にじろぐ (Android) ----

/**
 * A row of the external にじろぐ as a row of this mode's "通知" list. Only an official thread address can be opened here;
 * anything else is left out. The keyword is the one にじろぐ found (blank when it has none).
 */
internal fun futaberWatchResultFromExternal(entry: ToshiakiExternalWatcherEntry): ClassicWatchResult? {
    val parsed = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(entry.threadUrl) ?: return null
    val updated = entry.updatedAtEpochMillis.takeIf { it > 0 } ?: entry.insertedAtEpochMillis
    return ClassicWatchResult(
        history = ClassicHistoryEntry(
            canonicalUrl = parsed.canonicalUrl,
            originalUrl = entry.threadUrl,
            boardKey = compatBoardKey(parsed.canonicalBoardUrl),
            boardName = entry.boardName.orEmpty().ifBlank { parsed.boardPath },
            threadNo = parsed.threadNo,
            title = entry.title,
            thumbnailUrl = entry.thumbnailUrl,
            replyCount = entry.replyCount,
            contentUpdatedAtEpochMillis = updated
        ),
        keyword = entry.extractedKeyword?.trim().orEmpty(),
        insertedAtEpochMillis = entry.insertedAtEpochMillis,
        active = entry.active,
        // The key a delete names the row by, as にじろぐ gave it; blank when it gave none (the row cannot be deleted from
        // here). Before, a missing key was made from the address, and the delete removed nothing yet said nothing.
        externalEntryKey = (entry.shown as? ShownPatrolResult.InNijilog)?.providerKey.orEmpty()
    )
}

/** The external list as "通知" rows, with the key にじろぐ deletes each by. */
internal fun futaberExternalNotificationRows(entries: List<ToshiakiExternalWatcherEntry>): List<Pair<ClassicWatchResult, String>> =
    entries.mapNotNull { entry -> futaberWatchResultFromExternal(entry)?.let { it to entry.key } }

/**
 * The external にじろぐ while its extension is on (Android only). [openManager] goes to the patrol manager (which then
 * shows the "外部にじろぐの結果を表示" check); while that check is on, [results] holds にじろぐ's list for "通知" and
 * [remove] / [clear] act on にじろぐ, otherwise [results] is null and the list is the app's own patrol.
 */
@Stable
internal class FutaberExternalWatcher(private val watcher: ToshiakiExternalWatcher, private val patrol: PatrolResults, private val scope: CoroutineScope) {
    /** にじろぐ's list while it is the chosen source; null when the list is the app's own patrol. */
    val results: List<ClassicWatchResult>? get() = patrol.snapshot?.takeIf { it.fromNijilog }
        ?.let { snapshot -> futaberExternalNotificationRows(snapshot.entries).map { it.first } }

    /** What a delete said when it did not delete, else what the list says; a read does not erase a delete's answer. */
    val status: String? get() = patrol.notice ?: patrol.snapshot?.takeIf { it.fromNijilog }?.let { it.message ?: "外部にじろぐの結果" }

    fun openManager(): Result<Unit> = watcher.openManager()

    fun reload() = patrol.reload()

    fun remove(result: ClassicWatchResult) {
        if (results == null) return
        // A thread can match several provider rows. Never resolve a selected row back through its URL.
        val key = result.externalEntryKey?.takeIf { it.isNotEmpty() }
        if (key == null) {
            patrol.cannotName()
            return
        }
        // Its answer is shown from the patrol's notice; the row is the list's, read again after it.
        scope.launch { val _ = patrol.delete(ShownPatrolResult.InNijilog(key)) }
    }

    /** "すべて削除" of the rows shown, by their keys (rows without one are left). */
    fun clear() {
        val shown = results.orEmpty().mapNotNull { row -> row.externalEntryKey?.takeIf { it.isNotEmpty() }?.let(ShownPatrolResult::InNijilog) }
        scope.launch { patrol.deleteShown(shown) }
    }
}

@Composable
internal fun rememberFutaberExternalWatcher(
    enabled: Boolean,
    store: ClassicStore?,
    reloadKey: Any?
): FutaberExternalWatcher? {
    if (!enabled || store == null) return null
    val watcher = rememberCompatExternalWatcher(store)
    val results = rememberPatrolResults(watcher)
    val scope = rememberCoroutineScope()
    val state = remember(watcher, results, scope) { FutaberExternalWatcher(watcher, results, scope) }
    LaunchedEffect(state, reloadKey) { state.reload() }
    return state
}

// ---- W07: "閲覧スレ通知" ----

/**
 * Notes the open thread for the archive service after a page was read from the board (the thread screen's
 * "onLivePageConfirmed"; a saved copy, an MHT file and an archive's copy never call it). The shared switch decides.
 */
@IgnorableReturnValue // whether a report was queued; the screens only note the thread
internal suspend fun futaberNoteViewedThread(
    store: ClassicStore?,
    board: BoardSummary,
    threadId: String,
    onEnqueued: ((Int) -> Unit)?,
    nowEpochMillis: Long = Clock.System.now().toEpochMilliseconds()
): Boolean {
    store ?: return false
    return enqueueViewedThreadArchiveReport(
        store = store,
        threadUrl = futaberCompatThreadUrl(board, threadId),
        liveFetch = true,
        nowEpochMillis = nowEpochMillis,
        onEnqueued = onEnqueued
    )
}

/** F-B4 E13: the address to open, typed in an alert. */
@androidx.compose.runtime.Composable
internal fun FutaberOpenUrlAlert(onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    var text by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = BoundedSavedText) { androidx.compose.runtime.mutableStateOf("") }
    FutaberAlert(
        title = "URLから開く",
        message = "スレッドか板のアドレスを入れてください",
        field = FutaberAlertField(text, { text = fieldEdit(text, it, 300) }, placeholder = "https://", tag = "futaber-open-url-field"),
        buttons = listOf(
            FutaberAlertButton("open-url-cancel", "キャンセル", FutaberAlertStyle.Cancel) { onDismiss() },
            FutaberAlertButton("open-url-submit", "開く", enabled = text.isNotBlank(), tag = "futaber-open-url-submit") {
                onDismiss(); onSubmit(text.trim())
            }
        ),
        onDismiss = onDismiss
    )
}
