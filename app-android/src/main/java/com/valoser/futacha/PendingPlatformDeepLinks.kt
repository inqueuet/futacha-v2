package com.valoser.futacha

internal const val MAX_PLATFORM_DEEP_LINK_CHARS = 8_192

internal fun String?.boundedPlatformDeepLinkOrNull(): String? =
    this?.takeIf { it.length in 1..MAX_PLATFORM_DEEP_LINK_CHARS }

/** The canonical launcher shortcut link (10-14), or null for anything that is not one. */
internal fun String?.platformShortcutLinkOrNull(): String? =
    com.valoser.futacha.shared.ui.PlatformShortcut.parse(this)?.link

/**
 * Whether a link from outside names its host and nothing in front of it: no user part (`user@host`) and no backslash.
 * Android's Uri and OkHttp read `https://evil.example\@may.2chan.net/...` differently (OkHttp takes the backslash for a
 * slash and goes to evil.example), so a link whose host check passed could be fetched from another host.
 */
internal fun incomingLinkNamesOnlyItsHost(raw: String): Boolean {
    if ('\\' in raw) return false
    val authority = raw.substringAfter("://", missingDelimiterValue = "").substringBefore('/').substringBefore('?').substringBefore('#')
    return '@' !in authority
}

/** The hosts whose thread links open in the app: Futaba's, and ふたボード's with addresses of the same shape. */
internal fun isTrustedFutabaDeepLinkHost(host: String?): Boolean {
    val normalized = host?.lowercase() ?: return false
    return normalized == "2chan.net" || normalized.endsWith(".2chan.net") ||
        normalized == com.valoser.futacha.shared.site.FUTABOARD_HOST
}

/**
 * Activity-owned inbox for platform navigation intents.
 *
 * Each recognized channel is last-wins. Consumption is compare-and-clear so a
 * callback for an older Compose effect cannot erase a newer onNewIntent value.
 */
internal data class PendingPlatformDeepLinks(
    val ai: String? = null,
    val thread: String? = null,
    /** A launcher shortcut (`futacha://shortcut/...`, 10-14). */
    val shortcut: String? = null,
    /** 12-8: the continue-reading shortcut's post for [thread]; it comes and goes with [thread]. */
    val threadReadAloudPostId: String? = null
) {
    val hasAny: Boolean get() = ai != null || thread != null || shortcut != null

    fun withIncoming(
        ai: String?,
        thread: String?,
        shortcut: String? = null,
        threadReadAloudPostId: String? = null
    ): PendingPlatformDeepLinks {
        val incomingThread = thread.boundedPlatformDeepLinkOrNull()
        return copy(
            ai = ai.boundedPlatformDeepLinkOrNull() ?: this.ai,
            thread = incomingThread ?: this.thread,
            shortcut = shortcut.boundedPlatformDeepLinkOrNull() ?: this.shortcut,
            threadReadAloudPostId = if (incomingThread != null) {
                com.valoser.futacha.shared.audio.readAloudContinuePostIdOrNull(threadReadAloudPostId)
            } else this.threadReadAloudPostId
        )
    }

    fun consumeShortcut(value: String): PendingPlatformDeepLinks =
        if (shortcut == value) copy(shortcut = null) else this

    fun consumeAi(value: String): PendingPlatformDeepLinks =
        if (ai == value) copy(ai = null) else this

    fun consumeThread(value: String): PendingPlatformDeepLinks =
        if (thread == value) copy(thread = null, threadReadAloudPostId = null) else this
}
