@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.network.registeredBoardOf
import com.valoser.futacha.shared.network.RowsOfBoard
import com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf
import com.valoser.futacha.shared.ui.AI_THREAD_BOARD_MISMATCH_MESSAGE
import com.valoser.futacha.shared.ui.aiUrlContainsAtPathEnd
import com.valoser.futacha.shared.ui.aiBoardUrlKey
import com.valoser.futacha.shared.ui.aiThreadUrlBoard
import com.valoser.futacha.shared.ui.AiThreadUrlBoard
import com.valoser.futacha.shared.ai.catalogModeParameter
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.AiBoardSelector
import com.valoser.futacha.shared.ai.boardSelector
import com.valoser.futacha.shared.ai.AiNamedBoard
import com.valoser.futacha.shared.ai.namedBoard
import com.valoser.futacha.shared.ai.orShown
import com.valoser.futacha.shared.ai.boardUrlParameter
import com.valoser.futacha.shared.ai.buildFutachaAiConfirmationMessage
import com.valoser.futacha.shared.ai.confirmationDetailLines
import com.valoser.futacha.shared.ai.draftCommentParameter
import com.valoser.futacha.shared.ai.draftSubjectParameter
import com.valoser.futacha.shared.ai.requiresConfirmation
import com.valoser.futacha.shared.ai.searchQueryParameter
import com.valoser.futacha.shared.ai.threadIdParameter
import com.valoser.futacha.shared.ai.threadUrlParameter
import com.valoser.futacha.shared.ai.titleParameter
import com.valoser.futacha.shared.ai.toConfirmationValue
import com.valoser.futacha.shared.ai.wordParameter
import com.valoser.futacha.shared.site.storeCanonicalThreadOf
import com.valoser.futacha.shared.ui.AiNamedThread
import com.valoser.futacha.shared.ui.namedThread
import com.valoser.futacha.shared.ui.AiDeleteBoard
import com.valoser.futacha.shared.ui.AiDeletePick
import com.valoser.futacha.shared.ui.AiDeleteRow
import com.valoser.futacha.shared.ui.AiShownThread
import com.valoser.futacha.shared.ui.confirmedAiDelete
import com.valoser.futacha.shared.ui.pickAiBoardToDelete
import com.valoser.futacha.shared.ui.pickAiDeleteTarget
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.ui.AI_UNTRUSTED_THREAD_URL_MESSAGE
import com.valoser.futacha.shared.ui.board.ALPHA_AI_POST_FILTER_ENABLED
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_AI_COMMANDS_DISABLED_MESSAGE
import com.valoser.futacha.shared.ui.isAiThreadUrlAllowed
import com.valoser.futacha.shared.ui.isAllowedWhenAiCommandsDisabled
import com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey
import com.valoser.futacha.shared.classic.futaber.futaberHistoryThreadUrl

// X10-1 / X10-2: the AI commands (Siri / Shortcuts / `futacha://ai` links) this mode runs, worked out as plain values so
// the screen only carries them out. Everything here is pure; the screen side is FutaberAiHost.kt.

/** What a command needs to know about the screen at the moment it runs. */
internal data class FutaberAiContext(
    val boards: List<BoardSummary>,
    val history: List<ThreadHistoryEntry>,
    /** The board whose catalog (or thread) is on screen; null with no board. */
    val currentBoard: BoardSummary?,
    /** The thread on screen (a live thread or a saved copy); null on the catalog. */
    val currentThread: FutaberThreadRef?,
    val historyRefreshAvailable: Boolean = false,
    val cookiesAvailable: Boolean = false,
    val savedThreadsAvailable: Boolean = false,
    val appVersion: String = "",
    val mixVisible: Boolean = false,
    /** The saved threads, read by the host before a saved-thread delete is planned; null when not read. */
    val savedThreads: com.valoser.futacha.shared.ui.AddressedSaves? = null
)

/** The shared switches a command may turn on or off (the same stored values every mode reads). */
internal enum class FutaberAiFlag(val label: String) {
    Privacy("プライバシーフィルタ"),
    BackgroundRefresh("バックグラウンド更新"),
    ThreadSummary("スレ要約モード"),
    AiPostFilter("荒らし非表示")
}

