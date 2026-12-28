@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.ui.picker.asPostSendEnd
import com.valoser.futacha.shared.classic.ftutter.ftutterHistoryLimit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.network.statusCodeOrNull
import com.valoser.futacha.shared.ui.futaber.FutaberMediaServices
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.ui.isMockBoard
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.decodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterBoardForUrl
import com.valoser.futacha.shared.classic.ftutter.ftutterThreadIdFromUrl
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.util.StateRef
import kotlinx.coroutines.CoroutineScope
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.util.launchAlwaysCleaning

internal fun refreshAllFtutterTabs(
    boards: List<BoardSummary>,
    mockRepository: FakeBoardRepository,
    noticeRef: StateRef<String?>,
    appNavigation: FtutterAppNavigationState,
    scope: CoroutineScope,
    stateStore: AppStateStore,
    tabState: FtutterTabState,
    threadMemory: FtutterThreadMemory,
    threadRepository: BoardRepository,
    answers: FtutterThreadAnswers,
) {
    var notice by noticeRef
    var refreshingTabs by appNavigation.refreshingTabsState
    var tabRefreshJob by appNavigation.tabRefreshJobState
    var tabRefreshProgress by appNavigation.tabRefreshProgressState
    var tabRefreshResult by appNavigation.tabRefreshResultState

    if (refreshingTabs) return
    refreshingTabs = true
    tabRefreshResult = null
    val targets = tabState.urls.mapNotNull { url ->
        val threadId = ftutterThreadIdFromUrl(url) ?: return@mapNotNull null
        val board = ftutterBoardForUrl(boards, url) ?: return@mapNotNull null
        FtutterTabRefreshTarget(url, board.id, threadId)
    }
    val boardsById = boards.associateBy { it.id }
    var completed = false
    var count = FtutterTabRefreshCount(0, 0)
    tabRefreshJob = scope.launchAlwaysCleaning(cleanUp = {
        tabRefreshResult = ftutterTabRefreshNotice(completed, count)
        tabRefreshResult?.let { notice = it }
        tabRefreshProgress = null
        refreshingTabs = false
        tabRefreshJob = null
    }) {
        run {
            // 結果はまとめて当てる（L131：以前はタブごとに共有の履歴全体を書き直した）。
            ftutterRefreshTabs(
                targets,
                answers,
                fetch = { target, asked ->
                    val board = boardsById.getValue(target.boardId)
                    ftutterFetchTab(if (board.isMockBoard()) mockRepository else threadRepository, board, target) { url, page ->
                        // The page the thread's own screen loaded since is the newer one: it stays.
                        if (!answers.overtaken("${target.boardId}/${target.threadId}", asked)) threadMemory.put(url, page)
                    }
                },
                isGone = { error -> error.statusCodeOrNull().let { it == 404 || it == 410 } },
                apply = { results ->
                    try {
                        val newest = results.filter { answers.adopt(it.threadKey, it.asked) }
                        stateStore.updateHistory { history ->
                            // Again here: the thread's screen may have written while this one waited for its turn.
                            ftutterHistoryAfterTabRefresh(history, newest.filterNot { answers.overtaken(it.threadKey, it.asked) },
                                kotlin.time.Clock.System.now().toEpochMilliseconds())
                        }
                        true
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to apply refreshed tabs", error)
                        false
                    }
                },
                onProgress = { done, total -> tabRefreshProgress = done to total },
                onEnd = { count = it }
            )
            completed = true
        }
    }

}

/** What 「タブを全て更新」 tells at its end; null when there is nothing to tell (M72：原作は成功を知らせない). */
internal fun ftutterTabRefreshNotice(completed: Boolean, count: FtutterTabRefreshCount): String? = when {
    count.notSaved > 0 -> "タブの更新結果を保存できませんでした（${count.notSaved} 件）"
    !completed -> "タブの更新を中止しました（取得できた分は反映しました）"
    count.notFetched > 0 -> "タブを全て更新しました（${count.notFetched} 件は取得できませんでした）"
    else -> null
}

