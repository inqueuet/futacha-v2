package com.valoser.futacha.shared.ui.board.boards

import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.service.HistoryRefresher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.ui.board.onHistoryCleared
import com.valoser.futacha.shared.ui.board.onHistoryEntrySelected
import com.valoser.futacha.shared.ui.board.onHistoryExport
import com.valoser.futacha.shared.ui.board.onHistoryExportSelected
import com.valoser.futacha.shared.ui.board.onHistoryExportThenClear
import com.valoser.futacha.shared.ui.board.onHistoryImport
import com.valoser.futacha.shared.ui.board.onHistoryImportSelected
import com.valoser.futacha.shared.ui.board.onHistoryLoadImportPreview
import com.valoser.futacha.shared.ui.board.onHistoryRefresh
internal fun buildBoardManagementHistoryRefreshSuccessMessage(): String = "履歴を更新しました"

internal fun buildBoardManagementHistoryRefreshBusyMessage(): String = "履歴更新はすでに実行中です"

internal fun buildBoardManagementHistoryRefreshFailureMessage(error: Throwable): String {
    return com.valoser.futacha.shared.ui.historyRefreshFailureMessage(error)
}


internal fun buildBoardManagementHistoryArchiveFailureMessage(actionLabel: String, error: Throwable): String {
    return "履歴アーカイブの${actionLabel}に失敗しました: ${error.message ?: "不明なエラー"}"
}

internal fun buildBoardManagementAddBoardSuccessMessage(name: String): String = "\"$name\" を追加しました"

internal fun buildBoardManagementBulkAddSuccessMessage(count: Int): String = "${count}件の板を追加しました"

/** A board the store did not save is not said to be added, deleted or moved. */
internal const val BOARD_MANAGEMENT_ADD_NOT_SAVED_MESSAGE = "板を保存できませんでした"
internal const val BOARD_MANAGEMENT_DELETE_NOT_SAVED_MESSAGE = "板の削除を保存できませんでした"
internal const val BOARD_MANAGEMENT_ORDER_NOT_SAVED_MESSAGE = "板の並びを保存できませんでした"

internal fun buildBoardManagementBulkAddPartlySavedMessage(saved: Int, count: Int): String =
    "${count}件のうち${count - saved}件の板を保存できませんでした"

internal fun buildBoardManagementDeleteBoardSuccessMessage(board: BoardSummary): String {
    return "\"${board.name}\" を削除しました"
}

internal data class BoardManagementHistoryDrawerCallbacks(
    val onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit,
    val onBoardClick: () -> Unit,
    val onRefreshClick: () -> Unit,
    val onBatchDeleteClick: () -> Unit,
    val onExportClick: () -> Unit = {},
    val onExportThenClearClick: () -> Unit = {},
    val onExportSelectedClick: (List<ThreadHistoryEntry>) -> Unit = {},
    val onLoadImportPreview: suspend () -> com.valoser.futacha.shared.ui.FutachaHistoryArchivePreview? = { null },
    val onImportClick: () -> Unit = {},
    val onImportSelectedClick: (Set<String>) -> Unit = {}
)

internal fun buildBoardManagementHistoryDrawerCallbacks(
    coroutineScope: CoroutineScope,
    /** Exports, imports and board edits run here: they go on to their end when the screen goes. */
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    closeDrawer: suspend () -> Unit,
    onHistoryEntrySelected: (ThreadHistoryEntry) -> Unit,
    onHistoryRefresh: suspend () -> Unit,
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryExport: suspend () -> String = { "" },
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryExportThenClear: suspend () -> String = { "" },
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryExportSelected: suspend (List<ThreadHistoryEntry>) -> String = { "" },
    onHistoryLoadImportPreview: suspend () -> com.valoser.futacha.shared.ui.FutachaHistoryArchivePreview? = { null },
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryImport: suspend () -> String = { "" },
    @com.valoser.futacha.shared.util.OutlivesTheScreen onHistoryImportSelected: suspend (Set<String>) -> String = { "" },
    onHistoryCleared: () -> Unit,
    showSnackbar: suspend (String) -> Unit,
    currentIsHistoryRefreshing: () -> Boolean,
    setIsHistoryRefreshing: (Boolean) -> Unit
): BoardManagementHistoryDrawerCallbacks {
    return BoardManagementHistoryDrawerCallbacks(
        onHistoryEntrySelected = { entry ->
            coroutineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                closeDrawer()
                onHistoryEntrySelected(entry)
            }
        },
        onBoardClick = {
            coroutineScope.launch { closeDrawer() }
        },
        onRefreshClick = refresh@{
            if (currentIsHistoryRefreshing()) return@refresh
            setIsHistoryRefreshing(true)
            // Cleared early below (before the snackbar, which waits until dismissed), and here however the job ends.
            coroutineScope.launchAlwaysCleaning(cleanUp = { setIsHistoryRefreshing(false) }) {
                // Cleared before showing: showSnackbar suspends until dismissed.
                val message = try {
                    onHistoryRefresh()
                    buildBoardManagementHistoryRefreshSuccessMessage()
                } catch (e: HistoryRefresher.RefreshAlreadyRunningException) {
                    buildBoardManagementHistoryRefreshBusyMessage()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    buildBoardManagementHistoryRefreshFailureMessage(e)
                } finally {
                    setIsHistoryRefreshing(false)
                }
                showSnackbar(message)
            }
        },
        onExportClick = {
            lastingWork.launch {
                try {
                    val message = onHistoryExport()
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("エクスポート", e))
                }
            }
        },
        onExportThenClearClick = {
            lastingWork.launch {
                try {
                    val message = onHistoryExportThenClear()
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("エクスポート後の削除", e))
                }
            }
        },
        onExportSelectedClick = { selectedEntries ->
            lastingWork.launch {
                try {
                    val message = onHistoryExportSelected(selectedEntries)
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("エクスポート", e))
                }
            }
        },
        onLoadImportPreview = onHistoryLoadImportPreview,
        onImportClick = {
            lastingWork.launch {
                try {
                    val message = onHistoryImport()
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("インポート", e))
                }
            }
        },
        onImportSelectedClick = { selectedSnapshotIds ->
            lastingWork.launch {
                try {
                    val message = onHistoryImportSelected(selectedSnapshotIds)
                    if (message.isNotBlank()) {
                        showSnackbar(message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showSnackbar(buildBoardManagementHistoryArchiveFailureMessage("インポート", e))
                }
            }
        },
        onBatchDeleteClick = {
            // The clear tells its own result once it ended.
            onHistoryCleared()
            coroutineScope.launch { closeDrawer() }
        }
    )
}