/** What the screen does for a command. */
internal sealed interface FutaberAiEffect {
    data object OpenDrawer : FutaberAiEffect
    data class OpenBoard(val board: BoardSummary) : FutaberAiEffect
    data class RefreshCatalog(val board: BoardSummary) : FutaberAiEffect
    /** Carried out by the catalog of [board] (scroll to the top, the search bar). */
    data class CatalogCommand(val board: BoardSummary, val command: FutachaAiCommand) : FutaberAiEffect
    data object OpenManage : FutaberAiEffect
    /** F-B6 E3: the manage panel on one of its categories (保存箱, 通知). */
    data class OpenManageAt(val category: FutaberManageCategory) : FutaberAiEffect
    /** F-B6 E3: the settings on the NG page. */
    data object OpenNgSettings : FutaberAiEffect
    /** F-B6 E3: the catalog sort of [board] set to [mode]. */
    data class SetCatalogMode(val board: BoardSummary, val mode: CatalogMode) : FutaberAiEffect
    data object RefreshHistory : FutaberAiEffect
    data class OpenThread(val board: BoardSummary, val ref: FutaberThreadRef) : FutaberAiEffect
    /** A board that is not registered: the usual "追加して開きますか？" question comes first. */
    data class AddBoardAndOpen(val request: FutaberBoardAddRequest) : FutaberAiEffect
    /** Carried out by the screen of the thread [ref] of [board] (opened first when another one is on screen). */
    data class ThreadCommand(val board: BoardSummary, val ref: FutaberThreadRef, val command: FutachaAiCommand) : FutaberAiEffect
    data object OpenSettings : FutaberAiEffect
    data object OpenCookies : FutaberAiEffect
    data class OpenUrl(val url: String) : FutaberAiEffect
    data class SetFlag(val flag: FutaberAiFlag, val enabled: Boolean) : FutaberAiEffect
    data class AddNgWord(val word: String) : FutaberAiEffect
    data class AddNgHeader(val header: String) : FutaberAiEffect
    data class AddWatchWord(val word: String, val board: BoardSummary?) : FutaberAiEffect
    data class DeleteHistory(val entry: ThreadHistoryEntry) : FutaberAiEffect
    data object ClearHistory : FutaberAiEffect
    /** Deletes the one saved thread (保存箱) matching [threadId] (and one of [boardKeys], when given). */
    data class DeleteSaved(val thread: com.valoser.futacha.shared.model.SavedThread) : FutaberAiEffect
    data object ClearSaved : FutaberAiEffect
    data class AddBoard(val name: String, val url: String) : FutaberAiEffect
    data class DeleteBoard(val board: BoardSummary) : FutaberAiEffect
    /** Opens the write screen for [target] with [comment] (and [subject] for a new thread); [ref] is opened first. */
    data class Draft(val target: FutaberPostTarget, val ref: FutaberThreadRef?, val board: BoardSummary, val subject: String, val comment: String) : FutaberAiEffect
}

internal sealed interface FutaberAiPlan {
    /** Carry out [effect]; [message] is told to the person right away (null: the effect tells its own result). */
    data class Run(
        val effect: FutaberAiEffect,
        val message: String?,
        /** For a delete, the one target it found (AiDeleteTarget): shown by the confirmation, compared after OK. */
        val deleting: com.valoser.futacha.shared.ui.AiDeleteFound? = null
    ) : FutaberAiPlan
    /**
     * Ask first (X10-2), with the wording ふたちゃ uses; OK plans the command again with this confirmation, and a delete
     * goes on only on the [target] it showed.
     */
    data class Confirm(
        val command: FutachaAiCommand,
        val title: String,
        val message: String,
        val confirmLabel: String = "続行",
        val target: String? = null
    ) : FutaberAiPlan
    /** Not run: the reason is told and the command is consumed. */
    data class Fail(val message: String) : FutaberAiPlan
}

/** The same wording as the other modes' gate; this mode's switch is on the "AI・補助機能" page too. */
internal const val FUTABER_AI_COMMANDS_DISABLED_MESSAGE = TOSHIAKI_AI_COMMANDS_DISABLED_MESSAGE

internal const val FUTABER_AI_OPEN_THREAD_FIRST = "先に対象スレを開いてください"
internal const val FUTABER_AI_THREAD_NOT_FOUND = "対象スレを特定できませんでした"

