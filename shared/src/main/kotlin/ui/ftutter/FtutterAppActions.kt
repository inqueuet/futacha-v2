@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.ftutter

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
) {
    var notice by noticeRef
    var refreshingTabs by appNavigation.refreshingTabsState
    var tabRefreshJob by appNavigation.tabRefreshJobState
    var tabRefreshProgress by appNavigation.tabRefreshProgressState

    if (refreshingTabs) return
    refreshingTabs = true
    val targets = tabState.urls.mapNotNull { url ->
        val threadId = ftutterThreadIdFromUrl(url) ?: return@mapNotNull null
        val board = ftutterBoardForUrl(boards, url) ?: return@mapNotNull null
        FtutterTabRefreshTarget(url, board.id, threadId)
    }
    val boardsById = boards.associateBy { it.id }
    var completed = false
    tabRefreshJob = scope.launchAlwaysCleaning(cleanUp = {
        if (!completed) notice = "タブの更新を中止しました（取得できた分は反映しました）"
        tabRefreshProgress = null
        refreshingTabs = false
        tabRefreshJob = null
    }) {
        run {
            // 結果はまとめて当てる（L131：以前はタブごとに共有の履歴全体を書き直した）。
            val failed = ftutterRefreshTabs(
                targets,
                fetch = { target ->
                    val board = boardsById.getValue(target.boardId)
                    val repo = if (board.isMockBoard()) mockRepository else threadRepository
                    repo.getThreadContent(board.url, target.threadId).page.also { threadMemory.put(target.url, it) }.posts
                },
                isGone = { error -> error.statusCodeOrNull().let { it == 404 || it == 410 } },
                apply = { results ->
                    try {
                        stateStore.updateHistory {
                            ftutterHistoryAfterTabRefresh(it, results, kotlin.time.Clock.System.now().toEpochMilliseconds())
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        com.valoser.futacha.shared.util.Logger.e("Ftutter", "Failed to apply refreshed tabs", error)
                    }
                },
                onProgress = { done, total -> tabRefreshProgress = done to total }
            )
            completed = true
            // M72：原作は成功を知らせない。取得できなかったタブがある時だけ知らせる。
            if (failed > 0) notice = "タブを全て更新しました（$failed 件は取得できませんでした）"
        }
    }

}

internal fun applyFtutterBackup(
    plan: FtutterBackupPlan,
    editPreference: (String, com.valoser.futacha.shared.classic.StoredEdit) -> Unit,
    importPreferences: (suspend (Map<String, com.valoser.futacha.shared.classic.StoredEdit>) -> Unit)?,
    mediaServices: FutaberMediaServices?,
    noticeRef: StateRef<String?>,
    preferences: Map<String, String>,
    savePreference: (String, String) -> Unit,
    scope: CoroutineScope,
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
            // The tabs go to the shared tabs below (plan B7a, audit L1): the old rows are not written any more.
            val fitted = ftutterFitPreferencesForStore(plan.preferences - FTUTTER_IMPORT_TAB_KEYS)
            val importer = importPreferences
            var draftImport = plan.draftImport
            fun mergeDrafts(stored: String?): String = ftutterMergeImportedDrafts(stored, plan.importedDrafts)
                .also { draftImport = it }.encoded
            if (importer != null) {
                // The read counts are merged with what is stored when they are written, so a count written while the
                // import was being confirmed stays (re-audit L28).
                val importedUrls = plan.history.mapTo(HashSet()) { it.boardUrl }
                importer(fitted.preferences.mapValues { (key, value) ->
                    if (key == FtutterKeys.READ_COUNTS) { stored: String? ->
                        com.valoser.futacha.shared.classic.StoredRewrite.fromDisposable(ftutterMergeImportedReadCounts(value, stored, importedUrls), com.valoser.futacha.shared.classic.FTUTTER_READ_COUNTS_DISPOSABLE)
                    } else if (key == FtutterKeys.DRAFTS && plan.importedDrafts.isNotEmpty()) { stored: String? ->
                        com.valoser.futacha.shared.classic.StoredRewrite.from(readFtutterDrafts(stored), mergeDrafts(stored))
                    } else { _: String? -> com.valoser.futacha.shared.classic.StoredRewrite.replacing(value) }
                })
            } else {
                val values = fitted.preferences.toMutableMap()
                val store = mediaServices?.store
                suspend fun storedNow(key: String): String? = if (store != null) store.loadPreference(key) else preferences[key]
                if (plan.importedDrafts.isNotEmpty()) {
                    values[FtutterKeys.DRAFTS] = mergeDrafts(storedNow(FtutterKeys.DRAFTS))
                }
                // As the importer does (external review 12-07: this path wrote the plan's counts over what was stored).
                values[FtutterKeys.READ_COUNTS]?.let { planned ->
                    val importedUrls = plan.history.mapTo(HashSet()) { it.boardUrl }
                    values[FtutterKeys.READ_COUNTS] = ftutterMergeImportedReadCounts(planned, storedNow(FtutterKeys.READ_COUNTS), importedUrls)
                }
                mediaServices?.store?.savePreferences(values) ?: values.forEach { (k, v) -> savePreference(k, v) }
            }
            // The history and the tabs name boards: when the boards were not saved, neither is imported (the settings
            // above stay), and the notice says so. Importing again later merges, so nothing is doubled.
            val boardsSaved = stateStore.updateBoards { current -> ftutterMergeBackupBoards(current, plan.boards) }
            val tabsUnstarred = if (boardsSaved) {
                if (plan.history.isNotEmpty()) stateStore.importHistoryEntries(plan.history)
                ftutterImportTabs(
                    tabStore, stateStore.boards.first(), stateStore.history.first(), plan.preferences,
                    kotlin.time.Clock.System.now().toEpochMilliseconds()
                ) { key, transform ->
                    editPreference(key) { stored ->
                        val read = com.valoser.futacha.shared.classic.ftutter.readFtutterList(stored)
                        com.valoser.futacha.shared.classic.StoredRewrite.from(read, encodeFtutterList(transform(read.items)))
                    }
                }
            } else {
                0
            }
            val supplements = ftutterApplyBackupSupplements(plan.cookieHeader, mediaServices?.cookieRepository) {
                // Cookie failure must not skip the marks; report each optional stage independently.
                if (plan.marks.isEmpty()) 0 else {
                    val store = checkNotNull(mediaServices?.store)
                    plan.marks.sumOf { (url, no) -> com.valoser.futacha.shared.classic.setManualPostMark(store, url, no, true) }
                }
            }
            notice = listOfNotNull(
                ftutterImportNotice(fitted.leftOut, supplements.droppedMarks, supplements, boardsSaved = boardsSaved), draftImport?.notice,
                tabsUnstarred.takeIf { it > 0 }?.let(::ftutterUnstarredNotice)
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
internal suspend fun sendFtutterPost(
    target: FtutterPostTarget, input: FtutterPostInput,
    boards: List<BoardSummary>,
    repositoryFor: (BoardSummary) -> BoardRepository,
    stateStore: AppStateStore,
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
    val outcome = when (target) {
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
