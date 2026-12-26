package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandOutcome
import com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest
import com.valoser.futacha.shared.ai.AiBoardSelector
import com.valoser.futacha.shared.ai.boardSelector
import com.valoser.futacha.shared.ai.AiConfirmTargetKind
import com.valoser.futacha.shared.ai.confirmTargetKind
import com.valoser.futacha.shared.ai.boardUrlParameter
import com.valoser.futacha.shared.ai.catalogModeParameter
import com.valoser.futacha.shared.ai.buildFutachaAiConfirmationMessage
import com.valoser.futacha.shared.ai.confirmationDetailLines
import com.valoser.futacha.shared.ai.toConfirmationValue
import com.valoser.futacha.shared.ai.requiresConfirmation
import com.valoser.futacha.shared.ai.searchQueryParameter
import com.valoser.futacha.shared.ai.titleParameter
import com.valoser.futacha.shared.ai.threadIdParameter
import com.valoser.futacha.shared.ai.threadUrlParameter
import com.valoser.futacha.shared.ai.wordParameter
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.network.RowsOfBoard
import com.valoser.futacha.shared.network.registeredBoardOf
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.HistoryRefresher
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.boardSetting
import com.valoser.futacha.shared.state.boardSettingKeys
import com.valoser.futacha.shared.state.hasBoardSetting
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.ui.board.boards.buildAddBoardValidationState
import com.valoser.futacha.shared.ui.board.boards.createCustomBoardSummary
import com.valoser.futacha.shared.ui.board.ALPHA_AI_POST_FILTER_ENABLED
import com.valoser.futacha.shared.ai.AiNamedBoard
import com.valoser.futacha.shared.ai.namedBoard
import com.valoser.futacha.shared.ai.orShown
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

private const val AI_HISTORY_REFRESH_TIMEOUT_MILLIS = 60_000L
private const val AI_HISTORY_REFRESH_MAX_THREADS = 12
private const val AI_HISTORY_REFRESH_AUTO_SAVE_BUDGET_MILLIS = 10_000L
private const val AI_HISTORY_REFRESH_MAX_AUTO_SAVES = 1
private val WATCH_AI_COMMAND_SOURCES = setOf("wear-os", "watchos")

internal data class FutachaAiRouterInputs(
    val stateStore: AppStateStore,
    val boards: List<BoardSummary>,
    val history: List<ThreadHistoryEntry>,
    val navigationState: FutachaNavigationState,
    val updateNavigationState: FutachaAiScreenMover,
    val historyRefresher: HistoryRefresher?,
    val savedThreadRepository: SavedThreadRepository?,
    val autoSavedThreadRepository: SavedThreadRepository?,
    val isCookieManagementAvailable: Boolean,
    val appVersion: String,
    val isAiCommandEnabled: Boolean,
    val compatibilityStore: ClassicStore? = null,
    val importedHistoryRepository: SavedThreadRepository? = null,
    val isAppUnlocked: Boolean = true,
    /**
     * Read at execution time: the composition value behind [isAppUnlocked]
     * stays "unlocked" while Android has recomposition paused (C-1).
     */
    val appLock: FutachaAppLockHolder? = null
)

/** What an AI command's move of the screen came to. */
internal enum class FutachaAiMove { Made, Refused }

/**
 * Moves the screen for an AI command. It refuses when the person made a later move while the command ran
 * ([ScreenMoves.showIfLatest]); the command then stops and says so ([moveTo]). The refusal was dropped: the command said
 * it opened what it did not, and handed its work to the screen the person had gone to.
 */
internal fun interface FutachaAiScreenMover {
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    operator fun invoke(next: FutachaNavigationState): FutachaAiMove
}

/** The mover of one AI command: it shows a move through [show] only while [move] is still the latest move. */
internal fun ScreenMoves.aiMover(move: ScreenMove, show: (FutachaNavigationState) -> Unit): FutachaAiScreenMover =
    FutachaAiScreenMover { next -> if (showIfLatest(move) { show(next) }) FutachaAiMove.Made else FutachaAiMove.Refused }

internal const val AI_MOVE_REFUSED_MESSAGE = "別の画面に移ったので、AIの操作を取りやめました"

/** Moves the screen to [next]: null when it moved, else the outcome that tells the person the command stopped. */
@com.valoser.futacha.shared.util.OutcomeOfARequest
private fun FutachaAiRouterInputs.moveTo(next: FutachaNavigationState): FutachaAiCommandOutcome.Failed? =
    when (updateNavigationState(next)) {
        FutachaAiMove.Made -> null
        FutachaAiMove.Refused -> FutachaAiCommandOutcome.Failed(AI_MOVE_REFUSED_MESSAGE)
    }

internal const val MIX_AI_REFUSED_MESSAGE = "まとめカタログ表示中はAIコマンドを実行できません。板一覧を開いてください"