/** The commands this mode runs (X10-1, X10-2); every other one is answered as not supported here. */
internal val FUTABER_AI_SUPPORTED_ACTIONS: Set<FutachaAiAction> = setOf(
    FutachaAiAction.OpenBoardList,
    FutachaAiAction.OpenBoard,
    FutachaAiAction.SearchAndOpenBoard,
    FutachaAiAction.RefreshCurrentBoard,
    FutachaAiAction.RefreshCatalog,
    FutachaAiAction.OpenHistoryDrawer,
    FutachaAiAction.RefreshHistory,
    FutachaAiAction.OpenThread,
    FutachaAiAction.OpenThreadFromUrl,
    FutachaAiAction.RefreshCurrentThread,
    FutachaAiAction.ScrollThreadToTop,
    FutachaAiAction.ScrollThreadToBottom,
    FutachaAiAction.StartThreadReadAloud,
    FutachaAiAction.PauseThreadReadAloud,
    FutachaAiAction.StopThreadReadAloud,
    FutachaAiAction.NextThreadReadAloud,
    FutachaAiAction.PreviousThreadReadAloud,
    FutachaAiAction.ScrollCatalogToTop,
    FutachaAiAction.StartCatalogSearch,
    FutachaAiAction.SearchCatalog,
    FutachaAiAction.StartThreadSearch,
    FutachaAiAction.SearchThread,
    FutachaAiAction.NextSearchResult,
    FutachaAiAction.PreviousSearchResult,
    FutachaAiAction.OpenGallery,
    // F-B6 E3: the four the other modes answer too.
    FutachaAiAction.OpenSavedThreads,
    FutachaAiAction.SetCatalogMode,
    FutachaAiAction.OpenNgManagement,
    FutachaAiAction.OpenWatchWords,
    FutachaAiAction.OpenGlobalSettings,
    FutachaAiAction.OpenCatalogSettings,
    FutachaAiAction.OpenThreadSettings,
    FutachaAiAction.OpenCatalogDisplaySettings,
    FutachaAiAction.OpenVersionInfo,
    FutachaAiAction.OpenFileManagerSettings,
    FutachaAiAction.OpenCookieManagement,
    FutachaAiAction.EnablePrivacyFilter,
    FutachaAiAction.DisablePrivacyFilter,
    FutachaAiAction.EnableBackgroundRefresh,
    FutachaAiAction.DisableBackgroundRefresh,
    FutachaAiAction.EnableThreadSummaryMode,
    FutachaAiAction.DisableThreadSummaryMode,
    FutachaAiAction.EnableAiPostFilter,
    FutachaAiAction.DisableAiPostFilter,
    FutachaAiAction.AddWatchWord,
    FutachaAiAction.AddNgWord,
    FutachaAiAction.AddNgHeader,
    FutachaAiAction.OpenBoardExternally,
    FutachaAiAction.OpenThreadExternally,
    // X10-2: asked first.
    FutachaAiAction.SaveCurrentThread,
    FutachaAiAction.SaveThread,
    FutachaAiAction.DeleteHistoryEntry,
    FutachaAiAction.ClearHistory,
    FutachaAiAction.DeleteSavedThread,
    FutachaAiAction.ClearSavedThreads,
    FutachaAiAction.AddBoard,
    FutachaAiAction.DeleteBoard,
    FutachaAiAction.DraftReply,
    FutachaAiAction.DraftThread
)

/** The commands the thread screen carries out (after the thread is open and its posts are on screen). */
internal val FUTABER_AI_THREAD_SCREEN_ACTIONS: Set<FutachaAiAction> = setOf(
    FutachaAiAction.RefreshCurrentThread,
    FutachaAiAction.ScrollThreadToTop,
    FutachaAiAction.ScrollThreadToBottom,
    FutachaAiAction.StartThreadReadAloud,
    FutachaAiAction.PauseThreadReadAloud,
    FutachaAiAction.StopThreadReadAloud,
    FutachaAiAction.NextThreadReadAloud,
    FutachaAiAction.PreviousThreadReadAloud,
    FutachaAiAction.StartThreadSearch,
    FutachaAiAction.SearchThread,
    FutachaAiAction.NextSearchResult,
    FutachaAiAction.PreviousSearchResult,
    FutachaAiAction.OpenGallery,
    FutachaAiAction.SaveCurrentThread
)

/**
 * The plan for [command]. [enabled] is the shared "AIアプリ操作" setting read now; [confirmedBy] is the confirmation of
 * the same command the person said OK to (null: not asked yet).
 */
internal fun futaberAiPlan(
    command: FutachaAiCommand,
    context: FutaberAiContext,
    enabled: Boolean,
    confirmedBy: FutaberAiPlan.Confirm? = null
): FutaberAiPlan {
    if (confirmedBy != null && confirmedBy.command != command) {
        return FutaberAiPlan.Fail(com.valoser.futacha.shared.ui.AI_DELETE_TARGET_CHANGED_MESSAGE)
    }
    if (context.mixVisible) return FutaberAiPlan.Fail(com.valoser.futacha.shared.mix.MIX_AI_REFUSED)
    if (!enabled && !command.isAllowedWhenAiCommandsDisabled()) return FutaberAiPlan.Fail(FUTABER_AI_COMMANDS_DISABLED_MESSAGE)
    if (command.action !in FUTABER_AI_SUPPORTED_ACTIONS) return FutaberAiPlan.Fail(futaberAiUnsupportedNotice(command))
    val plan = futaberAiResolve(command, context, confirmedBy)
    // Goes on only on what the question showed: a screen moved meanwhile would have it act on what is open now. A delete
    // checks its one row itself (AiDeleteTarget).
    if (confirmedBy != null && plan is FutaberAiPlan.Run && plan.deleting == null &&
        confirmedBy.target != plan.effect.futaberAiConfirmTarget()
    ) {
        return FutaberAiPlan.Fail(com.valoser.futacha.shared.ui.AI_DELETE_TARGET_CHANGED_MESSAGE)
    }
    if (plan !is FutaberAiPlan.Run || confirmedBy != null || !command.requiresConfirmation()) return plan
    return FutaberAiPlan.Confirm(
        command = command,
        title = "AI操作の確認",
        message = buildFutachaAiConfirmationMessage(
            command,
            plan.deleting?.lines() ?: futaberAiConfirmationDetails(command, plan.effect)
        ),
        target = plan.deleting?.key?.encode() ?: plan.effect.futaberAiConfirmTarget()
    )
}

