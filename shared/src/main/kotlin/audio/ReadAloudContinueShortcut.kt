package com.valoser.futacha.shared.audio

import com.valoser.futacha.shared.compat.siteCanonicalBoardUrlOf
import com.valoser.futacha.shared.compat.siteThreadUrlOnBoard

/** The thread's own URL on its board (Futaba or あいもげ), or null when the board URL is not a site board. */
fun readAloudThreadUrl(boardUrl: String?, threadId: String): String? {
    if (threadId.isBlank()) return null
    val canonical = boardUrl?.let(::siteCanonicalBoardUrlOf) ?: return null
    return siteThreadUrlOnBoard(canonical, threadId)
}

/** What the launcher's "continue reading" shortcut should do after a change of the reader (11-6, S-3). */
sealed interface ReadAloudContinueShortcutAction {
    /** Show (or replace) the one shortcut: open [threadUrl], titled [title], at [postId] when known (12-8). */
    data class Show(val threadUrl: String, val title: String, val postId: String? = null) : ReadAloudContinueShortcutAction
    data object Remove : ReadAloudContinueShortcutAction
    data object None : ReadAloudContinueShortcutAction
}

/**
 * Follows [ReadAloudMediaControl]'s current reader and says when the shortcut changes:
 * - a reader pauses, or leaves the screen part way through: show the shortcut for that thread;
 * - a reader leaves having reached the last post: remove that thread's shortcut (it was read to the end);
 * - reading on, or an idle screen: no change.
 * Repeating the same thread shows nothing new. Only thread URLs from the app's own screens get here; the shortcut opens
 * them through the ordinary external link entry, which checks them again.
 *
 * What the launcher shows now is asked each time ([installedUrl]) instead of remembered here (Phase 11 audit): the
 * memory was empty after a restart, so a thread read to its end kept its shortcut; it did not know when the system
 * had dropped the shortcut, so pausing the same thread again showed nothing; and finishing thread B removed the
 * shortcut of thread A.
 */
class ReadAloudContinueShortcutTracker {
    private var reading: ReadAloudMediaControl.State? = null
    /** P12-18: the thread (its history key) that left every history while it was being read: not shown again. */
    private var forgotten: String? = null

    /**
     * P12-18: threads that left every mode's history ([com.valoser.futacha.shared.state.threadHistoryKey] keys). The
     * thread being read among them is forgotten: stopping or leaving it no longer brings its shortcut back, until the
     * reader moves to another thread or stops.
     */
    fun forget(leftEveryHistory: Set<String>) {
        val url = reading?.threadUrl ?: return
        val key = com.valoser.futacha.shared.state.threadHistoryKey(url) ?: return
        if (key !in leftEveryHistory) return
        reading = null
        forgotten = key
    }

    /**
     * [installedUrl]: the thread the launcher's shortcut opens now, or null when there is none; [installedPostId]: the
     * post it opens at (12-8). The same thread at another post is shown again, so the shortcut follows the reader.
     */
    fun onChange(
        current: ReadAloudMediaControl.State?,
        installedUrl: String?,
        installedPostId: String? = null
    ): ReadAloudContinueShortcutAction {
        val active = current?.takeIf { !it.idle && !it.threadUrl.isNullOrBlank() }
        forgotten?.let { key ->
            if (active != null && active.threadUrl?.let { com.valoser.futacha.shared.state.threadHistoryKey(it) } == key) {
                return ReadAloudContinueShortcutAction.None
            }
            forgotten = null
        }
        if (active != null) {
            reading = active
            return if (active.isPlaying) ReadAloudContinueShortcutAction.None else show(active, installedUrl, installedPostId)
        }
        val left = reading ?: return ReadAloudContinueShortcutAction.None
        reading = null
        return if (left.total > 0 && left.index >= left.total - 1) {
            if (installedUrl != null && installedUrl == left.threadUrl) ReadAloudContinueShortcutAction.Remove
            else ReadAloudContinueShortcutAction.None
        } else {
            show(left, installedUrl, installedPostId)
        }
    }

    private fun show(state: ReadAloudMediaControl.State, installedUrl: String?, installedPostId: String?): ReadAloudContinueShortcutAction {
        val url = state.threadUrl ?: return ReadAloudContinueShortcutAction.None
        val postId = readAloudContinuePostIdOrNull(state.postId)
        if (url == installedUrl && postId == installedPostId) return ReadAloudContinueShortcutAction.None
        return ReadAloudContinueShortcutAction.Show(url, state.title, postId)
    }
}

/**
 * 12-8: a post id the continue-reading shortcut may carry (and the thread-open entry accepts from outside): a Futaba
 * number or an あいもげ id, short and of plain characters; anything else is null and the thread opens as without it.
 */
fun readAloudContinuePostIdOrNull(value: String?): String? =
    value?.takeIf { it.length in 1..MAX_READ_ALOUD_CONTINUE_POST_ID_CHARS && it.all { c -> c.isLetterOrDigit() && c.code < 128 || c == '-' || c == '_' } }

private const val MAX_READ_ALOUD_CONTINUE_POST_ID_CHARS = 64
