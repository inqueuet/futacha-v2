package com.valoser.futacha

import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutAction
import com.valoser.futacha.shared.state.threadHistoryKey

/** The label the continue-reading shortcut has when it carries no thread title. */
internal const val CONTINUE_READING_PLAIN_LABEL = "読み上げの続き"

/**
 * The continue-reading shortcut as the launcher shows it now. One id: the same shortcut can be dynamic, pinned to the
 * home screen, or both, and a pinned one stays after the dynamic one is removed.
 */
internal data class ShownContinueShortcut(
    val threadUrl: String?,
    val postId: String?,
    val longLabel: String,
    val dynamic: Boolean,
    val pinned: Boolean,
    /**
     * The shortcut's thread was in a history when it was last shown or marked: only then does its thread leaving every
     * history take it off. A thread never in a history (a saved thread read aloud) keeps its shortcut. The mark is kept
     * by the launcher itself, so it holds after the process is gone.
     */
    val inHistory: Boolean,
)

/**
 * The launcher, as the continue-reading shortcut's owner asks it. Each change answers whether the launcher took it; a
 * change that returns true is still read back with [shown] before it counts (a launcher can take a change and show
 * the old one). Any of them may throw.
 */
internal interface ContinueShortcutLauncher {
    /** The shortcut with the continue-reading id, pinned ones included; null when the launcher shows none. */
    fun shown(): ShownContinueShortcut?
    /** Adds or replaces the dynamic shortcut (and a pinned one of the same id). */
    fun push(show: ReadAloudContinueShortcutAction.Show, titleHidden: Boolean, inHistory: Boolean): Boolean
    /** Changes the shown shortcut in place (pinned ones too) without making it dynamic. */
    fun update(show: ReadAloudContinueShortcutAction.Show, titleHidden: Boolean, inHistory: Boolean): Boolean
    /** Changes the shown shortcut in place to open the app, with no thread and no title. */
    fun updateToNoThread(): Boolean
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    fun removeDynamic(): Boolean
}

/**
 * Owns the continue-reading shortcut. What was asked is kept apart from what the launcher shows:
 * - asked: titles hidden while the app lock is set; no shortcut to a thread that left every history;
 * - shown: read back from the launcher after every change, the pinned shortcut included.
 *
 * Earlier the hide changed a flag first and looked only at the dynamic shortcut: a pinned one kept its title and its
 * thread after the history was deleted and the lock set, and a hide the launcher refused or failed was never tried again
 * (the flag said hidden, and a pause at the same post showed nothing new).
 *
 * "Left every history" is decided from the whole of what the histories hold now ([historyNow]) and the shortcut's own
 * mark ([ShownContinueShortcut.inHistory]), never from a list of threads that left: that list was cut to its newest 256
 * before the launcher was asked, so a deletion of 257 threads or more kept the shortcut's thread and its title, and the
 * list was lost with the process, so a deletion the launcher had not taken yet was never tried again. Nothing is cut,
 * and the next start decides the same from the launcher's mark and the histories it reads.
 *
 * Runs only on one thread (the caller's worker). A change the launcher refused, failed, or did not show is tried
 * again after [later]'s delay, doubling from 1 s up to 1 min, until the launcher shows what was asked; each new
 * request tries at once.
 */