/** What a confirmed effect (not a delete) acts on, by board and thread id: the question carries it, the run after OK checks it. */
private fun FutaberAiEffect.futaberAiConfirmTarget(): String = when (this) {
    is FutaberAiEffect.ThreadCommand -> "thread:${board.id}/${ref.threadId}"
    is FutaberAiEffect.OpenThread -> "thread:${board.id}/${ref.threadId}"
    is FutaberAiEffect.Draft -> "draft:${board.id}/${ref?.threadId ?: "-"}"
    is FutaberAiEffect.SetCatalogMode -> "board:${board.id}"
    is FutaberAiEffect.AddWatchWord -> "board:${board?.id ?: "-"}"
    is FutaberAiEffect.CatalogCommand -> "board:${board.id}"
    is FutaberAiEffect.RefreshCatalog -> "board:${board.id}"
    is FutaberAiEffect.OpenBoard -> "board:${board.id}"
    else -> "everything"
}

/** The values the confirmation shows, resolved the way the confirmed run resolves them. */
private fun futaberAiConfirmationDetails(command: FutachaAiCommand, effect: FutaberAiEffect): List<String> = when (effect) {
    is FutaberAiEffect.AddBoard -> listOf("板名: ${effect.name.toConfirmationValue()}", "URL: ${effect.url.toConfirmationValue()}")
    is FutaberAiEffect.DeleteBoard -> listOf("板: ${effect.board.name.toConfirmationValue()}")
    is FutaberAiEffect.DeleteHistory -> listOf(
        "スレ: ${effect.entry.threadId.toConfirmationValue()}",
        "タイトル: ${effect.entry.title.ifBlank { "(無題)" }.toConfirmationValue()}"
    )
    is FutaberAiEffect.ThreadCommand -> listOf(
        "スレ: ${effect.ref.threadId.toConfirmationValue()}",
        "タイトル: ${effect.ref.title.ifBlank { "(無題)" }.toConfirmationValue()}"
    )
    is FutaberAiEffect.Draft -> listOfNotNull(
        "板: ${effect.board.name.toConfirmationValue()}",
        effect.ref?.let { "スレ: ${it.threadId.toConfirmationValue()}" },
        effect.subject.takeIf { it.isNotBlank() }?.let { "題名: ${it.toConfirmationValue()}" },
        effect.comment.takeIf { it.isNotBlank() }?.let { "本文: ${it.toConfirmationValue()}" }
    )
    else -> command.confirmationDetailLines()
}

