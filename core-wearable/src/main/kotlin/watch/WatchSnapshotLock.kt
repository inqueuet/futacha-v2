package com.valoser.futacha.shared.watch

/** What a thread on the watch is called while the app lock is set: its title stays on the phone. */
const val WATCH_LOCKED_THREAD_TITLE = "（ロック中）"

/**
 * The snapshot as it may be shown outside the phone now: while [titlesHiddenNow] (the app lock is set) nothing in it says
 * what is read. The watch list keeps only its totals (as it is built under the lock), and every thread of the history
 * keeps its counts and address but not its title, picture or preview (the tile shows the first thread's title). The phone
 * reads it right before a snapshot is encoded and again before it is written (the inputs were taken before the lock was
 * set); the watch reads it for a snapshot made before a lock it was told of, and for the one it holds when told. An older
 * watch shows what it is sent, so the titles are not sent at all. Before, only the watch list was hidden and the history's
 * titles and previews and the tile's title stayed readable on the wrist.
 */
fun WatchSnapshot.asAllowedNow(titlesHiddenNow: Boolean): WatchSnapshot {
    if (!titlesHiddenNow) return this
    val list = watchList?.let { list ->
        if (list.titlesHidden) list else list.copy(watchWordMatches = emptyList(), patrol = emptyList(), titlesHidden = true)
    }
    val hidden = threads.map { it.withoutWhatIsRead() }
    if (list == watchList && hidden == threads) return this
    return copy(watchList = list, threads = hidden)
}

/**
 * Whether what is read in this thread is hidden from the watch (the phone's lock): opening it shows nothing read, so it
 * marks nothing read on its own, only by an explicit action (before, choosing the row recorded it read before anything
 * was shown, and the replies stayed read after the lock was taken off).
 */
val WatchThreadSummary.whatIsReadHidden: Boolean get() = withoutWhatIsRead() == this

private fun WatchThreadSummary.withoutWhatIsRead(): WatchThreadSummary =
    if (title == WATCH_LOCKED_THREAD_TITLE && thumbnailUrl == null && previewPosts.isEmpty()) this
    else copy(title = WATCH_LOCKED_THREAD_TITLE, thumbnailUrl = null, previewPosts = emptyList())
