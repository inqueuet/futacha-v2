package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.model.CatalogMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommandId
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.searchQueryParameter
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.boardSetting
import com.valoser.futacha.shared.state.boardSettingKeys
import com.valoser.futacha.shared.state.hasBoardSetting
import com.valoser.futacha.shared.ui.AI_SCREEN_COMMAND_EXPIRY_MILLIS
import com.valoser.futacha.shared.ui.AiCommandEffectKey
import com.valoser.futacha.shared.ui.AiCommandHoldDecision
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.FutachaAppLockHolder
import com.valoser.futacha.shared.ui.LocalFutachaAppLockHolder
import com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked
import com.valoser.futacha.shared.ui.buildAiCommandHeldByLockMessage
import com.valoser.futacha.shared.ui.buildAiScreenCommandExpiredMessage
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiAiScreenCommandSlot
import com.valoser.futacha.shared.ui.isAiCommandForThread
import com.valoser.futacha.shared.ui.readPersistedAiCommandEnabled
import com.valoser.futacha.shared.ui.resolveAiCommandHoldDecision
import com.valoser.futacha.shared.ui.withAddressesFor
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

// X10-1 / X10-2, the screen side: the commands received at the app root (FutaberAiCommands.kt) are handed to the mode's
// screen, which plans them (FutaberAiRouter.kt) and carries them out with the calls its own buttons make. No analytics.

private const val FUTABER_AI_TAG = "FutaberAi"
private const val FUTABER_AI_HANDLED_COMMAND_ID_MAX_COUNT = 128

/**
 * Where the commands received at the app root go: the mode's screen registers [runner] while it is on screen. Made by
 * [rememberFutaberAiCommandSink] and passed down to [FutaberApp].
 */
@Stable
internal class FutaberAiInbox {
    internal var runner: (suspend (FutachaAiCommand) -> Unit)? by mutableStateOf(null)

    /**
     * Waits for the unlock and for the screen ([readyTimeoutMillis] at most), then runs [command] (which reached the
     * app [arrivedAt]; one older than [maxAgeMillis], when its sender gave one, is dropped quietly, and one that waited
     * behind the app lock for too long is dropped with the other modes' message). [onTaken] runs once the command is
     * settled — just before it runs, or when it is dropped — so its sender can hand over the next one while this one is
     * still running (audit M16: iOS waited for the whole command, so a long one held up the next Shortcut).
     */
    internal suspend fun deliver(
        command: FutachaAiCommand,
        arrivedAt: TimeSource.Monotonic.ValueTimeMark,
        maxAgeMillis: Long?,
        appLock: FutachaAppLockHolder,
        readyTimeoutMillis: Long = AI_SCREEN_COMMAND_EXPIRY_MILLIS,
        onTaken: () -> Unit = {},
        onNotice: (String) -> Unit
    ) {
        appLock.awaitUnlocked()
        val waited = withTimeoutOrNull(readyTimeoutMillis) { snapshotFlow { runner }.filterNotNull().first() }
        appLock.awaitUnlocked()
        // The screen registered now: the one that took [waited] may have gone while the lock was up (a mode switch), and
        // running on it lost the command without a word (audit L19). A newer screen takes it instead; none drops it with a word.
        val ready = if (waited == null) null else runner
        val decision = resolveAiCommandHoldDecision(
            ageMillis = arrivedAt.elapsedNow().inWholeMilliseconds,
            maxAgeMillis = maxAgeMillis,
            wasHeldByLock = appLock.wasHeldByLock(arrivedAt)
        )
        onTaken()
        when {
            decision == AiCommandHoldDecision.DropExpired -> Logger.w(FUTABER_AI_TAG, "Dropped expired AI command: ${command.action.id}")
            decision == AiCommandHoldDecision.DropHeldByLock -> onNotice(buildAiCommandHeldByLockMessage(command))
            ready == null -> onNotice(buildAiScreenCommandExpiredMessage(command))
            else -> ready(command)
        }
    }
}

/** What the thread screen receives: the command it may run now (if any), how to take it off, and where to tell the result. */
internal class FutaberAiThreadLink(
    val command: FutachaAiCommand?,
    val consume: (FutachaAiCommand) -> Unit,
    val notify: (String) -> Unit
)

/** The commands forwarded to the thread screen and to the catalog, not yet carried out (one each). */
@Stable
internal class FutaberAiScreens {
    val thread = ToshiakiAiScreenCommandSlot()
    val catalog = ToshiakiAiScreenCommandSlot()
    internal var unlocked by mutableStateOf(true)
    internal var notify: (String) -> Unit = {}