private fun futaberAiResolve(command: FutachaAiCommand, context: FutaberAiContext, confirmedBy: FutaberAiPlan.Confirm?): FutaberAiPlan {
    val action = command.action
    fun run(effect: FutaberAiEffect, message: String? = null) = FutaberAiPlan.Run(effect, message)
    fun missingBoard() = FutaberAiPlan.Fail("対象板を特定できませんでした: ${action.label}")
    return when (action) {
        FutachaAiAction.OpenBoardList -> run(FutaberAiEffect.OpenDrawer, "板一覧を開きました")
        FutachaAiAction.OpenBoard, FutachaAiAction.SearchAndOpenBoard -> {
            val board = futaberAiBoard(command, context)
            when {
                board != null -> run(FutaberAiEffect.OpenBoard(board), "${board.name} を開きました")
                else -> command.boardUrlParameter()?.let { futaberBoardAddRequest(it) }
                    ?.let { run(FutaberAiEffect.AddBoardAndOpen(it)) }
                    ?: missingBoard()
            }
        }
        FutachaAiAction.RefreshCurrentBoard, FutachaAiAction.RefreshCatalog -> {
            val board = futaberAiNamedBoard(command, context).orShown { context.currentBoard } ?: return missingBoard()
            run(FutaberAiEffect.RefreshCatalog(board), "${board.name} のカタログを更新します")
        }
        FutachaAiAction.ScrollCatalogToTop, FutachaAiAction.StartCatalogSearch, FutachaAiAction.SearchCatalog -> {
            val board = futaberAiNamedBoard(command, context).orShown { context.currentBoard } ?: return missingBoard()
            run(FutaberAiEffect.CatalogCommand(board, command.withFutaberTarget(board.id, null)))
        }
        FutachaAiAction.OpenBoardExternally -> {
            val board = futaberAiNamedBoard(command, context).orShown { context.currentBoard } ?: return missingBoard()
            run(FutaberAiEffect.OpenUrl(board.url), "${board.name} をブラウザで開きます")
        }
        FutachaAiAction.OpenHistoryDrawer -> run(FutaberAiEffect.OpenManage, "履歴を開きました")
        FutachaAiAction.OpenSavedThreads -> run(FutaberAiEffect.OpenManageAt(FutaberManageCategory.SavedBox), "保存箱を開きました")
        FutachaAiAction.OpenWatchWords -> run(FutaberAiEffect.OpenManageAt(FutaberManageCategory.Notifications), "通知（キーワード管理）を開きました")
        FutachaAiAction.OpenNgManagement -> run(FutaberAiEffect.OpenNgSettings, "NG設定を開きました")
        FutachaAiAction.SetCatalogMode -> {
            // A word, an author or a link of this command never names its board: only the board keys do.
            val board = futaberAiNamedBoard(command, context).orShown { context.currentBoard } ?: return missingBoard()
            val mode = futaberAiCatalogMode(command) ?: return FutaberAiPlan.Fail("カタログモードを特定できませんでした")
            run(FutaberAiEffect.SetCatalogMode(board, mode))
        }
        FutachaAiAction.RefreshHistory ->
            if (context.historyRefreshAvailable) run(FutaberAiEffect.RefreshHistory)
            else FutaberAiPlan.Fail("履歴更新サービスを利用できません")
        FutachaAiAction.OpenThread, FutachaAiAction.OpenThreadFromUrl -> when (val target = futaberAiThreadTarget(command, context, allowAdd = true)) {
            is FutaberAiThreadTarget.Found -> run(FutaberAiEffect.OpenThread(target.board, target.ref), "スレ ${target.ref.threadId} を開きました")
            is FutaberAiThreadTarget.AddBoard -> run(FutaberAiEffect.AddBoardAndOpen(target.request))
            is FutaberAiThreadTarget.Rejected -> FutaberAiPlan.Fail(target.message)
            FutaberAiThreadTarget.None, FutaberAiThreadTarget.Missing -> FutaberAiPlan.Fail(FUTABER_AI_THREAD_NOT_FOUND)
        }
        in FUTABER_AI_THREAD_SCREEN_ACTIONS, FutachaAiAction.SaveThread -> {
            val (board, ref) = futaberAiThreadOrCurrent(command, context).getOrElse { return FutaberAiPlan.Fail(it.message.orEmpty()) }
            // "指定スレを保存" is the same screen operation as "現在のスレを保存" once that thread is open.
            val screenAction = if (action == FutachaAiAction.SaveThread) FutachaAiAction.SaveCurrentThread else action
            run(FutaberAiEffect.ThreadCommand(board, ref, command.copy(action = screenAction).withFutaberTarget(board.id, ref.threadId)))
        }
        FutachaAiAction.OpenThreadExternally -> {
            val (board, ref) = futaberAiThreadOrCurrent(command, context).getOrElse { return FutaberAiPlan.Fail(it.message.orEmpty()) }
            run(FutaberAiEffect.OpenUrl(futaberHistoryThreadUrl(board, ref.threadId)), "スレ ${ref.threadId} をブラウザで開きます")
        }
        FutachaAiAction.OpenGlobalSettings,
        FutachaAiAction.OpenCatalogSettings,
        FutachaAiAction.OpenThreadSettings,
        FutachaAiAction.OpenCatalogDisplaySettings,
        FutachaAiAction.OpenFileManagerSettings -> run(FutaberAiEffect.OpenSettings, "設定画面を開きました")
        FutachaAiAction.OpenVersionInfo -> run(FutaberAiEffect.OpenSettings, "現在のバージョンは ${context.appVersion} です")
        FutachaAiAction.OpenCookieManagement ->
            if (context.cookiesAvailable) run(FutaberAiEffect.OpenCookies, "Cookie管理画面を開きました")
            else FutaberAiPlan.Fail("Cookie管理を利用できません")
        FutachaAiAction.EnablePrivacyFilter -> run(FutaberAiEffect.SetFlag(FutaberAiFlag.Privacy, true))
        FutachaAiAction.DisablePrivacyFilter -> run(FutaberAiEffect.SetFlag(FutaberAiFlag.Privacy, false))
        FutachaAiAction.EnableBackgroundRefresh -> run(FutaberAiEffect.SetFlag(FutaberAiFlag.BackgroundRefresh, true))
        FutachaAiAction.DisableBackgroundRefresh -> run(FutaberAiEffect.SetFlag(FutaberAiFlag.BackgroundRefresh, false))
        FutachaAiAction.EnableThreadSummaryMode -> run(FutaberAiEffect.SetFlag(FutaberAiFlag.ThreadSummary, true))
        FutachaAiAction.DisableThreadSummaryMode -> run(FutaberAiEffect.SetFlag(FutaberAiFlag.ThreadSummary, false))
        FutachaAiAction.EnableAiPostFilter ->
            if (ALPHA_AI_POST_FILTER_ENABLED) run(FutaberAiEffect.SetFlag(FutaberAiFlag.AiPostFilter, true))
            else FutaberAiPlan.Fail("荒らし非表示（アルファ版）は現在有効化できません")
        FutachaAiAction.DisableAiPostFilter -> run(FutaberAiEffect.SetFlag(FutaberAiFlag.AiPostFilter, false))
        FutachaAiAction.AddWatchWord -> {
            val word = command.wordParameter()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return FutaberAiPlan.Fail("追加する監視ワードがありません")
            // A board no one has fails (it added the word to the board on screen).
            val board = when (val named = futaberAiNamedBoard(command, context)) {
                is AiNamedBoard.Named -> named.board
                is AiNamedBoard.Unknown -> return missingBoard()
                AiNamedBoard.None -> context.currentBoard
            }
            run(FutaberAiEffect.AddWatchWord(word, board), "監視ワードに「$word」を追加しました")
        }
        FutachaAiAction.AddNgWord -> {
            val word = command.wordParameter()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return FutaberAiPlan.Fail("追加するNGワードがありません")
            run(FutaberAiEffect.AddNgWord(word), "NGワードに「$word」を追加しました")
        }
        FutachaAiAction.AddNgHeader -> {
            val header = (command.parameter("header") ?: command.wordParameter())?.trim()?.takeIf { it.isNotEmpty() }
                ?: return FutaberAiPlan.Fail("追加するNGヘッダーがありません")
            run(FutaberAiEffect.AddNgHeader(header), "NGヘッダーに「$header」を追加しました")
        }
        FutachaAiAction.DeleteHistoryEntry -> when (val found = futaberAiHistoryToDelete(command, context).confirmedBy(confirmedBy)) {
            is AiDeletePick.Found ->
                FutaberAiPlan.Run(FutaberAiEffect.DeleteHistory(found.row), "履歴から ${found.row.threadId} を削除しました", found.found)
            is AiDeletePick.Refused -> FutaberAiPlan.Fail(found.message)
        }
        // The history band's "全件削除" tells its own result.
        FutachaAiAction.ClearHistory -> run(FutaberAiEffect.ClearHistory)
        FutachaAiAction.DeleteSavedThread -> {
            val saved = context.savedThreads?.takeIf { context.savedThreadsAvailable }
                ?: return FutaberAiPlan.Fail("保存済みスレの保存先を利用できません")
            when (val found = futaberAiSavedToDelete(command, context, saved).confirmedBy(confirmedBy)) {
                is AiDeletePick.Found -> FutaberAiPlan.Run(FutaberAiEffect.DeleteSaved(found.row), null, found.found)
                is AiDeletePick.Refused -> FutaberAiPlan.Fail(found.message)
            }
        }
        FutachaAiAction.ClearSavedThreads ->
            if (context.savedThreadsAvailable) run(FutaberAiEffect.ClearSaved)
            else FutaberAiPlan.Fail("保存済みスレの保存先を利用できません")
        FutachaAiAction.AddBoard -> {
            val url = command.boardUrlParameter() ?: return FutaberAiPlan.Fail("追加する板URLがありません")
            val name = command.parameter("name", "board", "title", "label").orEmpty()
            val state = futaberAddBoardState(name, url, context.boards)
            if (!state.canSubmit) return FutaberAiPlan.Fail(state.helperText ?: "板名と有効なURLを指定してください")
            run(FutaberAiEffect.AddBoard(state.resolvedName, url), "板「${state.resolvedName}」を追加しました")
        }
        FutachaAiAction.DeleteBoard -> {
            val picked = pickAiBoardToDelete(
                command.boardSelector()?.value,
                context.boards.map { it.toFutaberAiDeleteBoard() },
                context.currentBoard?.toFutaberAiDeleteBoard()
            ).confirmedBy(confirmedBy)
            when (picked) {
                is AiDeletePick.Refused -> FutaberAiPlan.Fail(picked.message)
                is AiDeletePick.Found -> {
                    val board = context.boards.firstOrNull { it.id in picked.row.ids } ?: return missingBoard()
                    FutaberAiPlan.Run(FutaberAiEffect.DeleteBoard(board), "板「${board.name}」を削除しました", picked.found)
                }
            }
        }
        FutachaAiAction.DraftReply -> {
            val (board, ref) = futaberAiThreadOrCurrent(command, context).getOrElse { return FutaberAiPlan.Fail(it.message.orEmpty()) }
            run(
                FutaberAiEffect.Draft(
                    FutaberPostTarget.Reply(board.id, ref.threadId, ref.title), ref, board, "",
                    command.draftCommentParameter().orEmpty()
                ),
                "返信の下書きを開きました"
            )
        }
        FutachaAiAction.DraftThread -> {
            val board = futaberAiNamedBoard(command, context).orShown { context.currentBoard } ?: return missingBoard()
            run(
                FutaberAiEffect.Draft(
                    FutaberPostTarget.CreateThread(board.id), null, board,
                    command.draftSubjectParameter().orEmpty(), command.draftCommentParameter().orEmpty()
                ),
                "スレ立ての下書きを開きました"
            )
        }
        else -> FutaberAiPlan.Fail(futaberAiUnsupportedNotice(command))
    }
}

