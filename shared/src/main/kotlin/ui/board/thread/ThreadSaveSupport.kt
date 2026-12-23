package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.service.SavedMediaFile
import com.valoser.futacha.shared.service.SavedMediaType
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.ui.isDefaultManualSaveRoot
import com.valoser.futacha.shared.ui.board.buildDisplayedSavePathValue
import com.valoser.futacha.shared.ui.board.buildPostingAwareFailureMessage
import com.valoser.futacha.shared.ui.board.savedThreadCompletionSummary
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.*
import com.valoser.futacha.shared.model.*
import kotlinx.coroutines.*

internal fun isThreadSaveLocationPermissionIssue(error: Throwable): Boolean {
    val message = error.message?.cutText(8 * 1024)?.lowercase().orEmpty()
    return message.contains("cannot resolve tree uri") ||
        message.contains("write permission lost for tree uri") ||
        message.contains("please select the folder again") ||
        message.contains("invalid bookmark data") ||
        message.contains("failed to resolve bookmark") ||
        message.contains("bookmark url has no filesystem path")
}

internal fun requiresThreadManualSaveLocationSelection(
    manualSaveLocation: SaveLocation?
): Boolean {
    return manualSaveLocation !is SaveLocation.TreeUri &&
        manualSaveLocation !is SaveLocation.Path
}

internal fun shouldRequireAndroidManualSaveDirectoryChange(
    manualSaveLocation: SaveLocation?,
    manualSaveDirectory: String
): Boolean {
    return manualSaveLocation is SaveLocation.Path &&
        isDefaultManualSaveRoot(manualSaveDirectory)
}

internal enum class ThreadAutoSaveAvailability {
    MissingPage,
    OfflineCopy,
    ThreadMismatch,
    MissingDependencies,
    InProgress,
    Throttled,
    Ready
}

internal fun resolveThreadAutoSaveAvailability(
    pageThreadId: String?,
    expectedThreadId: String,
    isShowingOfflineCopy: Boolean,
    hasAutoSaveRepository: Boolean,
    hasHttpClient: Boolean,
    hasFileSystem: Boolean,
    isAutoSaveInProgress: Boolean,
    lastAutoSaveTimestampMillis: Long,
    nowMillis: Long,
    minIntervalMillis: Long
): ThreadAutoSaveAvailability {
    return when {
        pageThreadId == null -> ThreadAutoSaveAvailability.MissingPage
        isShowingOfflineCopy -> ThreadAutoSaveAvailability.OfflineCopy
        pageThreadId != expectedThreadId -> ThreadAutoSaveAvailability.ThreadMismatch
        !hasAutoSaveRepository || !hasHttpClient || !hasFileSystem -> ThreadAutoSaveAvailability.MissingDependencies
        isAutoSaveInProgress -> ThreadAutoSaveAvailability.InProgress
        minIntervalMillis > 0L &&
            elapsedThreadAutoSaveMillis(nowMillis, lastAutoSaveTimestampMillis) < minIntervalMillis ->
            ThreadAutoSaveAvailability.Throttled
        else -> ThreadAutoSaveAvailability.Ready
    }
}

private fun elapsedThreadAutoSaveMillis(nowMillis: Long, previousMillis: Long): Long {
    // The clock was set back: how long ago the last save was is not known, and it counts as long ago (auto-saving stopped
    // until the clock caught up).
    if (nowMillis < previousMillis) return Long.MAX_VALUE
    val elapsed = nowMillis - previousMillis
    return if (elapsed < 0L) Long.MAX_VALUE else elapsed
}

internal fun remainingThreadAutoSaveDelayMillis(
    nowMillis: Long,
    previousMillis: Long,
    minIntervalMillis: Long
): Long {
    val safeInterval = minIntervalMillis.coerceAtLeast(1_000L)
    val elapsed = elapsedThreadAutoSaveMillis(nowMillis, previousMillis)
    val remaining = if (elapsed >= safeInterval) 0L else safeInterval - elapsed
    return remaining.coerceIn(1_000L, safeInterval)
}

internal fun shouldStartThreadAutoSaveAfterThrottle(
    availability: ThreadAutoSaveAvailability
): Boolean {
    return availability == ThreadAutoSaveAvailability.Ready ||
        availability == ThreadAutoSaveAvailability.Throttled
}

internal data class ThreadAutoSaveCompletionState(
    val nextTimestampMillis: Long,
    val savedThread: SavedThread? = null,
    val failureMessage: String? = null,
    val failure: Throwable? = null
)

