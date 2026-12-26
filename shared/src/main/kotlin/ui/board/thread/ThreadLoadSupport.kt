package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.classic.isFallenSitePage
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.EmbeddedHtmlContent
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.statusCodeOrNull
import com.valoser.futacha.shared.ui.board.buildHistoryEntryFromPage
import com.valoser.futacha.shared.ui.board.history

internal sealed interface ThreadUiState {
    data object Loading : ThreadUiState
    data class Error(val message: String = "スレッドを読み込めませんでした", val confirmedGone: Boolean = false) : ThreadUiState
    data class Success(
        /**
         * Brought back by "更新前に戻す": an older page than the one stored. It is never written over the stored copies, and
         * it stays so whatever else changes of this state (a refresh answered 404 marked the same page fallen, and the
         * older page then replaced the newer saved posts). No default: each page says which it is.
         */
        val isRestoredSnapshot: Boolean,
        val page: ThreadPage,
        val embeddedHtml: List<EmbeddedHtmlContent> = emptyList(),
        val isArchived: Boolean = false,
        val confirmedGone: Boolean = false
    ) : ThreadUiState {
        /** The page as it may be written over the stored copies, or null for one brought back (see [isRestoredSnapshot]). */
        fun pageToStore(): ThreadPage? = page.takeUnless { isRestoredSnapshot }
    }
}

internal fun buildThreadInitialLoadErrorMessage(error: Throwable, statusCode: Int?): String {
    val message = error.message
    return when {
        error is ThreadArchivesSilentException -> THREAD_ARCHIVES_SILENT_MESSAGE
        isThreadLoadTimeout(error) -> "タイムアウト: サーバーが応答しません"
        statusCode == 404 -> "スレッドが見つかりません (404)"
        statusCode == 410 -> "スレッドは削除済みです (410)"
        statusCode != null && statusCode >= 500 -> "サーバーエラー ($statusCode)"
        message?.contains("HTTP error") == true -> "ネットワークエラー: $message"
        message?.contains("exceeds maximum") == true -> "データサイズが大きすぎます"
        else -> "スレッドを読み込めませんでした: ${message ?: "不明なエラー"}"
    }
}

internal fun buildThreadInitialLoadFailureState(
    error: Throwable,
    statusCode: Int?
): ThreadUiState.Error {
    return ThreadUiState.Error(buildThreadInitialLoadErrorMessage(error, statusCode), confirmedGone = statusCode == 404 || statusCode == 410)
}

internal data class ThreadLoadSuccessState(
    val uiState: ThreadUiState.Success,
    val historyEntry: ThreadHistoryEntry
)

internal data class ThreadLoadUiOutcome(
    val uiState: ThreadUiState? = null,
    val historyEntry: ThreadHistoryEntry? = null,
    val snackbarMessage: String? = null
)

internal fun buildThreadLoadSuccessState(
    page: ThreadPage,
    history: List<ThreadHistoryEntry>,
    threadId: String,
    threadTitle: String?,
    board: BoardSummary,
    overrideThreadUrl: String?,
    confirmAlive: Boolean = true,
    embeddedHtml: List<EmbeddedHtmlContent> = emptyList()
): ThreadLoadSuccessState {
    return ThreadLoadSuccessState(
        uiState = ThreadUiState.Success(
            isRestoredSnapshot = false,
            page = page,
            embeddedHtml = embeddedHtml
        ),
        historyEntry = buildHistoryEntryFromPage(
            page = page,
            history = history,
            threadId = threadId,
            threadTitle = threadTitle,
            board = board,
            overrideThreadUrl = overrideThreadUrl,
            confirmAlive = confirmAlive
        )
    )
}