// ---- deletes (AiDeleteTarget) ----

private fun <T> AiDeletePick<T>.confirmedBy(request: FutaberAiPlan.Confirm?): AiDeletePick<T> =
    if (request == null) this else confirmedAiDelete(
        this,
        com.valoser.futacha.shared.ai.FutachaAiConfirmationRequest(request.command, request.title, request.message, target = request.target)
    )

private fun BoardSummary.toFutaberAiDeleteBoard() = AiDeleteBoard(futaberAiSavedBoardKeys(this), name, url)

internal fun futaberAiShownThread(context: FutaberAiContext): AiShownThread? {
    val board = context.currentBoard ?: return null
    val thread = context.currentThread ?: return null
    return AiShownThread(futaberAiSavedBoardKeys(board), board.url, thread.threadId)
}

internal fun futaberAiHistoryToDelete(command: FutachaAiCommand, context: FutaberAiContext): AiDeletePick<ThreadHistoryEntry> =
    pickAiDeleteTarget(
        command = command,
        rows = context.history,
        rowOf = { AiDeleteRow(setOf(it.boardId), it.boardUrl, it.boardName, it.threadId, it.title) },
        boards = context.boards.map { it.toFutaberAiDeleteBoard() },
        shown = futaberAiShownThread(context),
        missing = "削除する履歴を特定できませんでした",
        ambiguous = "同じ条件の履歴が複数あります。板やスレのURLも指定してください"
    )