@OptIn(ExperimentalTime::class)
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun executeFutachaAiCommand(
    command: FutachaAiCommand,
    inputs: FutachaAiRouterInputs,
    /** The confirmation the person said OK to (null: not asked yet). A delete goes on only on its target. */
    confirmedBy: FutachaAiConfirmationRequest? = null
): FutachaAiCommandOutcome {
    if (confirmedBy != null && confirmedBy.command != command) {
        return FutachaAiCommandOutcome.Failed(AI_DELETE_TARGET_CHANGED_MESSAGE)
    }
    // Goes on only on what the question showed: a screen moved meanwhile would have it act on what is open now. A delete
    // checks its one row itself (AiDeleteTarget).
    if (confirmedBy != null && command.action.confirmTargetKind() != AiConfirmTargetKind.DeleteOne &&
        confirmedBy.target != futachaAiConfirmTarget(command, inputs)
    ) {
        return FutachaAiCommandOutcome.Failed(AI_DELETE_TARGET_CHANGED_MESSAGE)
    }
    if (!inputs.isAppUnlocked || inputs.appLock?.isUnlocked == false) {
        return FutachaAiCommandOutcome.Failed("起動ロックを解除してください")
    }
    if (!inputs.isAiCommandEnabled && !command.isAllowedWhenAiCommandsDisabled()) {
        return FutachaAiCommandOutcome.Failed(AI_COMMANDS_DISABLED_MESSAGE)
    }

    if (inputs.navigationState.selectedMixId != null && inputs.navigationState.selectedBoardId == null &&
        command.action != FutachaAiAction.OpenBoardList
    ) {
        return FutachaAiCommandOutcome.Failed(MIX_AI_REFUSED_MESSAGE)
    }

    if (command.requiresConfirmation() && confirmedBy == null) {
        // A delete that cannot name one target is refused before anything is asked.
        return askFutachaAiConfirmation(command, inputs)
    }

    return when (command.action) {
        FutachaAiAction.OpenBoardList -> {
            inputs.moveTo(FutachaNavigationState())?.let { return it }
            FutachaAiCommandOutcome.Completed("板一覧を開きました")
        }
        FutachaAiAction.OpenBoard,
        FutachaAiAction.SearchAndOpenBoard -> {
            val board = resolveAiBoard(command, inputs) ?: return missingBoardOutcome(command)
            inputs.moveTo(selectFutachaBoard(inputs.navigationState, board.id))?.let { return it }
            FutachaAiCommandOutcome.Completed("${board.name} を開きました")
        }
        FutachaAiAction.RefreshCurrentBoard,
        FutachaAiAction.RefreshCatalog -> {
            val board = resolveAiBoard(command, inputs) ?: return missingBoardOutcome(command)
            inputs.moveTo(selectFutachaBoard(inputs.navigationState, board.id))?.let { return it }
            FutachaAiCommandOutcome.NeedsForeground("${board.name} のカタログを更新します")
        }
        FutachaAiAction.OpenHistoryDrawer -> {
            if (inputs.navigationState.isSavedThreadsVisible) {
                inputs.moveTo(FutachaNavigationState())?.let { return it }
            }
            FutachaAiCommandOutcome.NeedsForeground("履歴ドロワーを開きます")
        }
        FutachaAiAction.RefreshHistory -> {
            val refresher = inputs.historyRefresher
                ?: return FutachaAiCommandOutcome.Failed("履歴更新サービスを利用できません")
            val refreshed = withSilenceLimitOrNull(AI_HISTORY_REFRESH_TIMEOUT_MILLIS) {
                refresher.refresh(
                    boardsSnapshot = inputs.boards,
                    historySnapshot = inputs.history,
                    autoSaveBudgetMillis = AI_HISTORY_REFRESH_AUTO_SAVE_BUDGET_MILLIS,
                    maxThreadsPerRun = AI_HISTORY_REFRESH_MAX_THREADS,
                    maxAutoSavesPerRun = AI_HISTORY_REFRESH_MAX_AUTO_SAVES
                )
            } ?: return FutachaAiCommandOutcome.Failed("履歴更新がタイムアウトしました。更新対象を絞って再試行してください")
            FutachaAiCommandOutcome.Completed(
                historyRefreshPartlyFailedMessage(refreshed)
            )
        }
        FutachaAiAction.OpenThread,
        FutachaAiAction.OpenThreadFromUrl,
        FutachaAiAction.SearchThread,
        FutachaAiAction.SaveThread -> {
            if (!isAiThreadUrlAllowed(command, inputs)) {
                return FutachaAiCommandOutcome.Failed(AI_UNTRUSTED_THREAD_URL_MESSAGE)
            }
            aiThreadUrlBoardRefusal(command, inputs)?.let { return FutachaAiCommandOutcome.Failed(it) }
            val target = resolveAiThreadSelection(command, inputs)
                ?: return FutachaAiCommandOutcome.Failed("対象スレを特定できませんでした")
            inputs.moveTo(applyFutachaThreadSelection(inputs.navigationState, target))?.let { return it }
            val suffix = when (command.action) {
                FutachaAiAction.SearchThread -> "スレ内検索を開始します"
                FutachaAiAction.SaveThread -> "スレ保存を開始します"
                else -> ""
            }
            FutachaAiCommandOutcome.Completed("スレ ${target.threadId} を開きました${suffix.withLeadingSeparator()}")
        }
        FutachaAiAction.RefreshCurrentThread,
        FutachaAiAction.ScrollThreadToTop,
        FutachaAiAction.ScrollThreadToBottom,
        FutachaAiAction.StartThreadReadAloud,
        FutachaAiAction.PauseThreadReadAloud,
        FutachaAiAction.StopThreadReadAloud,
        FutachaAiAction.NextThreadReadAloud,
        FutachaAiAction.PreviousThreadReadAloud,
        FutachaAiAction.StartThreadSearch,
        FutachaAiAction.NextSearchResult,
        FutachaAiAction.PreviousSearchResult,
        FutachaAiAction.OpenGallery,
        FutachaAiAction.OpenThreadSettings,
        FutachaAiAction.OpenThreadExternally,
        FutachaAiAction.SaveCurrentThread,
        FutachaAiAction.DraftReply -> {
            // A command naming its thread (watch read-aloud carries boardId and
            // threadId) targets that thread, not whichever one is on screen (H2).
            if (!isAiThreadUrlAllowed(command, inputs)) {
                return FutachaAiCommandOutcome.Failed(AI_UNTRUSTED_THREAD_URL_MESSAGE)
            }
            aiThreadUrlBoardRefusal(command, inputs)?.let { return FutachaAiCommandOutcome.Failed(it) }
            val target = futachaAiThreadInPlace(command, inputs)
                ?: return FutachaAiCommandOutcome.Failed(
                    if (command.hasExplicitThreadTarget()) "対象スレを特定できませんでした" else "先に対象スレを開いてください"
                )
            inputs.moveTo(applyFutachaThreadSelection(inputs.navigationState, target))?.let { return it }
            FutachaAiCommandOutcome.NeedsForeground("${target.threadId} を開きました。${command.action.label} を実行します。")
        }
        FutachaAiAction.ScrollCatalogToTop,
        FutachaAiAction.StartCatalogSearch,
        FutachaAiAction.SearchCatalog,
        FutachaAiAction.OpenCatalogSettings,
        FutachaAiAction.OpenCatalogDisplaySettings,
        FutachaAiAction.OpenNgManagement,
        FutachaAiAction.OpenWatchWords,
        FutachaAiAction.OpenBoardExternally,
        FutachaAiAction.DraftThread -> {
            val board = resolveAiBoard(command, inputs) ?: return missingBoardOutcome(command)
            inputs.moveTo(selectFutachaBoard(inputs.navigationState, board.id))?.let { return it }
            val suffix = if (command.action == FutachaAiAction.SearchCatalog) {
                command.searchQueryParameter()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "検索語: $it" }
                    .orEmpty()
            } else {
                "${command.action.label} を実行します。"
            }
            FutachaAiCommandOutcome.NeedsForeground("${board.name} を開きました。$suffix")
        }
        FutachaAiAction.OpenSavedThreads -> {
            if (inputs.savedThreadRepository == null) {
                return FutachaAiCommandOutcome.Failed("保存済みスレ一覧を利用できません")
            }
            inputs.moveTo(inputs.navigationState.copy(selectedBoardId = null, selectedThreadId = null, isSavedThreadsVisible = true))?.let { return it }
            FutachaAiCommandOutcome.Completed("保存済みスレ一覧を開きました")
        }
        FutachaAiAction.OpenGlobalSettings,
        FutachaAiAction.OpenVersionInfo,
        FutachaAiAction.OpenCookieManagement,
        FutachaAiAction.OpenFileManagerSettings -> {
            if (command.action == FutachaAiAction.OpenCookieManagement &&
                !inputs.isCookieManagementAvailable
            ) {
                return FutachaAiCommandOutcome.Failed("Cookie管理を利用できません")
            }
            if (command.action == FutachaAiAction.OpenCookieManagement &&
                inputs.navigationState.isSavedThreadsVisible
            ) {
                inputs.moveTo(FutachaNavigationState())?.let { return it }
            }
            FutachaAiCommandOutcome.Completed(
                when (command.action) {
                    FutachaAiAction.OpenVersionInfo -> "現在のバージョンは ${inputs.appVersion} です"
                    FutachaAiAction.OpenCookieManagement -> "Cookie管理画面を開きます"
                    else -> "設定画面を開きます"
                }
            )
        }
        FutachaAiAction.EnablePrivacyFilter -> {
            aiSettingOutcome(inputs.stateStore.setPrivacyFilterEnabled(true), "プライバシーフィルタをONにしました")
        }
        FutachaAiAction.DisablePrivacyFilter -> {
            aiSettingOutcome(inputs.stateStore.setPrivacyFilterEnabled(false), "プライバシーフィルタをOFFにしました")
        }
        FutachaAiAction.EnableBackgroundRefresh -> {
            aiSettingOutcome(inputs.stateStore.setBackgroundRefreshEnabled(true), "バックグラウンド更新をONにしました")
        }
        FutachaAiAction.DisableBackgroundRefresh -> {
            aiSettingOutcome(inputs.stateStore.setBackgroundRefreshEnabled(false), "バックグラウンド更新をOFFにしました")
        }
        FutachaAiAction.EnableThreadSummaryMode -> {
            aiSettingOutcome(inputs.stateStore.setThreadSummaryModeEnabled(true), "スレ要約モードをONにしました")
        }
        FutachaAiAction.DisableThreadSummaryMode -> {
            aiSettingOutcome(inputs.stateStore.setThreadSummaryModeEnabled(false), "スレ要約モードをOFFにしました")
        }
        FutachaAiAction.EnableAiPostFilter -> {
            if (!ALPHA_AI_POST_FILTER_ENABLED) {
                return FutachaAiCommandOutcome.Failed("荒らし非表示（アルファ版）は現在有効化できません")
            }
            aiSettingOutcome(inputs.stateStore.setAiPostFilterEnabled(true), "荒らし非表示をONにしました")
        }
        FutachaAiAction.DisableAiPostFilter -> {
            aiSettingOutcome(inputs.stateStore.setAiPostFilterEnabled(false), "荒らし非表示をOFFにしました")
        }
        FutachaAiAction.SetCatalogMode -> {
            val board = resolveAiBoard(command, inputs) ?: return missingBoardOutcome(command)
            val mode = resolveCatalogMode(command)
                ?: return FutachaAiCommandOutcome.Failed("カタログモードを特定できませんでした")
            // Under the board's shared key, as the catalog screen writes it (D-B1).
            val saved = boardSettingKeys(board)?.let { keys -> inputs.stateStore.setCatalogMode(keys, mode) } ?: false
            // Done already (stored or deleted): a refused move leaves the screen where the person went, and the result stands.
            when (inputs.updateNavigationState(selectFutachaBoard(inputs.navigationState, board.id))) { FutachaAiMove.Made, FutachaAiMove.Refused -> Unit }
            aiSettingOutcome(saved, "${board.name} のカタログモードを ${mode.label} にしました")
        }
        FutachaAiAction.AddWatchWord -> {
            val word = command.wordParameter()
                ?: return FutachaAiCommandOutcome.Failed("追加する監視ワードがありません")
            // A board no one has fails before anything is written (it added the word to the board on screen).
            val ownBoard = when (val named = aiNamedBoard(command, inputs)) {
                is AiNamedBoard.Named -> named.board
                is AiNamedBoard.Unknown -> return missingBoardOutcome(command)
                AiNamedBoard.None -> shownAiBoard(inputs)
            }
            // Told as the writes went: it said 追加しました also when a write was refused or failed.
            val global = inputs.stateStore.updateWatchWords { it.appendDistinct(word) }
            // A board with its own watch words gets it too.
            val own = ownBoard?.let(::boardSettingKeys)?.let { boardKeys ->
                inputs.stateStore.updateOwnBoardWatchWords(boardKeys) { it.appendDistinct(word) }
            } ?: com.valoser.futacha.shared.state.WordListEdit.SAVED
            val failed = listOf(global, own).firstOrNull { it != com.valoser.futacha.shared.state.WordListEdit.SAVED }
            if (failed == null) FutachaAiCommandOutcome.Completed("監視ワードに「$word」を追加しました")
            else FutachaAiCommandOutcome.Failed(failed.message(""))
        }
        FutachaAiAction.AddNgWord -> {
            val word = command.wordParameter()
                ?: return FutachaAiCommandOutcome.Failed("追加するNGワードがありません")
            when (val saved = inputs.stateStore.updateNgWords { it.appendDistinct(word) }) {
                com.valoser.futacha.shared.state.WordListEdit.SAVED -> FutachaAiCommandOutcome.Completed("NGワードに「$word」を追加しました")
                com.valoser.futacha.shared.state.WordListEdit.UNREADABLE, com.valoser.futacha.shared.state.WordListEdit.NOT_SAVED -> FutachaAiCommandOutcome.Failed(saved.message(""))
            }
        }
        FutachaAiAction.AddNgHeader -> {
            val header = command.parameter("header") ?: command.wordParameter()
                ?: return FutachaAiCommandOutcome.Failed("追加するNGヘッダーがありません")
            when (val saved = inputs.stateStore.updateNgHeaders { it.appendDistinct(header) }) {
                com.valoser.futacha.shared.state.WordListEdit.SAVED -> FutachaAiCommandOutcome.Completed("NGヘッダーに「$header」を追加しました")
                com.valoser.futacha.shared.state.WordListEdit.UNREADABLE, com.valoser.futacha.shared.state.WordListEdit.NOT_SAVED -> FutachaAiCommandOutcome.Failed(saved.message(""))
            }
        }
        FutachaAiAction.DeleteHistoryEntry -> {
            when (val target = futachaHistoryToDelete(command, inputs).confirmedBy(confirmedBy)) {
                is AiDeletePick.Refused -> FutachaAiCommandOutcome.Failed(target.message)
                is AiDeletePick.Found -> when (
                    dismissHistoryEntry(
                        stateStore = inputs.stateStore,
                        autoSavedThreadRepository = inputs.autoSavedThreadRepository,
                        importedHistoryRepository = inputs.importedHistoryRepository,
                        compatibilityStore = inputs.compatibilityStore,
                        entry = target.row
                    )
                ) {
                    HistoryDeletion.Done -> FutachaAiCommandOutcome.Completed("履歴から ${target.row.threadId} を削除しました")
                    HistoryDeletion.NotWritten -> FutachaAiCommandOutcome.Failed(HISTORY_DELETION_NOT_WRITTEN_MESSAGE)
                    is HistoryDeletion.SavedCopiesLeft -> FutachaAiCommandOutcome.Failed(HISTORY_DELETION_COPIES_LEFT_MESSAGE)
                }
            }
        }
        FutachaAiAction.ClearHistory -> when (
            clearHistory(
                stateStore = inputs.stateStore,
                autoSavedThreadRepository = inputs.autoSavedThreadRepository,
                importedHistoryRepository = inputs.importedHistoryRepository,
                compatibilityStore = inputs.compatibilityStore,
                onSkippedThreadsCleared = {
                    inputs.historyRefresher?.clearSkippedThreads()
                }
            )
        ) {
            HistoryDeletion.Done -> FutachaAiCommandOutcome.Completed("履歴を全削除しました")
            HistoryDeletion.NotWritten -> FutachaAiCommandOutcome.Failed(HISTORY_DELETION_NOT_WRITTEN_MESSAGE)
            is HistoryDeletion.SavedCopiesLeft -> FutachaAiCommandOutcome.Failed(HISTORY_DELETION_COPIES_LEFT_MESSAGE)
        }
        FutachaAiAction.DeleteSavedThread -> {
            val repository = inputs.savedThreadRepository
                ?: return FutachaAiCommandOutcome.Failed("保存済みスレのリポジトリを利用できません")
            when (val target = futachaSavedThreadToDelete(command, inputs, repository).confirmedBy(confirmedBy)) {
                is AiDeletePick.Refused -> FutachaAiCommandOutcome.Failed(target.message)
                is AiDeletePick.Found -> {
                    repository.deleteThread(target.row.threadId, target.row.boardId)
                        .getOrElse { error ->
                            return FutachaAiCommandOutcome.Failed(
                                "保存済みスレ ${target.row.threadId} を削除できませんでした: ${error.toAiErrorText()}"
                            )
                        }
                    FutachaAiCommandOutcome.Completed("保存済みスレ ${target.row.threadId} を削除しました")
                }
            }
        }
        FutachaAiAction.ClearSavedThreads -> {
            val repository = inputs.savedThreadRepository
                ?: return FutachaAiCommandOutcome.Failed("保存済みスレのリポジトリを利用できません")
            repository.deleteAllThreads()
                .getOrElse { error ->
                    return FutachaAiCommandOutcome.Failed(
                        "保存済みスレを全削除できませんでした: ${error.toAiErrorText()}"
                    )
                }
            FutachaAiCommandOutcome.Completed("保存済みスレを全削除しました")
        }
        FutachaAiAction.AddBoard -> {
            val name = command.parameter("name", "board", "title", "label") ?: "新しい板"
            val url = command.boardUrlParameter()
                ?: return FutachaAiCommandOutcome.Failed("追加する板URLがありません")
            val currentBoards = inputs.stateStore.readBoards().ifEmpty { inputs.boards }
            val validation = buildAddBoardValidationState(
                name = name,
                url = url,
                existingBoards = currentBoards
            )
            if (!validation.canSubmit) {
                return FutachaAiCommandOutcome.Failed(
                    validation.helperText ?: "板名と有効なURLを指定してください"
                )
            }
            val saved = inputs.stateStore.updateBoards { boards ->
                boards + createCustomBoardSummary(
                    name = validation.trimmedName,
                    url = validation.normalizedInputUrl,
                    existingBoards = boards
                )
            }
            if (!saved) return FutachaAiCommandOutcome.Failed("板「${validation.trimmedName}」を保存できませんでした")
            FutachaAiCommandOutcome.Completed("板「${validation.trimmedName}」を追加しました")
        }
        FutachaAiAction.DeleteBoard -> {
            val board = when (val picked = futachaBoardToDelete(command, inputs).confirmedBy(confirmedBy)) {
                is AiDeletePick.Refused -> return FutachaAiCommandOutcome.Failed(picked.message)
                is AiDeletePick.Found -> picked.row
            }
            val currentBoards = inputs.stateStore.readBoards()
            if (currentBoards.none { it.id == board.id }) {
                return FutachaAiCommandOutcome.Failed("削除する板を特定できませんでした")
            }
            val saved = inputs.stateStore.updateBoards { boards -> boards.filterNot { it.id == board.id } }
            // Not saved: the board is still there, so it stays open.
            if (!saved) return FutachaAiCommandOutcome.Failed("板「${board.name}」を削除できませんでした")
            if (inputs.navigationState.selectedBoardId == board.id) {
                // Done already (stored or deleted): a refused move leaves the screen where the person went, and the result stands.
                when (inputs.updateNavigationState(FutachaNavigationState())) { FutachaAiMove.Made, FutachaAiMove.Refused -> Unit }
            }
            FutachaAiCommandOutcome.Completed("板「${board.name}」を削除しました")
        }
    }
}