    fun threadLink(): FutaberAiThreadLink = FutaberAiThreadLink(thread.deliverable(unlocked), { thread.consume(it) }) { notify(it) }

    fun catalogCommand(): FutachaAiCommand? = catalog.deliverable(unlocked)
}

@Composable
internal fun rememberFutaberAiScreens(): FutaberAiScreens = remember { FutaberAiScreens() }

/** Waits for [move]'s one answer: what a command does after a move comes only once the move is done (or not). */
internal suspend fun futaberAwaitMove(move: (answer: (FutaberMove) -> Unit) -> Unit): FutaberMove {
    val answer = CompletableDeferred<FutaberMove>()
    move { val _ = answer.complete(it) }
    return answer.await()
}

/** The message a command tells after its move answered [move]: its own only when it moved; null when the why was told. */
internal fun futaberAiMessageAfterMove(move: FutaberMove, planned: String?): String? = when (move) {
    FutaberMove.Moved -> planned
    FutaberMove.WriteScreenKept, FutaberMove.Refused -> null
    FutaberMove.Overtaken -> FUTABER_AI_MOVE_OVERTAKEN_NOTICE
}

/**
 * What the screen offers the commands; each member is a call the mode's own buttons already make (so a command does
 * what the person could do by hand, the way it is done there).
 */
internal class FutaberAiAppActions(
    val setDrawerOpen: (Boolean) -> Unit,
    /** Closes the settings and the history panel, so the screen a command opens is the one on top. */
    val closeOverlays: () -> Unit,
    /** Answers once the catalog is open, or why it is not (the write screen over it stayed): see [FutaberMove]. */
    val openBoard: (BoardSummary, answer: (FutaberMove) -> Unit) -> Unit,
    val refreshCatalog: () -> Unit,
    val openManage: () -> Unit,
    val refreshHistory: (suspend () -> FutaberHistoryRefresh)?,
    val openThread: (BoardSummary, FutaberThreadRef, answer: (FutaberMove) -> Unit) -> Unit,
    val addBoardAndOpen: (FutaberBoardAddRequest) -> Unit,
    val openSettings: () -> Unit,
    val openCookies: (() -> Unit)?,
    val openUrl: (String) -> Unit,
    /** Deletes the row and returns once it is gone (throws if it could not be), so "削除しました" follows only success (audit L18). */
    @com.valoser.futacha.shared.util.OutlivesTheScreen val deleteHistory: suspend (ThreadHistoryEntry) -> com.valoser.futacha.shared.ui.HistoryDeletion,
    val clearHistory: () -> Unit,
    /** True when the change is saved; a command whose change was not saved says so instead of 「しました」. */
    val editBoards: suspend ((List<BoardSummary>) -> List<BoardSummary>) -> Boolean,
    val openDraft: (target: FutaberPostTarget, subject: String, comment: String, answer: (FutaberMove) -> Unit) -> Unit,
    /** True while a post to another target is being sent: the draft is not opened then (re-audit M13). */
    val draftRefused: (FutaberPostTarget) -> Boolean = { false },
    val savedRepository: SavedThreadRepository?,
    val onSavedChanged: () -> Unit,
    /** F-B6 E3: opens the manage panel on a category. */
    val openManageAt: (FutaberManageCategory) -> Unit = { openManage() },
    /** F-B6 E3: opens the settings on the NG page. */
    val openNgSettings: () -> Unit = openSettings,
    /** F-B6 E3: sets [CatalogMode] for the board; false when this mode does not offer that mode now. */
    val setCatalogMode: (BoardSummary, CatalogMode) -> Boolean = { _, _ -> false }
)

/**
 * Registers the mode's runner for the received commands, keeps the forwarded ones until the screen takes them (and
 * drops them when they wait too long, or wait behind the lock, as the other modes do), and shows the confirmation of
 * the commands that need one (X10-2). Draws nothing else.
 */