private fun futaberAiSavedToDelete(
    command: FutachaAiCommand,
    context: FutaberAiContext,
    saved: com.valoser.futacha.shared.ui.AddressedSaves
): AiDeletePick<com.valoser.futacha.shared.model.SavedThread> =
    pickAiDeleteTarget(
        command = command,
        rows = saved.saves,
        rowOf = saved::rowOf,
        boards = context.boards.map { it.toFutaberAiDeleteBoard() },
        shown = futaberAiShownThread(context),
        missing = "削除する保存済みスレを特定できませんでした",
        ambiguous = "同じ条件の保存済みスレが複数あります。板やスレのURLも指定してください"
    )

// ---- boards ----

/**
 * The board a board action names (its id, name or address; an exact match first, then a partial one, as ふたちゃ does),
 * or the board on screen when nothing is named; null for a name no board has.
 */
internal fun futaberAiBoard(command: FutachaAiCommand, context: FutaberAiContext): BoardSummary? =
    futaberAiNamedBoard(command, context).orShown { context.currentBoard }

/** The board [selector] names: exactly, and by part of a name or address only for a board action's selector. */
private fun futaberAiMatchBoard(selector: AiBoardSelector, boards: List<BoardSummary>): BoardSummary? {
    val requested = selector.value.trim()
    val normalized = requested.lowercase()
    val normalizedUrl = futaberAiBoardUrlKey(requested)
    return boards.firstOrNull { board ->
        board.id.equals(requested, ignoreCase = true) ||
            board.name.equals(requested, ignoreCase = true) ||
            board.url.equals(requested, ignoreCase = true) ||
            (normalizedUrl.isNotBlank() && futaberAiBoardUrlKey(board.url) == normalizedUrl)
    } ?: if (selector !is AiBoardSelector.Loose) null else boards.firstOrNull { board ->
        val boardUrl = futaberAiBoardUrlKey(board.url)
        board.name.lowercase().contains(normalized) ||
            board.id.lowercase().contains(normalized) ||
            (normalizedUrl.contains("/") && boardUrl.isNotBlank() &&
                (aiUrlContainsAtPathEnd(boardUrl, normalizedUrl) || aiUrlContainsAtPathEnd(normalizedUrl, boardUrl)))
    }
}

private fun futaberAiBoardUrlKey(value: String): String = aiBoardUrlKey(value)

/**
 * What a command says about its board ([AiNamedBoard]): a command about something else (a word, a search, a thread)
 * reads only the board keys, matched exactly, so a search word in "query" is never taken for a board name.
 */
internal fun futaberAiNamedBoard(command: FutachaAiCommand, context: FutaberAiContext): AiNamedBoard<BoardSummary> =
    command.namedBoard { futaberAiMatchBoard(it, context.boards) }

/** The keys a saved thread of [board] may be indexed under (the shared board key, or this app's board id). */
internal fun futaberAiSavedBoardKeys(board: BoardSummary): Set<String> = setOf(board.id, futaberCompatBoardKey(board))

// ---- threads ----

internal sealed interface FutaberAiThreadTarget {
    data class Found(val board: BoardSummary, val ref: FutaberThreadRef) : FutaberAiThreadTarget
    data class AddBoard(val request: FutaberBoardAddRequest) : FutaberAiThreadTarget
    data class Rejected(val message: String) : FutaberAiThreadTarget
    /** The command names no thread. */
    data object None : FutaberAiThreadTarget
    /** It names one that cannot be found. */
    data object Missing : FutaberAiThreadTarget
}

/**
 * The thread [command] names. Only a Futaba address, or one of a registered board, is followed (S-1); a thread of an
 * official board that is not registered becomes the "追加して開く" question when [allowAdd].
 */