internal const val AI_COMMANDS_DISABLED_MESSAGE =
    "AIアプリ操作は設定でOFFです。設定画面から「AIアプリ操作」をONにしてください。"

/** Shared with the compatibility workspace, which applies the same setting gate (C4-4). */
internal fun FutachaAiCommand.isAllowedWhenAiCommandsDisabled(): Boolean {
    return action.isAlwaysAllowedWhenAiCommandsDisabled() ||
        isAllowedWatchCommandWhenAiCommandsDisabled()
}

private fun FutachaAiAction.isAlwaysAllowedWhenAiCommandsDisabled(): Boolean {
    return this == FutachaAiAction.OpenGlobalSettings ||
        this == FutachaAiAction.OpenVersionInfo ||
        this == FutachaAiAction.OpenFileManagerSettings
}

private fun FutachaAiCommand.isAllowedWatchCommandWhenAiCommandsDisabled(): Boolean {
    if (WATCH_AI_COMMAND_SOURCES.none { it.equals(source, ignoreCase = true) }) return false
    return action == FutachaAiAction.OpenBoard ||
        action == FutachaAiAction.OpenThread ||
        action == FutachaAiAction.PauseThreadReadAloud ||
        action == FutachaAiAction.StopThreadReadAloud
}

/** The question for [command], or the reason it is not asked (a delete that cannot name one target). */
private suspend fun askFutachaAiConfirmation(
    command: FutachaAiCommand,
    inputs: FutachaAiRouterInputs
): FutachaAiCommandOutcome {
    // A delete shows the one target it found, and the run after OK deletes only that one (AiDeleteTarget).
    val deleting: AiDeletePick<*>? = when (command.action) {
        FutachaAiAction.DeleteHistoryEntry -> futachaHistoryToDelete(command, inputs)
        FutachaAiAction.DeleteSavedThread -> inputs.savedThreadRepository?.let { futachaSavedThreadToDelete(command, inputs, it) }
            ?: AiDeletePick.Refused("保存済みスレのリポジトリを利用できません")
        FutachaAiAction.DeleteBoard -> futachaBoardToDelete(command, inputs)
        else -> null
    }
    when (deleting) {
        null -> Unit
        is AiDeletePick.Refused -> return FutachaAiCommandOutcome.Failed(deleting.message)
        is AiDeletePick.Found -> return FutachaAiCommandOutcome.NeedsConfirmation(
            FutachaAiConfirmationRequest(
                command = command,
                title = "AI操作の確認",
                message = buildFutachaAiConfirmationMessage(command, deleting.found.lines()),
                confirmLabel = "続行",
                target = deleting.found.key.encode()
            )
        )
    }
    // S4-2: show what will be stored, resolved like the confirmed run resolves it.
    val details = when (command.action) {
        FutachaAiAction.AddBoard -> listOf(
            "板名: ${(command.parameter("name", "board", "title", "label") ?: "新しい板").toConfirmationValue()}",
            "URL: ${command.boardUrlParameter()?.toConfirmationValue() ?: "（指定なし）"}"
        )
        FutachaAiAction.SetCatalogMode -> listOfNotNull(
            resolveAiBoard(command, inputs)?.let { "板: ${it.name.toConfirmationValue()}" }
                ?: command.boardSelector()?.value?.let { "板: ${it.toConfirmationValue()}" },
            (resolveCatalogMode(command)?.label ?: command.catalogModeParameter())
                ?.let { "モード: ${it.toConfirmationValue()}" }
        )
        else -> command.confirmationDetailLines()
    }
    return FutachaAiCommandOutcome.NeedsConfirmation(
        FutachaAiConfirmationRequest(
            command = command,
            title = "AI操作の確認",
            message = buildFutachaAiConfirmationMessage(command, details),
            confirmLabel = "続行",
            target = futachaAiConfirmTarget(command, inputs)
        )
    )
}

