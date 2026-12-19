package com.valoser.futacha.shared.ui.board

import kotlinx.datetime.format
import com.valoser.futacha.shared.util.DateText
import com.valoser.futacha.shared.network.StoredCookie
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

data class CookieDomainSection(
    val domain: String,
    val cookies: List<StoredCookie>
)

internal data class CookieReloadState(
    val reloadGeneration: Long,
    val isLoading: Boolean
)

/**
 * When the Cookie screen offers clearing every cookie. Each screen that shows it decides; there is no default.
 */
enum class CookieClearAll {
    /**
     * Always, whatever the list shows: the WebView's store may hold cookies the app's list never shows (an image search
     * site's own, or what is left after the last listed one was deleted), and a list that could not be read says nothing.
     */
    Always,

    /** Only while the app's list shows cookies: the look the frozen modes had, kept until their owner decides. */
    WhileListed,
}

internal data class CookieReloadResult(
    /** Null when the list could not be read. */
    val cookies: List<StoredCookie>?,
    val isLoading: Boolean,
    val shouldApply: Boolean
)

internal sealed interface CookieManagementContentState {
    data object Loading : CookieManagementContentState
    data object Empty : CookieManagementContentState

    /** The list could not be read: not the same as no cookies. */
    data object Unreadable : CookieManagementContentState
    data class Data(val sections: List<CookieDomainSection>) : CookieManagementContentState
}

internal fun buildCookieDomainSections(cookies: List<StoredCookie>): List<CookieDomainSection> {
    return cookies
        .groupBy { it.domain }
        .map { (domain, domainCookies) ->
            CookieDomainSection(domain = domain, cookies = domainCookies)
        }
}

internal fun beginCookieReload(
    reloadGeneration: Long
): CookieReloadState {
    return CookieReloadState(
        reloadGeneration = reloadGeneration + 1L,
        isLoading = true
    )
}

internal fun applyCookieReloadResult(
    currentGeneration: Long,
    requestGeneration: Long,
    cookies: List<StoredCookie>?,
    isLoading: Boolean
): CookieReloadResult {
    val shouldApply = currentGeneration == requestGeneration
    return CookieReloadResult(
        cookies = cookies,
        isLoading = if (shouldApply) false else isLoading,
        shouldApply = shouldApply
    )
}

/** [cookies] null: the list could not be read. */
internal fun resolveCookieManagementContentState(
    isLoading: Boolean,
    cookies: List<StoredCookie>?
): CookieManagementContentState {
    return when {
        isLoading -> CookieManagementContentState.Loading
        cookies == null -> CookieManagementContentState.Unreadable
        cookies.isEmpty() -> CookieManagementContentState.Empty
        else -> CookieManagementContentState.Data(buildCookieDomainSections(cookies))
    }
}

/** [cookies] null: the list could not be read. */
internal fun shouldShowCookieClearAllAction(clearAll: CookieClearAll, cookies: List<StoredCookie>?): Boolean =
    when (clearAll) {
        CookieClearAll.Always -> true
        CookieClearAll.WhileListed -> !cookies.isNullOrEmpty()
    }

internal fun buildCookieDeleteMessage(name: String): String {
    return "削除しました: $name"
}

internal fun buildCookieClearAllMessage(): String {
    return "すべてのCookieを削除しました"
}

internal fun formatCookieExpiresLabel(
    expiresAtMillis: Long?,
    timeZone: TimeZone
): String {
    if (expiresAtMillis == null) return "セッション"
    val instant = Instant.fromEpochMilliseconds(expiresAtMillis)
    val local = instant.toLocalDateTime(timeZone)
    return local.format(DateText.SLASH_DATE_MINUTE)
}