internal data class BoardManagementMenuActionCallbacks(
    val onBackClick: () -> Unit,
    val onNavigationClick: () -> Unit,
    val onMenuActionSelected: (BoardManagementMenuAction) -> Unit
)

internal fun buildBoardManagementMenuActionCallbacks(
    coroutineScope: CoroutineScope,
    openDrawer: suspend () -> Unit,
    onExternalMenuAction: (BoardManagementMenuAction) -> Unit,
    currentIsDeleteMode: () -> Boolean,
    currentIsReorderMode: () -> Boolean,
    setIsDeleteMode: (Boolean) -> Unit,
    setIsReorderMode: (Boolean) -> Unit,
    setIsAddDialogVisible: (Boolean) -> Unit,
    setIsGlobalSettingsVisible: (Boolean) -> Unit
): BoardManagementMenuActionCallbacks {
    return BoardManagementMenuActionCallbacks(
        onBackClick = {
            val clearedState = clearBoardManagementEditModes()
            setIsDeleteMode(clearedState.isDeleteMode)
            setIsReorderMode(clearedState.isReorderMode)
        },
        onNavigationClick = {
            coroutineScope.launch { openDrawer() }
        },
        onMenuActionSelected = actionSelection@{ action ->
            onExternalMenuAction(action)
            val actionState = resolveBoardManagementMenuActionState(
                isDeleteMode = currentIsDeleteMode(),
                isReorderMode = currentIsReorderMode(),
                action = action
            )
            if (!actionState.shouldHandleInternally) {
                return@actionSelection
            }
            setIsDeleteMode(actionState.editModeState.isDeleteMode)
            setIsReorderMode(actionState.editModeState.isReorderMode)
            if (actionState.shouldShowAddDialog) {
                setIsAddDialogVisible(true)
            }
            if (actionState.shouldShowGlobalSettings) {
                setIsGlobalSettingsVisible(true)
            }
        }
    )
}

internal data class BoardManagementDialogCallbacks(
    val onAddBoardSubmitted: (String, String) -> Unit,
    val onAddBoardsSubmitted: (List<Pair<String, String>>) -> Unit,
    val onDeleteBoardConfirmed: (BoardSummary) -> Unit
)

internal fun buildBoardManagementDialogCallbacks(
    coroutineScope: CoroutineScope,
    /** Exports, imports and board edits run here: they go on to their end when the screen goes. */
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    @com.valoser.futacha.shared.util.OutlivesTheScreen onAddBoard: suspend (String, String) -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen onBoardDeleted: suspend (BoardSummary) -> Boolean,
    setIsAddDialogVisible: (Boolean) -> Unit,
    clearBoardToDelete: () -> Unit,
    showSnackbar: suspend (String) -> Unit
): BoardManagementDialogCallbacks {
    return BoardManagementDialogCallbacks(
        // Each message waits for the save: a board that was not saved is not reported as added (or deleted).
        onAddBoardSubmitted = { name, url ->
            setIsAddDialogVisible(false)
            lastingWork.launch(start = CoroutineStart.UNDISPATCHED) {
                val saved = onAddBoard(name, url)
                showSnackbar(if (saved) buildBoardManagementAddBoardSuccessMessage(name) else BOARD_MANAGEMENT_ADD_NOT_SAVED_MESSAGE)
            }
        },
        onAddBoardsSubmitted = { boards ->
            setIsAddDialogVisible(false)
            lastingWork.launch(start = CoroutineStart.UNDISPATCHED) {
                val saved = boards.count { (name, url) -> onAddBoard(name, url) }
                showSnackbar(
                    if (saved == boards.size) buildBoardManagementBulkAddSuccessMessage(boards.size)
                    else buildBoardManagementBulkAddPartlySavedMessage(saved, boards.size)
                )
            }
        },
        onDeleteBoardConfirmed = { board ->
            clearBoardToDelete()
            lastingWork.launch(start = CoroutineStart.UNDISPATCHED) {
                val saved = onBoardDeleted(board)
                showSnackbar(if (saved) buildBoardManagementDeleteBoardSuccessMessage(board) else BOARD_MANAGEMENT_DELETE_NOT_SAVED_MESSAGE)
            }
        }
    )
}