/**
 * What a confirmed command (not a delete) acts on, resolved as its run resolves it: the question carries it and the run
 * after OK goes on only on the same one ([AiConfirmTargetKind]).
 */
private fun futachaAiConfirmTarget(command: FutachaAiCommand, inputs: FutachaAiRouterInputs): String =
    when (command.action.confirmTargetKind()) {
        AiConfirmTargetKind.Thread -> {
            val thread = if (command.action == FutachaAiAction.SaveThread) resolveAiThreadSelection(command, inputs)
            else futachaAiThreadInPlace(command, inputs)
            "thread:" + (thread?.let { "${it.boardId}/${it.threadId}" } ?: "-")
        }
        AiConfirmTargetKind.Board -> "board:" + (resolveAiBoard(command, inputs)?.id ?: "-")
        AiConfirmTargetKind.DeleteOne, AiConfirmTargetKind.Everything, null -> "everything"
    }

/** The thread a command on "this thread" acts on: the one it names, else the one open, as its run takes it. */
private fun futachaAiThreadInPlace(command: FutachaAiCommand, inputs: FutachaAiRouterInputs): FutachaThreadSelection? {
    val current = resolveCurrentThreadSelection(inputs)
    return if (command.hasExplicitThreadTarget()) {
        resolveAiThreadSelection(command, inputs)?.let { requested -> current?.takeIf { it.isSameThreadAs(requested) } ?: requested }
    } else {
        current ?: resolveAiThreadSelection(command, inputs)
    }
}