internal class ContinueShortcutOwner(
    private val launcher: ContinueShortcutLauncher,
    private val later: (delayMillis: Long, retry: () -> Unit) -> Unit,
    /**
     * Whether the thread's title stays off the launcher now, read at each change: the app's one answer for every place
     * outside ([com.valoser.futacha.shared.service.TitlesOutsideTheApp], hidden until the app read the lock setting).
     * No default: the owner kept a flag of its own that started shown, so a start whose read of the lock failed showed
     * the title under the lock.
     */
    private val titleHidden: () -> Boolean,
    private val onFailure: (Throwable) -> Unit = {},
) {
    /** The history keys of every thread in some mode's history now; null until the histories were read once. */
    private var historyKeys: Set<String>? = null
    private var retryPending = false
    private var retryDelayMillis = 0L

    /** The dynamic shortcut the launcher shows now (what the reader's tracker compares with), or null. */
    fun shownDynamic(): ShownContinueShortcut? =
        runCatching { launcher.shown() }.onFailure(onFailure).getOrNull()?.takeIf { it.dynamic }

    /** Whether the title is hidden may have changed ([titleHidden]): what the launcher shows is made as asked again. */
    fun titlesChanged() {
        keepAsAsked()
    }

    /**
     * The threads in at least one mode's history now ([threadHistoryKey] keys), as a whole. Kept by reference (the
     * caller's set, not a copy); the next one replaces it.
     */
    fun historyNow(keys: Set<String>) {
        historyKeys = keys
        keepAsAsked()
    }

    fun apply(action: ReadAloudContinueShortcutAction) {
        // A show or a removal the launcher did not take is not tried again: the reader's next change shows anew. What must
        // hold (no title under the lock, no thread that left every history) is read back and kept by keepAsAsked.
        val _ = when (action) {
            is ReadAloudContinueShortcutAction.Show -> attempt { launcher.push(action, titleHidden(), inHistory(action.threadUrl) == true) }
            ReadAloudContinueShortcutAction.Remove -> attempt { launcher.removeDynamic() }
            ReadAloudContinueShortcutAction.None -> false
        }
        keepAsAsked()
    }

    private fun attempt(change: () -> Boolean): Boolean = runCatching(change).onFailure(onFailure).getOrDefault(false)

    private fun keepAsAsked() {
        val done = runCatching { makeAsAsked() }.onFailure(onFailure).getOrDefault(false)
        if (done) {
            retryDelayMillis = 0L
            return
        }
        if (retryPending) return
        retryPending = true
        retryDelayMillis = (retryDelayMillis * 2).coerceIn(FIRST_RETRY_MILLIS, MAX_RETRY_MILLIS)
        later(retryDelayMillis) {
            retryPending = false
            keepAsAsked()
        }
    }

    /**
     * True once the launcher shows nothing against what was asked. Each turn reads what the launcher shows (its own
     * answer, not the request's) and makes the first change still needed. A change still needed right after it was
     * made (the launcher took it and shows the old one) is tried again later, not at once.
     */
    private fun makeAsAsked(): Boolean {
        var made: Change? = null
        repeat(Change.entries.size + 1) {
            val shown = launcher.shown() ?: return true
            val (change, make) = changeNeeded(shown) ?: return true
            if (change == made) return false
            if (!make()) return false
            made = change
        }
        return false
    }

    private enum class Change { TAKE_OFF_THE_DYNAMIC, TAKE_THE_THREAD_OFF_THE_PINNED, MARK, HIDE_THE_TITLE }

    /** The first change [shown] needs, or null when it is as asked. */
    private fun changeNeeded(shown: ShownContinueShortcut): Pair<Change, () -> Boolean>? {
        val url = shown.threadUrl
        val inHistory = url?.let(::inHistory)
        val sameThread = { title: String -> ReadAloudContinueShortcutAction.Show(url!!, title, shown.postId) }
        val keptTitle = shown.longLabel.takeUnless { it == CONTINUE_READING_PLAIN_LABEL }.orEmpty()
        return when {
            // It was in a history and is in none now (null: not read yet, decided once read).
            url != null && shown.inHistory && inHistory == false ->
                if (shown.dynamic) Change.TAKE_OFF_THE_DYNAMIC to launcher::removeDynamic
                else Change.TAKE_THE_THREAD_OFF_THE_PINNED to launcher::updateToNoThread
            // In a history now but not marked (shown before the histories were read, or by an older version): marked,
            // so its leaving is told also after a restart.
            url != null && !shown.inHistory && inHistory == true ->
                Change.MARK to { change(shown, sameThread(keptTitle), inHistory = true) }
            titleHidden() && shown.longLabel != CONTINUE_READING_PLAIN_LABEL ->
                Change.HIDE_THE_TITLE to if (url == null) launcher::updateToNoThread else { { change(shown, sameThread(""), shown.inHistory) } }
            else -> null
        }
    }

    private fun change(shown: ShownContinueShortcut, show: ReadAloudContinueShortcutAction.Show, inHistory: Boolean): Boolean =
        if (shown.dynamic) launcher.push(show, titleHidden(), inHistory) else launcher.update(show, titleHidden(), inHistory)

    /** Whether [threadUrl]'s thread is in some history now; null before the histories were read or for no thread of a site. */
    private fun inHistory(threadUrl: String): Boolean? {
        val keys = historyKeys ?: return null
        val key = threadHistoryKey(threadUrl) ?: return null
        return key in keys
    }

    private companion object {
        const val FIRST_RETRY_MILLIS = 1_000L
        const val MAX_RETRY_MILLIS = 60_000L
    }
}