internal fun buildThreadInitialLoadUiOutcome(
    page: ThreadPage,
    history: List<ThreadHistoryEntry>,
    threadId: String,
    threadTitle: String?,
    board: BoardSummary,
    overrideThreadUrl: String?,
    usedOffline: Boolean,
    embeddedHtml: List<EmbeddedHtmlContent> = emptyList(),
    fromArchive: Boolean = false,
    /** The local copy is shown because the server answered 404/410 (L36). */
    confirmedGone: Boolean = false
): ThreadLoadUiOutcome {
    val successState = buildThreadLoadSuccessState(
        page = page,
        embeddedHtml = embeddedHtml,
        history = history,
        threadId = threadId,
        threadTitle = threadTitle,
        board = board,
        overrideThreadUrl = overrideThreadUrl,
        // An archive copy is served because the thread is gone (404/410).
        confirmAlive = !usedOffline && !fromArchive && !page.isFallenSitePage()
    )
    // あいもげ answers a fallen thread with its posts: shown like an archive copy of a gone thread.
    val siteFallen = page.isFallenSitePage()
    return ThreadLoadUiOutcome(
        uiState = successState.uiState.copy(isArchived = fromArchive || siteFallen, confirmedGone = confirmedGone || siteFallen),
        historyEntry = successState.historyEntry
    )
}

internal fun buildThreadInitialLoadFailureUiOutcome(
    error: Throwable,
    statusCode: Int?
): ThreadLoadUiOutcome {
    val failureState = buildThreadInitialLoadFailureState(error, statusCode)
    return ThreadLoadUiOutcome(
        uiState = failureState,
        snackbarMessage = failureState.message
    )
}

internal fun buildThreadRefreshSuccessMessage(usedOffline: Boolean): String? {
    return if (usedOffline) {
        null
    } else {
        "スレッドを更新しました"
    }
}

internal fun buildThreadRefreshFailureMessage(error: Throwable, statusCode: Int?): String {
    return when {
        error is ThreadArchivesSilentException -> "更新に失敗しました: $THREAD_ARCHIVES_SILENT_MESSAGE"
        statusCode == 404 -> "更新に失敗しました: スレッドが見つかりません (404)"
        statusCode == 410 -> "更新に失敗しました: スレッドは削除済みです (410)"
        else -> "更新に失敗しました: ${error.message ?: "不明なエラー"}"
    }
}

internal fun buildThreadManualRefreshUiOutcome(
    page: ThreadPage,
    history: List<ThreadHistoryEntry>,
    threadId: String,
    threadTitle: String?,
    board: BoardSummary,
    overrideThreadUrl: String?,
    usedOffline: Boolean,
    embeddedHtml: List<EmbeddedHtmlContent> = emptyList(),
    fromArchive: Boolean = false,
    confirmedGone: Boolean = false
): ThreadLoadUiOutcome {
    val successState = buildThreadLoadSuccessState(
        page = page,
        embeddedHtml = embeddedHtml,
        history = history,
        threadId = threadId,
        threadTitle = threadTitle,
        board = board,
        overrideThreadUrl = overrideThreadUrl,
        confirmAlive = !usedOffline && !fromArchive && !page.isFallenSitePage()
    )
    // あいもげ answers a fallen thread with its posts: shown like an archive copy of a gone thread.
    val siteFallen = page.isFallenSitePage()
    return ThreadLoadUiOutcome(
        uiState = successState.uiState.copy(isArchived = fromArchive || siteFallen, confirmedGone = confirmedGone || siteFallen),
        historyEntry = successState.historyEntry,
        snackbarMessage = buildThreadRefreshSuccessMessage(usedOffline)
    )
}

internal fun buildThreadManualRefreshFailureUiOutcome(
    error: Throwable,
    statusCode: Int?
): ThreadLoadUiOutcome {
    return ThreadLoadUiOutcome(
        snackbarMessage = buildThreadRefreshFailureMessage(error, statusCode)
    )
}

internal enum class ThreadRefreshAvailability {
    Busy,
    Ready
}

internal fun resolveThreadRefreshAvailability(
    isRefreshing: Boolean
): ThreadRefreshAvailability {
    return if (isRefreshing) {
        ThreadRefreshAvailability.Busy
    } else {
        ThreadRefreshAvailability.Ready
    }
}