private fun <T> AiDeletePick<T>.confirmedBy(request: FutachaAiConfirmationRequest?): AiDeletePick<T> =
    if (request == null) this else confirmedAiDelete(this, request)

private fun BoardSummary.toAiDeleteBoard() = AiDeleteBoard(setOf(id), name, url)

private fun futachaAiShownThread(inputs: FutachaAiRouterInputs): AiShownThread? {
    val threadId = inputs.navigationState.selectedThreadId ?: return null
    val boardId = inputs.navigationState.selectedBoardId ?: return null
    val boardUrl = inputs.boards.firstOrNull { it.id == boardId }?.url.orEmpty()
    return AiShownThread(setOf(boardId), boardUrl, threadId)
}

private fun futachaHistoryToDelete(command: FutachaAiCommand, inputs: FutachaAiRouterInputs): AiDeletePick<ThreadHistoryEntry> =
    pickAiDeleteTarget(
        command = command,
        rows = inputs.history,
        rowOf = { AiDeleteRow(setOf(it.boardId), it.boardUrl, it.boardName, it.threadId, it.title) },
        boards = inputs.boards.map { it.toAiDeleteBoard() },
        shown = futachaAiShownThread(inputs),
        missing = "削除する履歴を特定できませんでした",
        ambiguous = "同じ条件の履歴が複数あります。板やスレのURLも指定してください"
    )

