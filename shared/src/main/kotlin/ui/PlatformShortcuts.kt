package com.valoser.futacha.shared.ui

/**
 * Launcher shortcuts (Phase 10, 10-14). The launcher sends `futacha://shortcut/<path>` to the app; anything
 * else, including extra parts, query or fragment, is ignored.
 *
 * ふたちゃ mode opens the matching screen. The other modes have no such screen and only open their first
 * screen (decision S-2): the mode is never switched by a shortcut.
 */
enum class PlatformShortcut(val path: String) {
    /** The board list, where the history with its new-reply counts is. */
    NEW("new"),
    /** The saved-thread list. */
    SAVED("saved");

    val link: String get() = "$SCHEME://$HOST/$path"

    companion object {
        const val SCHEME = "futacha"
        const val HOST = "shortcut"

        fun parse(raw: String?): PlatformShortcut? {
            if (raw == null) return null
            return entries.firstOrNull { raw == it.link || raw == it.link + "/" }
        }
    }
}

/** What ふたちゃ mode shows for [shortcut]: the root (board list) or the saved-thread list. */
internal fun futachaNavigationForShortcut(shortcut: PlatformShortcut): FutachaNavigationState = when (shortcut) {
    PlatformShortcut.NEW -> FutachaNavigationState()
    PlatformShortcut.SAVED -> FutachaNavigationState(isSavedThreadsVisible = true)
}

/**
 * NAV-06: a shortcut moves away from the screen the way a link does. It waits for a post being sent (L30: leaving
 * cancels the send, which may already have reached the server), and closes the settings an AI command opened, so the
 * screen it opens is not left behind them.
 */
internal suspend fun openFutachaShortcut(
    shortcut: PlatformShortcut,
    postingInFlight: PostingInFlight?,
    closeAiSettings: () -> Unit,
    navigate: (FutachaNavigationState) -> Unit
) {
    postingInFlight?.awaitIdle()
    closeAiSettings()
    navigate(futachaNavigationForShortcut(shortcut))
}