internal fun buildThreadRefreshBusyMessage(): String = "更新中です…"

private val THREAD_URL_ID_REGEX = Regex("""/res/(\p{Nd}+)\.html?""", RegexOption.IGNORE_CASE)

internal sealed interface ThreadRemoteFetchRequest {
    data class ByUrl(val url: String) : ThreadRemoteFetchRequest
    data class ByBoard(
        val boardUrl: String,
        val threadId: String
    ) : ThreadRemoteFetchRequest
}

internal fun resolveThreadRemoteFetchRequest(
    threadUrl: String?,
    targetThreadId: String,
    boardUrl: String
): ThreadRemoteFetchRequest {
    val normalizedUrl = threadUrl?.trim()?.takeIf { it.isNotBlank() }
    val matchedThreadId = normalizedUrl
        ?.let(THREAD_URL_ID_REGEX::find)
        ?.groupValues
        ?.getOrNull(1)
    return if (matchedThreadId == targetThreadId) {
        ThreadRemoteFetchRequest.ByUrl(normalizedUrl)
    } else {
        ThreadRemoteFetchRequest.ByBoard(
            boardUrl = boardUrl,
            threadId = targetThreadId
        )
    }
}

internal sealed interface ArchiveFallbackOutcome {
    data class Success(
        val page: ThreadPage,
        val threadUrl: String?,
        val embeddedHtml: List<EmbeddedHtmlContent> = emptyList()
    ) : ArchiveFallbackOutcome
    /** Every archive asked answered, and none has the thread. */
    data object NotFound : ArchiveFallbackOutcome
    /** There was no archive to ask, or none was asked. */
    data object NoMatch : ArchiveFallbackOutcome
    /** Some archive did not answer (no connection, a timeout, a server error): whether it has the thread is not known. */
    data object Unreached : ArchiveFallbackOutcome
}

internal data class ThreadLoadFallbackState(
    val statusCode: Int?,
    val shouldTryArchiveFallback: Boolean,
    val shouldTryOfflineFallback: Boolean,
    val shouldThrowWhenArchiveNotFound: Boolean
)

internal sealed interface ThreadLoadPostArchiveDecision {
    data class UseArchive(
        val page: ThreadPage,
        val threadUrl: String?,
        val embeddedHtml: List<EmbeddedHtmlContent> = emptyList()
    ) : ThreadLoadPostArchiveDecision
    data object TryOffline : ThreadLoadPostArchiveDecision
    data class Fail(val error: Throwable) : ThreadLoadPostArchiveDecision
}

internal sealed interface ThreadLoadPostOfflineDecision {
    data class UseOffline(
        val page: ThreadPage,
        val embeddedHtml: List<EmbeddedHtmlContent> = emptyList()
    ) : ThreadLoadPostOfflineDecision
    data class Fail(val error: Throwable) : ThreadLoadPostOfflineDecision
}

internal fun buildArchiveRefreshSuccessLogMessage(threadId: String): String {
    return "Archive refresh succeeded for $threadId"
}

internal data class ArchiveFallbackAttemptState(
    val outcome: ArchiveFallbackOutcome,
    val successLogMessage: String? = null
)

internal fun resolveArchiveFallbackAttemptState(
    threadId: String,
    threadUrl: String,
    page: ThreadPage?,
    error: Throwable?,
    embeddedHtml: List<EmbeddedHtmlContent> = emptyList()
): ArchiveFallbackAttemptState {
    val outcome = resolveArchiveThreadFetchOutcome(
        page = page,
        error = error,
        threadUrl = threadUrl,
        embeddedHtml = embeddedHtml
    )
    return ArchiveFallbackAttemptState(
        outcome = outcome,
        successLogMessage = if (page != null) buildArchiveRefreshSuccessLogMessage(threadId) else null
    )
}