@Composable
internal fun FutaberAiCommandHost(
    screens: FutaberAiScreens,
    inbox: FutaberAiInbox?,
    stateStore: AppStateStore,
    context: FutaberAiContext,
    actions: FutaberAiAppActions,
    notify: (String) -> Unit
) {
    // A history delete the command asks for runs on lasting work: leaving the screen never stops it half way.
    val aiLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val scope = rememberCoroutineScope()
    val latestContext by rememberUpdatedState(context)
    val latestActions by rememberUpdatedState(actions)
    val latestNotify by rememberUpdatedState(notify)
    val isAppUnlocked = LocalFutachaAppUnlocked.current
    val appLock = LocalFutachaAppLockHolder.current ?: remember {
        FutachaAppLockHolder().apply { openSessionWithoutLock(); setContentVisible(true) }
    }
    SideEffect {
        screens.unlocked = isAppUnlocked
        screens.notify = { latestNotify(it) }
    }
    var confirmation by remember { mutableStateOf<FutaberAiPlan.Confirm?>(null) }
    val handledIds = remember { LinkedHashSet<String>() }
    var refreshingHistory by remember { mutableStateOf(false) }

    suspend fun carryOut(plan: FutaberAiPlan.Run) {
        val a = latestActions
        val ctx = latestContext
        fun isCurrent(board: BoardSummary, ref: FutaberThreadRef) =
            ctx.currentBoard?.id == board.id && ctx.currentThread?.threadId == ref.threadId
        var message = plan.message
        // A move waits for its answer: what follows it (a forwarded command, a refresh, the done message) comes only
        // once it is done. Before, the done message and the forwarded command went at once, while the write screen was
        // still saving its draft (and stayed open when the save failed).
        suspend fun moved(move: (answer: (FutaberMove) -> Unit) -> Unit): Boolean {
            val answer = futaberAwaitMove(move)
            if (answer != FutaberMove.Moved) message = futaberAiMessageAfterMove(answer, message)
            return answer == FutaberMove.Moved
        }
        fun onCatalogOf(board: BoardSummary) = ctx.currentBoard?.id == board.id && ctx.currentThread == null
        when (val effect = plan.effect) {
            FutaberAiEffect.OpenDrawer -> { a.closeOverlays(); a.setDrawerOpen(true) }
            is FutaberAiEffect.OpenBoard -> {
                a.closeOverlays(); a.setDrawerOpen(false)
                // The answer sets the message.
                val _ = moved { a.openBoard(effect.board, it) }
            }
            is FutaberAiEffect.RefreshCatalog -> {
                a.closeOverlays(); a.setDrawerOpen(false)
                if (moved { a.openBoard(effect.board, it) }) a.refreshCatalog()
            }
            is FutaberAiEffect.CatalogCommand -> {
                a.closeOverlays(); a.setDrawerOpen(false)
                if (onCatalogOf(effect.board) || moved { a.openBoard(effect.board, it) }) screens.catalog.forward(effect.command)
            }
            FutaberAiEffect.OpenManage -> { a.setDrawerOpen(false); a.closeOverlays(); a.openManage() }
            is FutaberAiEffect.OpenManageAt -> { a.setDrawerOpen(false); a.closeOverlays(); a.openManageAt(effect.category) }
            FutaberAiEffect.OpenNgSettings -> { a.setDrawerOpen(false); a.closeOverlays(); a.openNgSettings() }
            is FutaberAiEffect.SetCatalogMode -> {
                a.closeOverlays(); a.setDrawerOpen(false)
                if (onCatalogOf(effect.board) || moved { a.openBoard(effect.board, it) }) {
                    message = if (a.setCatalogMode(effect.board, effect.mode)) "${effect.board.name} のカタログモードを ${effect.mode.label} にしました"
                    else "このカタログモードは使えません: ${effect.mode.label}"
                }
            }
            FutaberAiEffect.RefreshHistory -> {
                val refresh = a.refreshHistory
                if (refresh == null) message = "履歴更新サービスを利用できません"
                else if (refreshingHistory) message = "履歴を更新中です"
                else {
                    // Outside the command's coroutine: the next command must not cancel a long refresh.
                    refreshingHistory = true
                    scope.launch {
                        try {
                            latestNotify(refresh().message)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            Logger.e(FUTABER_AI_TAG, "AI history refresh failed", error)
                            latestNotify("履歴を更新できませんでした: ${error.message.orEmpty()}")
                        } finally {
                            refreshingHistory = false
                        }
                    }
                }
            }
            is FutaberAiEffect.OpenThread -> {
                a.closeOverlays(); a.setDrawerOpen(false)
                if (!isCurrent(effect.board, effect.ref)) { val _ = moved { a.openThread(effect.board, effect.ref, it) } }
            }
            is FutaberAiEffect.AddBoardAndOpen -> { a.closeOverlays(); a.setDrawerOpen(false); a.addBoardAndOpen(effect.request) }
            is FutaberAiEffect.ThreadCommand -> {
                a.closeOverlays(); a.setDrawerOpen(false)
                // Once the thread is open, so the screen of the new thread is the one that sees it.
                if (isCurrent(effect.board, effect.ref) || moved { a.openThread(effect.board, effect.ref, it) }) {
                    screens.thread.forward(effect.command)
                }
            }
            FutaberAiEffect.OpenSettings -> { a.setDrawerOpen(false); a.openSettings() }
            FutaberAiEffect.OpenCookies -> a.openCookies?.invoke() ?: run { message = "Cookie管理を利用できません" }
            is FutaberAiEffect.OpenUrl -> a.openUrl(effect.url)
            is FutaberAiEffect.SetFlag -> {
                val saved = when (effect.flag) {
                    FutaberAiFlag.Privacy -> stateStore.setPrivacyFilterEnabled(effect.enabled)
                    FutaberAiFlag.BackgroundRefresh -> stateStore.setBackgroundRefreshEnabled(effect.enabled)
                    FutaberAiFlag.ThreadSummary -> stateStore.setThreadSummaryModeEnabled(effect.enabled)
                    FutaberAiFlag.AiPostFilter -> stateStore.setAiPostFilterEnabled(effect.enabled)
                }
                message = if (saved) "${effect.flag.label}を${if (effect.enabled) "ON" else "OFF"}にしました"
                else com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE
            }
            // A write refused or failed is told instead of the command's done message.
            is FutaberAiEffect.AddNgWord -> stateStore.updateNgWords { it.futaberAppendDistinct(effect.word) }
                .let { saved -> if (saved != com.valoser.futacha.shared.state.WordListEdit.SAVED) message = saved.message("") }
            is FutaberAiEffect.AddNgHeader -> stateStore.updateNgHeaders { it.futaberAppendDistinct(effect.header) }
                .let { saved -> if (saved != com.valoser.futacha.shared.state.WordListEdit.SAVED) message = saved.message("") }
            is FutaberAiEffect.AddWatchWord -> {
                val global = stateStore.updateWatchWords { it.futaberAppendDistinct(effect.word) }
                // A board with its own watch words gets it too, as ふたちゃ's command does.
                val own = effect.board?.let(::boardSettingKeys)?.let { keys ->
                    stateStore.updateOwnBoardWatchWords(keys) { it.futaberAppendDistinct(effect.word) }
                } ?: com.valoser.futacha.shared.state.WordListEdit.SAVED
                listOf(global, own).firstOrNull { it != com.valoser.futacha.shared.state.WordListEdit.SAVED }?.let { failed -> message = failed.message("") }
            }
            // A write refused, or saved copies left, is told instead of the command's done message.
            is FutaberAiEffect.DeleteHistory -> when (aiLastingWork.async { a.deleteHistory(effect.entry) }.await()) {
                com.valoser.futacha.shared.ui.HistoryDeletion.Done -> Unit
                com.valoser.futacha.shared.ui.HistoryDeletion.NotWritten ->
                    message = com.valoser.futacha.shared.ui.HISTORY_DELETION_NOT_WRITTEN_MESSAGE
                is com.valoser.futacha.shared.ui.HistoryDeletion.SavedCopiesLeft -> message = FUTABER_AUTO_SAVE_DELETE_FAILED_NOTICE
            }
            FutaberAiEffect.ClearHistory -> a.clearHistory()
            // The one saved thread the plan found and the confirmation showed (AiDeleteTarget).
            is FutaberAiEffect.DeleteSaved -> {
                val repository = a.savedRepository
                if (repository == null) message = "保存済みスレの保存先を利用できません"
                else {
                    message = aiLastingWork.async { repository.deleteThread(effect.thread.threadId, effect.thread.boardId) }.await().fold(
                        onSuccess = { "保存済みスレ ${effect.thread.threadId} を削除しました" },
                        onFailure = { "保存済みスレを削除できませんでした: ${it.message.orEmpty()}" }
                    )
                    a.onSavedChanged()
                }
            }
            FutaberAiEffect.ClearSaved -> {
                val repository = a.savedRepository
                message = if (repository == null) "保存済みスレの保存先を利用できません"
                else aiLastingWork.async { repository.deleteAllThreads() }.await().fold(
                    onSuccess = { "保存済みスレを全削除しました" },
                    onFailure = { "保存済みスレを全削除できませんでした: ${it.message.orEmpty()}" }
                )
                a.onSavedChanged()
            }
            is FutaberAiEffect.AddBoard -> message = futaberAiBoardEffectMessage(effect, message, a.editBoards)
            is FutaberAiEffect.DeleteBoard -> message = futaberAiBoardEffectMessage(effect, message, a.editBoards)
            // While another post is being sent, nothing moves and nothing is written into the write screen (re-audit M13:
            // the subject went in although the screen was not switched, and "開きました" covered the refusal).
            is FutaberAiEffect.Draft -> if (a.draftRefused(effect.target)) {
                message = FUTABER_POST_IN_FLIGHT_NOTICE
            } else {
                a.closeOverlays(); a.setDrawerOpen(false)
                // The thread first, then the draft over it: each waits for the one before.
                val ref = effect.ref
                if (ref == null || isCurrent(effect.board, ref) || moved { a.openThread(effect.board, ref, it) }) {
                    val _ = moved { a.openDraft(effect.target, effect.subject, effect.comment, it) }
                }
            }
        }
        message?.let(latestNotify)
    }

    // The plan, the saved threads it reads and the run go through the one part that tells every failure: a read that
    // failed here (the index lock timing out) closed the app from the scope that delivered the command.
    suspend fun runCommand(command: FutachaAiCommand, confirmedBy: FutaberAiPlan.Confirm?): Unit =
        com.valoser.futacha.shared.ui.runAiCommandTold<Unit>(FUTABER_AI_TAG, command, failed = { message -> latestNotify(message) }) {
            val enabled = readPersistedAiCommandEnabled(stateStore, fallback = false)
            // A saved-thread delete is planned on the saved threads read now, so its target is decided before the question.
            val context = if (command.action == FutachaAiAction.DeleteSavedThread) {
                latestContext.copy(savedThreads = latestActions.savedRepository?.withAddressesFor(command, futaberAiShownThread(latestContext)))
            } else latestContext
            when (val plan = futaberAiPlan(command, context, enabled, confirmedBy)) {
                is FutaberAiPlan.Fail -> latestNotify(plan.message)
                is FutaberAiPlan.Confirm -> {
                    // A confirmation already on screen is kept (the other modes do the same): a later one would change the
                    // question under the person's finger.
                    if (confirmation == null) confirmation = plan
                    else latestNotify("確認待ちのAI操作があるため「${command.action.label}」は実行しませんでした")
                }
                is FutaberAiPlan.Run -> carryOut(plan)
            }
        }

    // The inbox keeps the runner until it changes: each command runs through the newest composition's step.
    val latestRunCommand by rememberUpdatedState<suspend (FutachaAiCommand, FutaberAiPlan.Confirm?) -> Unit> { command, confirmedBy ->
        runCommand(command, confirmedBy)
    }
    if (inbox != null) {
        LaunchedEffect(inbox) {
            val runner: suspend (FutachaAiCommand) -> Unit = { command ->
                if (!futaberIsDuplicateAiCommand(handledIds, command)) latestRunCommand(command, null)
            }
            inbox.runner = runner
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                if (inbox.runner === runner) inbox.runner = null
            }
        }
    }

    // The forwarded commands age from the forwarding (also while stopped or locked), as in the other modes.
    LaunchedEffect(AiCommandEffectKey(screens.thread.pending), isAppUnlocked) {
        screens.thread.supervise(appLock)?.let(latestNotify)
    }
    LaunchedEffect(AiCommandEffectKey(screens.catalog.pending), isAppUnlocked) {
        screens.catalog.supervise(appLock)?.let(latestNotify)
    }
    // A command for a thread (or a catalog) that is no longer on screen is dropped, never run on another one.
    val boardId = context.currentBoard?.id
    val threadId = context.currentThread?.threadId
    LaunchedEffect(boardId, threadId, AiCommandEffectKey(screens.thread.pending)) {
        val pending = screens.thread.pending ?: return@LaunchedEffect
        if (boardId == null || threadId == null || !isAiCommandForThread(pending, boardId, threadId)) screens.thread.clear()
    }
    LaunchedEffect(boardId, threadId, AiCommandEffectKey(screens.catalog.pending)) {
        val pending = screens.catalog.pending ?: return@LaunchedEffect
        if (boardId == null || threadId != null || !futaberAiCommandIsForBoard(pending, boardId)) screens.catalog.clear()
    }

    confirmation?.takeIf { isAppUnlocked }?.let { request ->
        val colors = LocalFutaberColors.current
        fun dismiss() {
            confirmation = null
            latestNotify("AI操作をキャンセルしました")
        }
        FutachaAppLockAwareWindow {
            AlertDialog(
                onDismissRequest = { dismiss() },
                containerColor = colors.bar,
                titleContentColor = colors.body,
                textContentColor = colors.body,
                title = { Text(request.title) },
                text = { Text(request.message, modifier = Modifier.testTag("futaber-ai-confirm-message")) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (!appLock.isUnlocked) return@TextButton
                            confirmation = null
                            scope.launch { runCommand(request.command, confirmedBy = request) }
                        },
                        modifier = Modifier.testTag("futaber-ai-confirm")
                    ) { Text(request.confirmLabel, color = colors.link) }
                },
                dismissButton = {
                    TextButton(onClick = { dismiss() }, modifier = Modifier.testTag("futaber-ai-cancel")) {
                        Text("キャンセル", color = colors.link)
                    }
                }
            )
        }
    }
}