/** The parts of an import written after its settings: a failed one is kept by name and the next ones still run. */
internal class FtutterImportParts {
    private val failures = mutableListOf<String>()
    val failed: List<String> get() = failures.toList()

    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun run(name: String, part: suspend () -> Unit) {
        com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { part() }.onFailure { error ->
            com.valoser.futacha.shared.util.Logger.e("Ftutter", "Part of a backup import failed", error)
            failures += name
        }
    }
}

internal fun applyFtutterBackup(
    plan: FtutterBackupPlan,
    editPreferenceNow: suspend (String, com.valoser.futacha.shared.classic.StoredEdit) -> FtutterStoredWrite,
    importPreferences: (suspend (Map<String, com.valoser.futacha.shared.classic.StoredEdit>) -> Unit)?,
    mediaServices: FutaberMediaServices?,
    noticeRef: StateRef<String?>,
    preferences: Map<String, String>,
    savePreference: (String, String) -> Unit,
    /** The restore runs here: a mode switch or a closed screen does not leave it half applied. */
    scope: com.valoser.futacha.shared.ui.LastingWork,
    stateStore: AppStateStore,
    tabStore: ClassicStore?,
    boards: List<BoardSummary>,
    history: List<ThreadHistoryEntry>,
) {
    var notice by noticeRef

    scope.launch {
        try {
            // 1つの設定の上限に入らない分（多すぎるNG・非表示・タブ・下書き）は、入る所まで取り込み、残りを知らせる（監査A9。
            // 以前はストアが全体を断り、何も取り込めなかった）。
            val fitted = ftutterFitPreferencesForStore(plan.preferences - plan.additions.keys)
            val added = ftutterImportAdditionsWriter(plan.additions)
            val importer = importPreferences
            val countsToKeep = ftutterReadRecordsToKeep(preferences) + plan.history.map { it.boardUrl }
            var draftImport = plan.draftImport
            fun mergeDrafts(stored: String?): String = ftutterMergeImportedDrafts(stored, plan.importedDrafts, plan.draftConflicts)
                .also { draftImport = it }.encoded
            if (importer != null) {
                // The read counts are merged with what is stored when they are written, so a count written while the
                // import was being confirmed stays (re-audit L28).
                importer(fitted.preferences.mapValues { (key, value) ->
                    if (key == FtutterKeys.READ_COUNTS) { stored: String? ->
                        com.valoser.futacha.shared.classic.StoredRewrite.fromDisposable(ftutterMergeImportedReadCounts(plan.importedReadCounts, stored, countsToKeep), com.valoser.futacha.shared.classic.FTUTTER_READ_COUNTS_DISPOSABLE)
                    } else if (key == FtutterKeys.DRAFTS && plan.importedDrafts.isNotEmpty()) { stored: String? ->
                        com.valoser.futacha.shared.classic.StoredRewrite.from(readFtutterDrafts(stored), mergeDrafts(stored))
                    } else { _: String? -> com.valoser.futacha.shared.classic.StoredRewrite.replacing(value) }
                } + added.edits)
            } else {
                val values = fitted.preferences.toMutableMap()
                val store = mediaServices?.store
                suspend fun storedNow(key: String): String? = if (store != null) store.loadPreference(key) else preferences[key]
                if (plan.importedDrafts.isNotEmpty()) {
                    values[FtutterKeys.DRAFTS] = mergeDrafts(storedNow(FtutterKeys.DRAFTS))
                }
                // As the importer does (external review 12-07: this path wrote the plan's counts over what was stored).
                plan.additions.keys.forEach { key -> values[key] = added.valueOnto(key, storedNow(key)) }
                if (FtutterKeys.READ_COUNTS in values) {
                    values[FtutterKeys.READ_COUNTS] = ftutterMergeImportedReadCounts(plan.importedReadCounts, storedNow(FtutterKeys.READ_COUNTS), countsToKeep)
                }
                mediaServices?.store?.savePreferences(values) ?: values.forEach { (k, v) -> savePreference(k, v) }
            }
            // From here on the settings are in: a part that fails is told by its name, and the others still come in.
            val parts = FtutterImportParts()
            // The history and the tabs name boards: when the boards were not saved, neither is imported (the settings
            // above stay), and the notice says so. Importing again later merges, so nothing is doubled.
            val boardsSaved = stateStore.updateBoards { current -> ftutterMergeBackupBoards(current, plan.importedBoards) }
            var tabs: FtutterImportedTabsResult? = null
            if (boardsSaved) {
                // The boards' ids are those stored now, never the plan's (they name boards by address until here).
                val storedBoards = stateStore.readBoards()
                if (plan.history.isNotEmpty()) parts.run("履歴") {
                    stateStore.importHistoryEntries(ftutterHistoryOnStoredBoards(plan.history, storedBoards))
                }
                plan.openBoardUrl?.let { com.valoser.futacha.shared.classic.ftutter.ftutterBoardForUrl(storedBoards, it) }?.let { board ->
                    parts.run("開いていた板") {
                        when (editPreferenceNow(FtutterKeys.LAST_BOARD) { com.valoser.futacha.shared.classic.StoredRewrite.replacing(board.id) }) {
                            FtutterStoredWrite.Written, FtutterStoredWrite.Unchanged -> Unit
                            FtutterStoredWrite.Refused, FtutterStoredWrite.Failed -> error("The open board was not saved")
                        }
                    }
                }
                parts.run("タブ") {
                    tabs = ftutterImportTabs(
                        tabStore, storedBoards, stateStore.readHistory(), plan.importedTabs,
                        plan.preferences[FtutterKeys.HISTORY_LIMIT]?.let { ftutterHistoryLimit(plan.preferences) },
                        kotlin.time.Clock.System.now().toEpochMilliseconds(), editPreferenceNow
                    )
                }
            }
            val supplements = ftutterApplyBackupSupplements(plan.cookieHeader, mediaServices?.cookieRepository) {
                // Cookie failure must not skip the marks; report each optional stage independently.
                if (plan.marks.isEmpty()) 0 else {
                    val store = checkNotNull(mediaServices?.store)
                    plan.marks.sumOf { (url, no) -> com.valoser.futacha.shared.classic.setManualPostMark(store, url, no, true) }
                }
            }
            notice = listOfNotNull(
                ftutterImportNotice(fitted.leftOut + added.leftOut(), supplements.droppedMarks, supplements, boardsSaved = boardsSaved,
                    failedParts = parts.failed, tabs = tabs, skipped = plan.skipped), draftImport?.notice,
                tabs?.unstarred?.takeIf { it > 0 }?.let(::ftutterUnstarredNotice)
            ).joinToString("。")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to import a backup", error)
            notice = "取り込めませんでした"
        }
    }

}

