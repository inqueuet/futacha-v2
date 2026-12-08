package com.valoser.futacha.shared.watch

/** A title is cut to this many characters before any match is dropped (audit 08). */
const val WATCH_ALERT_FITTED_TITLE_CHARS = 48
const val WATCH_ALERT_FITTED_BOARD_NAME_CHARS = 24

/**
 * [alert] as it fits in [maxBytes] by [size] (audit 08: one over-long list was dropped whole, so no notification came).
 * Titles and board names are cut first, then matches are dropped from the end; [WatchAlert.totalMatches] keeps the full
 * count. Null only when even one shortened match does not fit.
 */
fun fitWatchAlertWithinPayload(alert: WatchAlert, maxBytes: Int, size: (WatchAlert) -> Int): WatchAlert? {
    if (size(alert) <= maxBytes) return alert
    val shortened = alert.copy(matches = alert.matches.map { match ->
        match.copy(
            title = match.title.cutForWatch(WATCH_ALERT_FITTED_TITLE_CHARS),
            boardName = match.boardName.cutForWatch(WATCH_ALERT_FITTED_BOARD_NAME_CHARS)
        )
    })
    if (size(shortened) <= maxBytes) return shortened
    for (count in shortened.matches.size - 1 downTo 1) {
        val fewer = shortened.copy(matches = shortened.matches.take(count))
        if (size(fewer) <= maxBytes) return fewer
    }
    return null
}

/** At most [maxChars] characters, ending in "…" when cut, never splitting a surrogate pair. */
internal fun String.cutForWatch(maxChars: Int): String {
    if (length <= maxChars) return this
    var end = (maxChars - 1).coerceAtLeast(0)
    if (end > 0 && this[end - 1].isHighSurrogate()) end--
    return substring(0, end) + "…"
}

/**
 * The snapshot as sent to the watch (audit 23): the watch-word list and the thumbnail URLs are emptied, as no watch
 * shows them (the Android watch never read them). Their keys stay, so an older watch, which needs them present,
 * still decodes the snapshot.
 */
fun WatchSnapshot.withoutFieldsTheWatchDoesNotShow(): WatchSnapshot = copy(
    watchWords = emptyList(),
    threads = threads.map { if (it.thumbnailUrl == null) it else it.copy(thumbnailUrl = null) }
)