/** Whether a catalog command was resolved for [boardId] (commands without the mark are not the screen's). */
/**
 * Runs a board command of the AI ([FutaberAiEffect.AddBoard] or [FutaberAiEffect.DeleteBoard]) through [editBoards]:
 * the [planned] message (「…しました」) when the change was saved, the failure otherwise.
 */
internal suspend fun futaberAiBoardEffectMessage(
    effect: FutaberAiEffect,
    planned: String?,
    editBoards: suspend ((List<BoardSummary>) -> List<BoardSummary>) -> Boolean,
): String? = when (effect) {
    is FutaberAiEffect.AddBoard ->
        if (editBoards { futaberAddBoard(it, effect.name, effect.url) }) planned else "板「${effect.name}」を保存できませんでした"
    is FutaberAiEffect.DeleteBoard ->
        if (editBoards { futaberDeleteBoard(it, effect.board.id) }) planned else "板「${effect.board.name}」を削除できませんでした"
    else -> planned
}

internal fun futaberAiCommandIsForBoard(command: FutachaAiCommand, boardId: String): Boolean =
    command.parameter("boardId", "board_id")?.equals(boardId, ignoreCase = true) == true

/** The same id that came before (a Shortcut delivered twice) is not run again; ids are remembered up to a bound. */
internal fun futaberIsDuplicateAiCommand(handled: LinkedHashSet<String>, command: FutachaAiCommand): Boolean {
    val id = when (val commandId = command.id()) {
        FutachaAiCommandId.None -> return false
        // An id that cannot be remembered is not run: it could not be told from the same command delivered again.
        FutachaAiCommandId.Unusable -> return true
        is FutachaAiCommandId.Id -> commandId.value
    }
    if (!handled.add(id)) return true
    while (handled.size > FUTABER_AI_HANDLED_COMMAND_ID_MAX_COUNT) handled.remove(handled.first())
    return false
}