internal fun resolveThreadLoadPostArchiveDecision(
    primaryError: Throwable,
    fallbackState: ThreadLoadFallbackState,
    archiveOutcome: ArchiveFallbackOutcome
): ThreadLoadPostArchiveDecision {
    return when (archiveOutcome) {
        is ArchiveFallbackOutcome.Success -> ThreadLoadPostArchiveDecision.UseArchive(
            page = archiveOutcome.page,
            threadUrl = archiveOutcome.threadUrl,
            embeddedHtml = archiveOutcome.embeddedHtml
        )
        ArchiveFallbackOutcome.NotFound -> {
            if (fallbackState.shouldThrowWhenArchiveNotFound) {
                ThreadLoadPostArchiveDecision.Fail(primaryError)
            } else if (fallbackState.shouldTryOfflineFallback) {
                ThreadLoadPostArchiveDecision.TryOffline
            } else {
                ThreadLoadPostArchiveDecision.Fail(primaryError)
            }
        }
        ArchiveFallbackOutcome.NoMatch, ArchiveFallbackOutcome.Unreached -> when {
            fallbackState.shouldTryOfflineFallback -> ThreadLoadPostArchiveDecision.TryOffline
            // The board's 404 alone would read as "in no archive either".
            archiveOutcome == ArchiveFallbackOutcome.Unreached ->
                ThreadLoadPostArchiveDecision.Fail(ThreadArchivesSilentException(primaryError))
            else -> ThreadLoadPostArchiveDecision.Fail(primaryError)
        }
    }
}

internal fun resolveThreadLoadPostOfflineDecision(
    primaryError: Throwable,
    offlinePage: ThreadPage?
): ThreadLoadPostOfflineDecision {
    return if (offlinePage != null) {
        ThreadLoadPostOfflineDecision.UseOffline(offlinePage)
    } else {
        ThreadLoadPostOfflineDecision.Fail(primaryError)
    }
}

internal fun normalizeArchiveQuery(raw: String?, maxLength: Int): String {
    if (raw.isNullOrBlank() || maxLength <= 0) return ""
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val builder = StringBuilder(minOf(trimmed.length, maxLength))
    var previousWasWhitespace = false
    for (ch in trimmed) {
        val isWhitespace = ch.isWhitespace()
        if (isWhitespace) {
            if (!previousWasWhitespace && builder.isNotEmpty()) {
                builder.append(' ')
            }
        } else {
            builder.append(ch)
            if (builder.length >= maxLength) break
        }
        previousWasWhitespace = isWhitespace
    }
    return builder.toString().trim()
}

internal fun buildArchiveFallbackQueryCandidates(
    threadId: String,
    threadTitle: String?
): List<String> {
    return buildList {
        normalizeArchiveQuery(threadId, maxLength = 64)
            .takeIf { it.isNotBlank() }
            ?.let { add(it) }
        normalizeArchiveQuery(threadTitle, maxLength = 120)
            .takeIf { it.isNotBlank() }
            ?.let { add(it) }
    }.distinct()
}

internal fun resolveArchiveThreadFetchOutcome(
    page: ThreadPage?,
    error: Throwable?,
    threadUrl: String?,
    embeddedHtml: List<EmbeddedHtmlContent> = emptyList()
): ArchiveFallbackOutcome {
    if (page != null) {
        return ArchiveFallbackOutcome.Success(
            page = page,
            threadUrl = threadUrl,
            embeddedHtml = embeddedHtml
        )
    }
    return when (error?.statusCodeOrNull()) {
        404, 410 -> ArchiveFallbackOutcome.NotFound
        else -> ArchiveFallbackOutcome.NoMatch
    }
}

/** A load timeout, typed ([ThreadLoadTimeoutException]) or by message ("timeout" / "timed out"). */
internal fun isThreadLoadTimeout(error: Throwable): Boolean {
    var current: Throwable? = error
    while (current != null) {
        if (current is ThreadLoadTimeoutException) return true
        val message = current.message?.cutText(8 * 1024)?.lowercase().orEmpty()
        if (message.contains("timeout") || message.contains("timed out")) return true
        current = current.cause
    }
    return false
}