private suspend fun futachaSavedThreadToDelete(
    command: FutachaAiCommand,
    inputs: FutachaAiRouterInputs,
    repository: SavedThreadRepository
): AiDeletePick<SavedThread> {
    val shown = futachaAiShownThread(inputs)
    val saved = repository.withAddressesFor(command, shown)
    return pickAiDeleteTarget(
        command = command,
        rows = saved.saves,
        rowOf = saved::rowOf,
        boards = inputs.boards.map { it.toAiDeleteBoard() },
        shown = shown,
        missing = "削除する保存済みスレを特定できませんでした",
        ambiguous = "同じ条件の保存済みスレが複数あります。板やスレのURLも指定してください"
    )
}

private fun futachaBoardToDelete(command: FutachaAiCommand, inputs: FutachaAiRouterInputs): AiDeletePick<BoardSummary> {
    val boards = inputs.boards
    val shown = inputs.navigationState.selectedBoardId?.let { id -> boards.firstOrNull { it.id == id } }
    return when (val picked = pickAiBoardToDelete(command.boardSelector()?.value, boards.map { it.toAiDeleteBoard() }, shown?.toAiDeleteBoard())) {
        is AiDeletePick.Refused -> picked
        is AiDeletePick.Found -> boards.firstOrNull { it.id in picked.row.ids }
            ?.let { AiDeletePick.Found(it, picked.found) }
            ?: AiDeletePick.Refused("削除する板を特定できませんでした")
    }
}

private fun missingBoardOutcome(command: FutachaAiCommand): FutachaAiCommandOutcome {
    return FutachaAiCommandOutcome.Failed("対象板を特定できませんでした: ${command.action.label}")
}

/** The board the command is for: the one it names, else the one on screen; null for a name no board has. */
private fun resolveAiBoard(
    command: FutachaAiCommand,
    inputs: FutachaAiRouterInputs
): BoardSummary? = aiNamedBoard(command, inputs).orShown { shownAiBoard(inputs) }

/** What the command's board says (none, a board, or a name no board has: [AiNamedBoard]). */
private fun aiNamedBoard(command: FutachaAiCommand, inputs: FutachaAiRouterInputs): AiNamedBoard<BoardSummary> =
    command.namedBoard { matchAiBoard(it, inputs.boards) }

private fun shownAiBoard(inputs: FutachaAiRouterInputs): BoardSummary? =
    inputs.navigationState.selectedBoardId?.let { current -> inputs.boards.firstOrNull { it.id == current } }