internal fun buildThreadAutoSaveFailureMessage(threadId: String): String {
    return "Auto-save failed for thread $threadId"
}

internal fun buildThreadAutoSaveIndexFailureMessage(threadId: String): String {
    return "Failed to index auto-saved thread $threadId"
}

internal fun resolveThreadAutoSaveCompletionState(
    threadId: String,
    saveResult: Result<SavedThread>,
    previousTimestampMillis: Long,
    attemptStartedAtMillis: Long,
    completionTimestampMillis: Long
): ThreadAutoSaveCompletionState {
    return saveResult.fold(
        onSuccess = { savedThread ->
            ThreadAutoSaveCompletionState(
                nextTimestampMillis = completionTimestampMillis,
                savedThread = savedThread
            )
        },
        onFailure = { error ->
            ThreadAutoSaveCompletionState(
                nextTimestampMillis = maxOf(previousTimestampMillis, attemptStartedAtMillis),
                failureMessage = buildThreadAutoSaveFailureMessage(threadId),
                failure = error
            )
        }
    )
}

/** The history refresh's fingerprint: every file of a post (the 2nd and 3rd too) and the 削除 and 隔離 marks. */
internal fun buildThreadAutoSavePostsFingerprint(posts: List<Post>): String =
    com.valoser.futacha.shared.service.threadContentFingerprint(posts)

/**
 * What the screen remembers of its last auto-save of [fingerprint]: the fingerprint alone when nothing more is owed
 * (every file saved, or a second try got no further), or it with the files still missing, so a page refreshed after the
 * network came back saves once more and fills them in.
 */
internal fun threadAutoSaveMemory(previous: String?, fingerprint: String, savedIncompleteMediaCount: Int): String {
    if (savedIncompleteMediaCount <= 0) return fingerprint
    val earlier = previous?.takeIf { it.startsWith("$fingerprint$THREAD_AUTO_SAVE_PARTIAL") }
        ?.substringAfter(THREAD_AUTO_SAVE_PARTIAL)?.toIntOrNull()
    return if (earlier != null && savedIncompleteMediaCount >= earlier) fingerprint
    else "$fingerprint$THREAD_AUTO_SAVE_PARTIAL$savedIncompleteMediaCount"
}

private const val THREAD_AUTO_SAVE_PARTIAL = "#missing:"

internal fun buildThreadSaveBusyMessage(): String = "保存処理を実行中です…"

internal fun buildThreadSaveLocationRequiredMessage(): String {
    return "保存先が未設定のため保存できません。保存先フォルダを選択してください。"
}

internal fun buildThreadSaveDefaultAndroidDirectoryMessage(): String {
    return "保存先がまだ設定されていません。Android のデフォルト保存先は見つけにくいアプリ専用領域になるため、保存前にフォルダを選択してください。"
}

internal fun buildThreadSaveUnavailableMessage(): String = "保存機能が利用できません"

internal fun buildThreadSaveNotReadyMessage(): String = "スレッドの読み込みが完了していません"

internal fun buildThreadSavePermissionLostMessage(): String {
    return "保存先の権限が失われました。フォルダを再選択してください。"
}

internal fun buildThreadSaveFailureMessage(error: Throwable): String {
    return "保存に失敗しました: ${error.message}"
}

internal fun buildThreadSaveUnexpectedErrorMessage(error: Throwable): String {
    return "エラーが発生しました: ${error.message}"
}

internal data class ThreadManualSaveSuccessState(
    val displayedSavePath: String,
    val message: String
)

internal sealed interface ThreadManualSaveUiOutcome {
    data class Success(
        val savedThread: SavedThread,
        val successState: ThreadManualSaveSuccessState,
        val indexFailureMessage: String
    ) : ThreadManualSaveUiOutcome

    data class Failure(
        val errorState: ThreadManualSaveErrorState
    ) : ThreadManualSaveUiOutcome
}

internal fun buildThreadManualSaveSuccessState(
    savedThread: SavedThread,
    manualSaveDirectory: String,
    manualSaveLocation: SaveLocation?,
    resolvedManualSaveDirectory: String?
): ThreadManualSaveSuccessState {
    val storageDirectory = savedThread.storageId
        ?: buildThreadStorageId(savedThread.boardId, savedThread.threadId)
    val displayedSavePath = buildDisplayedSavePathValue(
        manualSaveDirectory = manualSaveDirectory,
        manualSaveLocation = manualSaveLocation,
        resolvedManualSaveDirectory = resolvedManualSaveDirectory,
        relativePath = storageDirectory
    )
    return ThreadManualSaveSuccessState(
        displayedSavePath = displayedSavePath,
        message = "${savedThreadCompletionSummary(savedThread)}\n保存先: $displayedSavePath"
    )
}