/**
 * Carries out the catalog commands (scroll to the top, the search bar) once the catalog of their board is on screen.
 * [shown]: the catalog is what is shown (not a thread, not a saved copy).
 */
@Composable
internal fun FutaberAiCatalogReceiver(
    screens: FutaberAiScreens,
    board: BoardSummary?,
    view: FutaberCatalogViewState,
    search: FutaberCatalogSearchState,
    shown: Boolean
) {
    val command = screens.catalogCommand()
    LaunchedEffect(AiCommandEffectKey(command), shown, board?.id) {
        val received = command ?: return@LaunchedEffect
        val target = board ?: return@LaunchedEffect
        if (!shown || !futaberAiCommandIsForBoard(received, target.id)) return@LaunchedEffect
        screens.catalog.consume(received)
        val message = when (received.action) {
            FutachaAiAction.ScrollCatalogToTop -> { view.scrollToTopTick += 1; "カタログの先頭へ移動しました" }
            FutachaAiAction.StartCatalogSearch -> { search.open = true; "カタログ検索を開きました" }
            FutachaAiAction.SearchCatalog -> {
                val query = received.searchQueryParameter().orEmpty()
                search.open = true
                search.query = query
                if (query.isBlank()) "カタログ検索を開きました" else "カタログを「$query」で検索しました"
            }
            else -> null
        }
        message?.let(screens.notify)
    }
}