/** The board [selector] names: exactly, and by part of a name or address only for a board action's selector. */
private fun matchAiBoard(selector: AiBoardSelector, boards: List<BoardSummary>): BoardSummary? {
    val requested = selector.value
    val normalized = requested.trim().lowercase()
    val normalizedUrl = normalizeAiBoardUrlForMatching(requested)
    return boards.firstOrNull { board ->
        val boardUrl = normalizeAiBoardUrlForMatching(board.url)
        board.id.equals(normalized, ignoreCase = true) ||
            board.name.equals(requested, ignoreCase = true) ||
            board.url.equals(requested, ignoreCase = true) ||
            (normalizedUrl.isNotBlank() && boardUrl == normalizedUrl)
    } ?: if (selector !is AiBoardSelector.Loose) null else boards.firstOrNull { board ->
        val boardUrl = normalizeAiBoardUrlForMatching(board.url)
        board.name.lowercase().contains(normalized) ||
            board.id.lowercase().contains(normalized) ||
            (normalizedUrl.isNotBlank() && boardUrl.isNotBlank() && (
                aiUrlContainsAtPathEnd(boardUrl, normalizedUrl) ||
                    aiUrlContainsAtPathEnd(normalizedUrl, boardUrl)
                ))
    }
}

private fun normalizeAiBoardUrlForMatching(value: String): String = aiBoardUrlKey(value)

/** Why a command's thread URL cannot be filed (see AiThreadUrlBoard); null when it can. */
private fun aiThreadUrlBoardRefusal(command: FutachaAiCommand, inputs: FutachaAiRouterInputs): String? {
    (command.namedThread() as? AiNamedThread.Refused)?.let { return it.message }
    val fromUrl = aiThreadUrlBoard(command.threadUrlParameter()?.takeIf { aiAbsoluteUrlHost(it) != null }, inputs.boards)
    val named = aiNamedBoard(command, inputs)
    return when {
        fromUrl is AiThreadUrlBoard.Unregistered -> AI_THREAD_BOARD_NOT_REGISTERED_MESSAGE
        // A board no one has never agrees with the link's board (it was taken for no board, and the link decided).
        named is AiNamedBoard.Unknown && fromUrl is AiThreadUrlBoard.Registered -> AI_THREAD_BOARD_MISMATCH_MESSAGE
        !fromUrl.agreesWith((named as? AiNamedBoard.Named)?.board) -> AI_THREAD_BOARD_MISMATCH_MESSAGE
        else -> null
    }
}

private fun resolveAiThreadSelection(
    command: FutachaAiCommand,
    inputs: FutachaAiRouterInputs
): FutachaThreadSelection? {
    val rawUrl = command.threadUrlParameter()
    // Only an absolute URL on a Futaba or registered host becomes the URL the
    // thread screen fetches; anything else at most names the thread number.
    if (rawUrl != null && !isAiThreadUrlAllowed(rawUrl, inputs.boards)) return null
    val url = rawUrl?.takeIf { aiAbsoluteUrlHost(it) != null }
    val named = when (val read = command.namedThread()) {
        is AiNamedThread.Named -> read.threadId
        is AiNamedThread.Refused -> return null
        AiNamedThread.None -> null
    }
    val linkNamesTheThread = rawUrl != null && FutachaAiCommand(command.action, mapOf("url" to rawUrl)).namedThread() is AiNamedThread.Named
    val threadId = named
        ?: command.threadIdParameter()
        ?: inputs.navigationState.selectedThreadId.takeUnless { inputs.navigationState.isSavedThreadsVisible }
        ?: return null
    // A thread URL decides its board (see AiThreadUrlBoard). Every caller has run aiThreadUrlBoardRefusal first, which
    // refuses a URL of an unregistered board and one that disagrees with a board the command names.
    // A board's own address beside a thread key names the board too; one alone was refused above (it opened the thread on
    // screen's number on that board).
    val board = (aiThreadUrlBoard(url, inputs.boards) as? AiThreadUrlBoard.Registered)?.board
        ?: when (val named = aiNamedBoard(command, inputs)) {
            is AiNamedBoard.Named -> named.board
            // A board no one has is never the board on screen.
            is AiNamedBoard.Unknown -> return null
            AiNamedBoard.None -> shownAiBoard(inputs)
                ?: resolveHistoryEntry(command.copyWithThreadId(threadId), inputs)?.let { entry ->
                    registeredBoardOf(entry.boardId, entry.boardName, entry.boardUrl, inputs.boards)
                }
        }
        ?: return null
    val historyEntry = inputs.history.firstOrNull {
        it.threadId == threadId && RowsOfBoard(board).has(it)
    }
    return FutachaThreadSelection(
        boardId = board.id,
        boardName = board.name,
        threadId = threadId,
        threadTitle = historyEntry?.title ?: command.titleParameter(),
        threadReplies = historyEntry?.replyCount,
        threadThumbnailUrl = historyEntry?.titleImageUrl,
        // An あいもげ thread is fetched from its board and id, as its history row is.
        threadUrl = url?.takeIf { linkNamesTheThread && com.valoser.futacha.shared.site.aimogeThreadShapeOf(it) == null } ?: historyEntry?.boardUrl?.let { aiHistoryThreadUrl(it, threadId) },
        isSavedThreadsVisible = false
    )
}

/**
 * The thread URL for a history row. The history's `boardUrl` holds the thread's own URL
 * (recordFutachaVisitedThread), so appending "/res/<id>.htm" built `.../res/1.htm/res/1.htm`.
 * Both a thread URL and a plain board URL are accepted; anything that is not a recognised
 * Futaba URL yields null, so the thread is fetched from the board and the id instead.
 */
internal fun aiHistoryThreadUrl(historyBoardUrl: String, threadId: String): String? {
    // Everything before the first "/res/" is the board, whether the row holds the thread URL, a
    // plain board URL or an already damaged ".../res/1.htm/res/1.htm".
    val boardPart = historyBoardUrl.trim().substringBefore("/res/")
    val boardBase = canonicalizeBoardUrl(boardPart) ?: return null
    return "${boardBase}res/$threadId.htm"
}

internal const val AI_UNTRUSTED_THREAD_URL_MESSAGE =
    "ふたば（2chan.net）か登録済みの板のURLだけを開けます"