@com.valoser.futacha.shared.util.OutcomeOfARequest
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun sendFtutterPost(
    target: FtutterPostTarget, input: FtutterPostInput,
    boards: List<BoardSummary>,
    repositoryFor: (BoardSummary) -> BoardRepository,
    stateStore: AppStateStore,
    /** Marks the send while it goes ([ftutterPostSendKey]); null without a store (the post goes unmarked). */
    marks: com.valoser.futacha.shared.ui.picker.PostSendMarks?,
): Result<String?> {

    val originalBoard = boards.firstOrNull { it.id == target.boardId } ?: return Result.failure(IllegalStateException("板が登録されていません"))
    val board = originalBoard.copy(url = ftutterNetworkUrl(originalBoard.url))
    val noticeAgreed = try {
        com.valoser.futacha.shared.ui.board.thread.checkPostingNoticeIfNeeded(stateStore)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        return Result.failure(IllegalStateException("投稿のご案内を確認できませんでした。もう一度お試しください", error))
    }
    if (!noticeAgreed) return Result.failure(IllegalStateException("投稿のご案内に同意すると書き込めます"))
    val repo = repositoryFor(board)
    val password = com.valoser.futacha.shared.ui.board.normalizeDeleteKeyForSubmit(input.deleteKey)
    // Recorded while it goes; a send the record refused did not go, and says why.
    suspend fun marked(
        send: suspend () -> com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult<String?>,
    ): com.valoser.futacha.shared.ui.picker.PostSendRun<com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult<String?>> =
        marks?.whileSending(ftutterPostSendKey(target), endOf = { it.asPostSendEnd() }, send = send)
            ?: com.valoser.futacha.shared.ui.picker.PostSendRun.Sent(send())
    val run = marked { when (target) {
        is FtutterPostTarget.Reply -> com.valoser.futacha.shared.ui.board.thread.performThreadReplyAction(
            com.valoser.futacha.shared.ui.board.thread.buildThreadReplyActionConfig(
                boardUrl = board.url,
                threadId = target.threadId,
                draft = com.valoser.futacha.shared.ui.board.thread.ThreadReplyDraft(
                    name = input.draft.name, email = input.draft.mail, subject = input.draft.title,
                    comment = input.draft.comment, password = password, imageData = input.image
                ),
                normalizedPassword = password
            ),
            com.valoser.futacha.shared.ui.board.thread.buildThreadReplyActionCallbacks(repo)
        )
        is FtutterPostTarget.Create -> com.valoser.futacha.shared.ui.board.thread.performThreadAction {
            com.valoser.futacha.shared.ui.board.thread.requireWritableThreadBoard(board.url)
            repo.createThread(
                board = board.url, name = input.draft.name, email = input.draft.mail,
                subject = input.draft.title, comment = input.draft.comment, password = password,
                attachment = input.image, textOnly = input.image == null
            )
        }
    } }
    val outcome = when (run) {
        is com.valoser.futacha.shared.ui.picker.PostSendRun.Sent -> run.value
        is com.valoser.futacha.shared.ui.picker.PostSendRun.NotSent -> return Result.failure(IllegalStateException(run.why.shown))
    }
    return when (outcome) {
        is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Success -> {
            val posted = outcome.value
            if (target is FtutterPostTarget.Reply && !posted.isNullOrBlank()) {
                try {
                    // 自分の書き込みの記録（左の線・「自分のレス」・返信の数え方に使う）。ふたちゃと共有。
                    stateStore.addSelfPostIdentifier(target.threadId, posted, board.id)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to note a sent post", error)
                }
            }
            Result.success(posted)
        }
        is com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult.Failure -> Result.failure(
            IllegalStateException(
                com.valoser.futacha.shared.ui.board.thread.buildThreadActionFailureMessage(
                    if (target is FtutterPostTarget.Reply) "返信の送信に失敗しました" else "スレッド作成に失敗しました", outcome.error
                ),
                outcome.error
            )
        )
    }

}