internal fun buildThreadSaveCancelledMessage(): String = "保存をキャンセルしました"

internal fun buildThreadManualSaveIndexFailureMessage(threadId: String): String {
    return "Failed to index manually saved thread $threadId"
}

internal fun buildThreadManualSaveIndexWarningMessage(displayedSavePath: String): String {
    return "保存一覧に反映できませんでした: $displayedSavePath"
}

internal fun resolveThreadManualSaveCompletionMessage(
    successState: ThreadManualSaveSuccessState,
    indexResult: Result<Unit>?
): String {
    return if (indexResult?.isFailure == true) {
        successState.message + "\n" + buildThreadManualSaveIndexWarningMessage(successState.displayedSavePath)
    } else {
        successState.message
    }
}

internal data class ThreadManualSaveErrorState(
    val message: String,
    val shouldResetManualSaveDirectory: Boolean = false,
    val shouldResetSaveDirectorySelection: Boolean = false,
    val shouldOpenDirectoryPicker: Boolean = false
)

internal fun resolveThreadManualSaveErrorState(
    error: Throwable,
    isUnexpected: Boolean
): ThreadManualSaveErrorState {
    return if (isThreadSaveLocationPermissionIssue(error)) {
        ThreadManualSaveErrorState(
            message = buildThreadSavePermissionLostMessage(),
            shouldResetManualSaveDirectory = true,
            shouldResetSaveDirectorySelection = true,
            shouldOpenDirectoryPicker = true
        )
    } else {
        ThreadManualSaveErrorState(
            message = if (isUnexpected) {
                buildThreadSaveUnexpectedErrorMessage(error)
            } else {
                buildThreadSaveFailureMessage(error)
            }
        )
    }
}

internal fun resolveThreadManualSaveUiOutcome(
    saveResult: ThreadManualSaveRunResult,
    threadId: String,
    manualSaveDirectory: String,
    manualSaveLocation: SaveLocation?,
    resolvedManualSaveDirectory: String?
): ThreadManualSaveUiOutcome {
    return when (saveResult) {
        is ThreadManualSaveRunResult.Success -> ThreadManualSaveUiOutcome.Success(
            savedThread = saveResult.savedThread,
            successState = buildThreadManualSaveSuccessState(
                savedThread = saveResult.savedThread,
                manualSaveDirectory = manualSaveDirectory,
                manualSaveLocation = manualSaveLocation,
                resolvedManualSaveDirectory = resolvedManualSaveDirectory
            ),
            indexFailureMessage = buildThreadManualSaveIndexFailureMessage(threadId)
        )
        is ThreadManualSaveRunResult.Failure -> ThreadManualSaveUiOutcome.Failure(
            errorState = resolveThreadManualSaveErrorState(
                error = saveResult.error,
                isUnexpected = saveResult.isUnexpected
            )
        )
    }
}

internal data class ThreadSingleMediaSaveSuccessState(
    val mediaLabel: String,
    val displayedSavePath: String,
    val message: String
)

internal sealed interface ThreadSingleMediaSaveUiOutcome {
    data class Success(
        val successState: ThreadSingleMediaSaveSuccessState,
        val savedMedia: SavedMediaFile? = null
    ) : ThreadSingleMediaSaveUiOutcome

    data class Failure(
        val errorState: ThreadManualSaveErrorState
    ) : ThreadSingleMediaSaveUiOutcome
}

internal fun buildThreadSingleMediaSaveSuccessState(
    savedMedia: SavedMediaFile,
    manualSaveDirectory: String,
    manualSaveLocation: SaveLocation?,
    resolvedManualSaveDirectory: String?
): ThreadSingleMediaSaveSuccessState {
    val mediaLabel = when (savedMedia.mediaType) {
        SavedMediaType.VIDEO -> "動画"
        SavedMediaType.IMAGE -> "画像"
    }
    val displayedSavePath = buildDisplayedSavePathValue(
        manualSaveDirectory = manualSaveDirectory,
        manualSaveLocation = manualSaveLocation,
        resolvedManualSaveDirectory = resolvedManualSaveDirectory,
        relativePath = savedMedia.relativePath
    )
    return ThreadSingleMediaSaveSuccessState(
        mediaLabel = mediaLabel,
        displayedSavePath = displayedSavePath,
        message = "${mediaLabel}を保存しました\n保存先: $displayedSavePath\nファイルとして保存しました。写真アプリへ追加する場合は「共有」を使ってください。"
    )
}