private fun isAiThreadUrlAllowed(command: FutachaAiCommand, inputs: FutachaAiRouterInputs): Boolean {
    val url = command.threadUrlParameter() ?: return true
    return isAiThreadUrlAllowed(url, inputs.boards)
}

/**
 * S-1: a `futacha://ai` link may name any URL. An absolute URL is accepted only
 * on a Futaba host (as for HTTP deep links) or the host of a registered board;
 * otherwise the thread would be fetched — and later refreshed from history and
 * posted to — on an arbitrary server. A value without a scheme is never used
 * as the fetch URL, so it is not rejected here.
 */
internal fun isAiThreadUrlAllowed(url: String, boards: List<BoardSummary>): Boolean {
    if (!url.contains("://")) return true
    val host = aiAbsoluteUrlHost(url) ?: return false
    if (host == "2chan.net" || host.endsWith(".2chan.net")) return true
    return boards.any { board -> aiAbsoluteUrlHost(board.url) == host }
}

private val AI_ABSOLUTE_URL_AUTHORITY_REGEX = Regex("""^(https?)://([^/?#]*)""", RegexOption.IGNORE_CASE)

/**
 * The lower-case host of an absolute http(s) URL, followed by ":port" when the
 * URL names a port other than its scheme's default, so a Futaba host on
 * another port (or another port of a registered host) is not taken for it.
 * Null for anything URL libraries may read differently, as the compatibility
 * canonicalizer refuses: user info ("may.2chan.net@evil.example"), backslashes,
 * `%`-escapes, whitespace or control characters, or a malformed port.
 */
private fun aiAbsoluteUrlHost(url: String): String? {
    val match = AI_ABSOLUTE_URL_AUTHORITY_REGEX.find(url.trim()) ?: return null
    val authority = match.groupValues[2]
    if (authority.any { it == '@' || it == '\\' || it == '%' || it.isWhitespace() || it.isISOControl() }) return null
    val hostEnd = if (authority.startsWith('[')) {
        authority.indexOf(']').takeIf { it > 0 }?.plus(1) ?: return null
    } else {
        authority.indexOf(':').takeIf { it >= 0 } ?: authority.length
    }
    val host = authority.substring(0, hostEnd).trimEnd('.').lowercase().takeIf { it.isNotBlank() } ?: return null
    val portText = authority.substring(hostEnd)
    if (portText.isEmpty()) return host
    val digits = portText.removePrefix(":")
    if (digits.length == portText.length || digits.isEmpty() || digits.length > 5 || !digits.all { it in '0'..'9' }) return null
    val port = digits.toInt().takeIf { it in 1..65535 } ?: return null
    val defaultPort = if (match.groupValues[1].equals("https", ignoreCase = true)) 443 else 80
    return if (port == defaultPort) host else "$host:$port"
}

private fun FutachaAiCommand.hasExplicitThreadTarget(): Boolean = namedThread() != AiNamedThread.None

private fun FutachaThreadSelection.isSameThreadAs(other: FutachaThreadSelection): Boolean {
    return threadId == other.threadId && boardId == other.boardId
}

private fun resolveCurrentThreadSelection(inputs: FutachaAiRouterInputs): FutachaThreadSelection? {
    if (inputs.navigationState.isSavedThreadsVisible) return null
    val boardId = inputs.navigationState.selectedBoardId ?: return null
    val threadId = inputs.navigationState.selectedThreadId ?: return null
    val board = inputs.boards.firstOrNull { it.id == boardId } ?: return null
    return FutachaThreadSelection(
        boardId = board.id,
        boardName = board.name,
        threadId = threadId,
        threadTitle = inputs.navigationState.selectedThreadTitle,
        threadReplies = inputs.navigationState.selectedThreadReplies,
        threadThumbnailUrl = inputs.navigationState.selectedThreadThumbnailUrl,
        threadUrl = inputs.navigationState.selectedThreadUrl,
        isSavedThreadsVisible = false
    )
}

private fun resolveHistoryEntry(
    command: FutachaAiCommand,
    inputs: FutachaAiRouterInputs
): ThreadHistoryEntry? {
    val threadId = command.threadIdParameter()
        ?: inputs.navigationState.selectedThreadId
    // A board no one has finds no row (it was taken for no board, and matched a row of any board).
    val board = when (val named = aiNamedBoard(command, inputs)) {
        is AiNamedBoard.Named -> named.board
        is AiNamedBoard.Unknown -> return null
        AiNamedBoard.None -> shownAiBoard(inputs)
    }
    val rows = board?.let(::RowsOfBoard)
    return inputs.history.firstOrNull { entry ->
        (threadId == null || entry.threadId == threadId) && (rows == null || rows.has(entry))
    }
}

private fun resolveCatalogMode(command: FutachaAiCommand): CatalogMode? {
    val raw = command.catalogModeParameter() ?: return null
    val normalized = raw.trim().lowercase()
    return CatalogMode.entries.firstOrNull { mode ->
        mode.name.lowercase() == normalized ||
            mode.label.lowercase() == normalized ||
            mode.sortParam == normalized
    }
}

private fun List<String>.appendDistinct(value: String): List<String> {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return this
    return if (any { it.equals(trimmed, ignoreCase = true) }) this else this + trimmed
}

private fun String.withLeadingSeparator(): String {
    return if (isBlank()) "" else " ($this)"
}

private fun Throwable.toAiErrorText(): String {
    return message?.takeIf { it.isNotBlank() } ?: "不明なエラー"
}

private fun FutachaAiCommand.copyWithThreadId(threadId: String): FutachaAiCommand {
    return copy(parameters = parameters + ("threadId" to threadId))
}

/** [done] only when the setting is stored; it was said also when the write had failed. */
private fun aiSettingOutcome(saved: Boolean, done: String): FutachaAiCommandOutcome =
    if (saved) FutachaAiCommandOutcome.Completed(done)
    else FutachaAiCommandOutcome.Failed(com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE)