internal fun futaberAiThreadTarget(command: FutachaAiCommand, context: FutaberAiContext, allowAdd: Boolean): FutaberAiThreadTarget {
    val url = command.threadUrlParameter()
    if (url != null && !isAiThreadUrlAllowed(url, context.boards)) return FutaberAiThreadTarget.Rejected(AI_UNTRUSTED_THREAD_URL_MESSAGE)
    val threadId = when (val named = command.namedThread()) {
        is AiNamedThread.Named -> named.threadId
        is AiNamedThread.Refused -> return FutaberAiThreadTarget.Rejected(named.message)
        AiNamedThread.None -> return FutaberAiThreadTarget.None
    }
    val canonical = url?.let(::storeCanonicalThreadOf)
    // A thread URL decides its board: a board named apart from it must agree, and an unregistered one is never the board
    // on screen nor one the history knows the number on (see AiThreadUrlBoard).
    val fromUrl = aiThreadUrlBoard(url, context.boards)
    val named = when (val board = futaberAiNamedBoard(command, context)) {
        is AiNamedBoard.Named -> board.board
        // A board no one has is never the board on screen, nor the link's board.
        is AiNamedBoard.Unknown ->
            return if (fromUrl is AiThreadUrlBoard.Registered) FutaberAiThreadTarget.Rejected(AI_THREAD_BOARD_MISMATCH_MESSAGE)
            else FutaberAiThreadTarget.Missing
        AiNamedBoard.None -> null
    }
    if (!fromUrl.agreesWith(named)) return FutaberAiThreadTarget.Rejected(AI_THREAD_BOARD_MISMATCH_MESSAGE)
    val board = when (fromUrl) {
        is AiThreadUrlBoard.Registered -> fromUrl.board
        is AiThreadUrlBoard.Unregistered -> null
        AiThreadUrlBoard.NotNamed -> named
            ?: context.currentBoard?.takeIf { current ->
                // The board on screen, unless the history knows the thread on another board only.
                context.currentThread?.threadId == threadId || context.history.none { it.threadId == threadId && !RowsOfBoard(current).has(it) }
            }
            ?: context.history.firstOrNull { it.threadId == threadId }?.let { entry -> registeredBoardOf(entry.boardId, entry.boardName, entry.boardUrl, context.boards) }
    }
    if (board == null) {
        if (allowAdd && canonical != null) {
            futaberBoardAddRequest(url, threadId = threadId, title = command.titleParameter().orEmpty())
                ?.let { return FutaberAiThreadTarget.AddBoard(it) }
        }
        return FutaberAiThreadTarget.Missing
    }
    val current = context.currentThread?.takeIf { it.boardId == board.id && it.threadId == threadId }
    val ref = current
        ?: findFutaberHistoryEntry(context.history, board, threadId)
            ?.let { futaberRefForHistory(it, context.boards)?.takeIf { ref -> ref.boardId == board.id } }
        ?: FutaberThreadRef(board.id, threadId, command.parameter("title", "subject").orEmpty(), "", 0)
    return FutaberAiThreadTarget.Found(board, ref)
}

/** The thread a thread command is for: the one it names, else the one on screen. */
private fun futaberAiThreadOrCurrent(command: FutachaAiCommand, context: FutaberAiContext): Result<Pair<BoardSummary, FutaberThreadRef>> =
    when (val target = futaberAiThreadTarget(command, context, allowAdd = false)) {
        is FutaberAiThreadTarget.Found -> Result.success(target.board to target.ref)
        is FutaberAiThreadTarget.Rejected -> Result.failure(IllegalStateException(target.message))
        FutaberAiThreadTarget.None -> {
            val board = context.currentBoard
            val ref = context.currentThread
            if (board != null && ref != null) Result.success(board to ref) else Result.failure(IllegalStateException(FUTABER_AI_OPEN_THREAD_FIRST))
        }
        else -> Result.failure(IllegalStateException(FUTABER_AI_THREAD_NOT_FOUND))
    }

/** [this] with the board / thread it was resolved to, so the screen that receives it can tell whether it is meant for it. */
internal fun FutachaAiCommand.withFutaberTarget(boardId: String, threadId: String?): FutachaAiCommand =
    copy(parameters = parameters + listOfNotNull("boardId" to boardId, threadId?.let { "threadId" to it }))

// ---- history ----

/** Appends [value] unless the list already has it (ignoring case), as ふたちゃ's command does. */
internal fun List<String>.futaberAppendDistinct(value: String): List<String> {
    val trimmed = value.trim()
    if (trimmed.isEmpty() || any { it.equals(trimmed, ignoreCase = true) }) return this
    return this + trimmed
}

/** F-B6 E3: the catalog mode a command names — by its id, its label or its sort parameter, as ふたちゃ reads it. */
internal fun futaberAiCatalogMode(command: FutachaAiCommand): CatalogMode? {
    val normalized = command.catalogModeParameter()?.trim()?.lowercase() ?: return null
    return CatalogMode.entries.firstOrNull { it.name.lowercase() == normalized || it.label.lowercase() == normalized || it.sortParam == normalized }
}