internal fun resolveThreadSingleMediaSaveErrorState(
    error: Throwable,
    isUnexpected: Boolean
): ThreadManualSaveErrorState {
    return resolveThreadManualSaveErrorState(
        error = error,
        isUnexpected = isUnexpected
    )
}

internal fun resolveThreadSingleMediaSaveUiOutcome(
    saveResult: ThreadSingleMediaSaveRunResult,
    manualSaveDirectory: String,
    manualSaveLocation: SaveLocation?,
    resolvedManualSaveDirectory: String?
): ThreadSingleMediaSaveUiOutcome {
    return when (saveResult) {
        is ThreadSingleMediaSaveRunResult.Success -> ThreadSingleMediaSaveUiOutcome.Success(
            savedMedia = saveResult.savedMedia,
            successState = buildThreadSingleMediaSaveSuccessState(
                savedMedia = saveResult.savedMedia,
                manualSaveDirectory = manualSaveDirectory,
                manualSaveLocation = manualSaveLocation,
                resolvedManualSaveDirectory = resolvedManualSaveDirectory
            )
        )
        is ThreadSingleMediaSaveRunResult.Failure -> ThreadSingleMediaSaveUiOutcome.Failure(
            errorState = resolveThreadSingleMediaSaveErrorState(
                error = saveResult.error,
                isUnexpected = saveResult.isUnexpected
            )
        )
    }
}

internal data class ThreadAutoSaveUiApplyState(
    val nextTimestampMillis: Long,
    val savedThread: SavedThread? = null,
    val indexFailureMessage: String? = null,
    val failureMessage: String? = null,
    val failure: Throwable? = null
)

internal fun buildThreadAutoSaveUiApplyState(
    completionState: ThreadAutoSaveCompletionState,
    threadId: String
): ThreadAutoSaveUiApplyState {
    return ThreadAutoSaveUiApplyState(
        nextTimestampMillis = completionState.nextTimestampMillis,
        savedThread = completionState.savedThread,
        indexFailureMessage = completionState.savedThread?.let {
            buildThreadAutoSaveIndexFailureMessage(threadId)
        },
        failureMessage = completionState.failureMessage,
        failure = completionState.failure
    )
}

internal enum class ThreadSaveAvailability {
    Busy,
    LocationRequired,
    Unavailable,
    NotReady,
    Ready
}

internal fun resolveThreadSaveAvailability(
    isAnySaveInProgress: Boolean,
    requiresManualLocationSelection: Boolean,
    hasStorageDependencies: Boolean,
    isThreadReady: Boolean
): ThreadSaveAvailability {
    return when {
        isAnySaveInProgress -> ThreadSaveAvailability.Busy
        requiresManualLocationSelection -> ThreadSaveAvailability.LocationRequired
        !isThreadReady -> ThreadSaveAvailability.NotReady
        !hasStorageDependencies -> ThreadSaveAvailability.Unavailable
        else -> ThreadSaveAvailability.Ready
    }
}

internal fun buildThreadActionFailureMessage(failurePrefix: String, error: Throwable): String {
    return buildPostingAwareFailureMessage(
        failurePrefix = failurePrefix,
        error = error
    )
}

@Composable
internal fun ThreadSaveLocationGuideDialog(
    target: ThreadSaveLocationGuideTarget,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val title = when (target) {
        ThreadSaveLocationGuideTarget.DirectoryPicker -> "保存先を選択してください"
        ThreadSaveLocationGuideTarget.SaveSettings -> "保存先の設定が必要です"
    }
    val message = when (target) {
        ThreadSaveLocationGuideTarget.DirectoryPicker ->
            "スレ保存には書き込み可能なフォルダが必要です。次の画面で保存先フォルダを選択してください。"
        ThreadSaveLocationGuideTarget.SaveSettings ->
            "Android の既定保存先はアプリ専用領域になり、ファイラーから見つけにくい場合があります。保存前に「設定 > 保存とファイラー > スレ保存先」で保存場所を指定してください。"
    }
    val confirmLabel = when (target) {
        ThreadSaveLocationGuideTarget.DirectoryPicker -> "フォルダを選択"
        ThreadSaveLocationGuideTarget.SaveSettings -> "設定を開く"
    }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = {
            onDismiss()
        },
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = {
                onConfirm()
            }) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
            }) {
                Text("キャンセル")
            }
        }
    ) }
}
