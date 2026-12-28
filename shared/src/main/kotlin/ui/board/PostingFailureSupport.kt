package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.site.boardSiteOf
import com.valoser.futacha.shared.network.aimoge.aimogeApiException
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import com.valoser.futacha.shared.network.HttpBoardApiPostingFailureKind
import com.valoser.futacha.shared.network.classifyHttpBoardApiPostingFailure

private val postingFailureEquivalentPrefixes = mapOf(
    "返信の送信に失敗しました" to listOf("返信に失敗しました"),
    "スレッド作成に失敗しました" to listOf("スレッド作成に失敗しました")
)
internal const val POSTING_FAILURE_COOKIE_ACTION_LABEL = "Cookie"
private const val POSTING_FAILURE_UI_DETAIL_MAX_CHARS = 500

internal fun buildPostingAwareFailureMessage(
    failurePrefix: String,
    error: Throwable,
    fallbackDetail: String? = null
): String {
    // Its own words say to look before sending again; "…できませんでした" in front of them would say it failed.
    if (com.valoser.futacha.shared.network.actionResultIsUnknown(error) ||
        error is com.valoser.futacha.shared.repo.aimoge.AimogeUnconfirmedWriteException
    ) {
        return error.message.orEmpty().cutText(POSTING_FAILURE_UI_DETAIL_MAX_CHARS)
    }
    val detail = error.message
        ?.cutText(POSTING_FAILURE_UI_DETAIL_MAX_CHARS)
        ?.trim()
        .takeUnless { it.isNullOrEmpty() }
        ?: fallbackDetail.orEmpty().cutText(POSTING_FAILURE_UI_DETAIL_MAX_CHARS).trim()
    if (detail.isEmpty()) {
        return failurePrefix
    }
    if (detail.startsWith(failurePrefix)) {
        return detail
    }
    val equivalentPrefixes = postingFailureEquivalentPrefixes[failurePrefix].orEmpty()
    if (equivalentPrefixes.any { detail.startsWith(it) }) {
        return detail
    }
    return "$failurePrefix: $detail"
}

internal fun shouldOfferCookieManagerForPostingFailure(error: Throwable, boardUrl: String? = null): Boolean {
    // A post whose result is not known was not refused: nothing to set right in the cookies.
    if (postFailureOf(error) is PostFailure.Unknown) return false
    // あいもげ has no Futaba cookies: its failures never lead to the cookie screen, whatever words they use (AM-B4).
    if (error.aimogeApiException() != null) return false
    // Nor ふたボード's: what it asks for is its own check, shown at the write.
    if (boardUrl != null && boardSiteOf(boardUrl) != BoardSite.FUTABA) return false
    val detail = error.message
        ?.cutText(POSTING_FAILURE_UI_DETAIL_MAX_CHARS)
        ?.trim()
        .orEmpty()
    if (detail.isEmpty()) {
        return false
    }
    return when (classifyHttpBoardApiPostingFailure(detail)) {
        HttpBoardApiPostingFailureKind.COOKIE_RESET_REQUIRED -> true
        else -> false
    }
}

internal suspend fun showPostingFailureSnackbar(
    snackbarHostState: SnackbarHostState,
    message: String,
    error: Throwable,
    onOpenCookieManager: (() -> Unit)?
) {
    // A post whose result is not known decides whether the person sends again: it stays until they close it.
    if (postFailureOf(error) is PostFailure.Unknown) {
        val _ = snackbarHostState.showSnackbar(message = message, withDismissAction = true, duration = SnackbarDuration.Indefinite)
        return
    }
    if (onOpenCookieManager == null || !shouldOfferCookieManagerForPostingFailure(error)) {
        snackbarHostState.showSnackbar(message)
        return
    }
    val result = snackbarHostState.showSnackbar(
        message = message,
        actionLabel = POSTING_FAILURE_COOKIE_ACTION_LABEL,
        withDismissAction = true,
        duration = SnackbarDuration.Long
    )
    if (result == SnackbarResult.ActionPerformed) {
        onOpenCookieManager()
    }
}