/**
 * Writes the import's additions ([FtutterBackupPlan.additions]) onto what is stored at that moment, fitted to the store's
 * limit as the rest of the import is; what did not fit is told with the rest ([leftOut]). An edit may run again (the store
 * retries it), so only its last fitting is told.
 */
internal class FtutterImportAdditionsWriter(private val additions: Map<String, FtutterImportAddition>) {
    private val leftOutByKey = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    private fun fitted(key: String, stored: String?): Pair<FtutterImportAdded, String> {
        val added = additions.getValue(key).onto(stored)
        val fit = ftutterFitPreferencesForStore(mapOf(key to added.merged))
        leftOutByKey[key] = fit.leftOut
        return added to fit.preferences.getValue(key)
    }

    val edits: Map<String, com.valoser.futacha.shared.classic.StoredEdit> = additions.keys.associateWith { key ->
        { stored: String? -> fitted(key, stored).let { (added, value) -> com.valoser.futacha.shared.classic.StoredRewrite.from(added.read, value) } }
    }

    fun valueOnto(key: String, stored: String?): String = fitted(key, stored).second

    fun leftOut(): List<String> = additions.keys.flatMap { leftOutByKey[it].orEmpty() }
}

internal fun ftutterImportAdditionsWriter(additions: Map<String, FtutterImportAddition>) = FtutterImportAdditionsWriter(additions)

/** The form a ふたったー send belongs to, for its mark ([com.valoser.futacha.shared.ui.picker.PostSendMarks]). */
internal fun ftutterPostSendKey(target: FtutterPostTarget): com.valoser.futacha.shared.ui.picker.PostSendKey =
    com.valoser.futacha.shared.ui.picker.PostSendKey("ftutter", target.boardId, (target as? FtutterPostTarget.Reply)?.threadId)