internal fun isOfflineFallbackCandidate(error: Throwable): Boolean {
    if (error.statusCodeOrNull() != null) return true
    if (isThreadLoadTimeout(error)) return true
    var current: Throwable? = error
    while (current != null) {
        if (current is NetworkException) return true
        val message = current.message?.cutText(8 * 1024)?.lowercase().orEmpty()
        if (
            message.contains("timeout") ||
            message.contains("network") ||
            message.contains("http error") ||
            message.contains("connection") ||
            message.contains("unable to resolve") ||
            message.contains("dns") ||
            message.contains("socket")
        ) {
            return true
        }
        current = current.cause
    }
    return false
}

internal fun resolveThreadLoadFallbackState(
    error: Throwable,
    allowOfflineFallback: Boolean
): ThreadLoadFallbackState {
    val statusCode = error.statusCodeOrNull()
    val shouldTryArchiveFallback = statusCode == 404 || statusCode == 410
    val shouldTryOfflineFallback = allowOfflineFallback && isOfflineFallbackCandidate(error)
    return ThreadLoadFallbackState(
        statusCode = statusCode,
        shouldTryArchiveFallback = shouldTryArchiveFallback,
        shouldTryOfflineFallback = shouldTryOfflineFallback,
        shouldThrowWhenArchiveNotFound = !allowOfflineFallback
    )
}

internal fun shouldPreferOfflineFallbackAfterLocalStale(
    config: ThreadLoadRunnerConfig,
    fallbackState: ThreadLoadFallbackState
): Boolean {
    return config.preferOfflineFallbackAfterLocalStale &&
        fallbackState.shouldTryOfflineFallback && !fallbackState.shouldTryArchiveFallback
}

/**
 * Reconciles an archive copy of a dead thread with the page on screen, so posts
 * the archive lacks do not vanish (and an auto-save cannot drop them with their
 * media). A local copy on screen wins on shared post ids, since its media are
 * the saved files, and the result stays a local copy that auto-save skips.
 * Over a remote page, the archive wins and the screen only fills its gaps.
 */
internal fun reconcileArchiveLoadWithVisiblePage(
    result: ThreadLoadExecutionResult,
    expectedThreadId: String,
    visiblePage: ThreadPage?,
    visibleIsLocalCopy: Boolean
): ThreadLoadExecutionResult {
    if (!result.fromArchive || result.usedOffline) return result
    val shown = ArchivedThreadCopy(result.page, expectedThreadId).over(visiblePage, visibleIsLocalCopy)
    if (shown === result.page) return result
    return if (visibleIsLocalCopy) result.copy(page = shown, usedOffline = true) else result.copy(page = shown)
}

/**
 * An archive's copy of a thread. The page itself is not to be had: only [over] gives one, so no screen can put a copy
 * holding fewer posts in place of the fuller page it shows (a save after that lost the posts for good).
 */
internal class ArchivedThreadCopy(private val page: ThreadPage, private val threadId: String) {
    /**
     * The page to show in place of [visible]. The archive wins on a post both hold and [visible] fills its gaps; a local
     * copy on screen ([visibleIsLocalCopy]) wins instead, since its media are the saved files.
     */
    fun over(visible: ThreadPage?, visibleIsLocalCopy: Boolean): ThreadPage {
        if (visible == null || visible.threadId != threadId || visible.posts.isEmpty()) return page
        if (visibleIsLocalCopy) return com.valoser.futacha.shared.ui.toshiaki.mergeCompatThreadPages(visible, listOf(page))
        val archiveIds = page.posts.mapTo(HashSet()) { it.id }
        if (visible.posts.all { it.id in archiveIds }) return page
        return com.valoser.futacha.shared.ui.toshiaki.mergeCompatThreadPages(page, listOf(visible))
    }

    /** The same copy with its page changed by [change]. */
    fun with(change: (ThreadPage) -> ThreadPage) = ArchivedThreadCopy(change(page), threadId)
}
