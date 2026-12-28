package com.valoser.futacha.shared.classic

/** Metadata refreshes must not change the user's browsing order or read position. */
fun mergeCompatHistoryEntry(
    incoming: ClassicHistoryEntry,
    current: ClassicHistoryEntry?,
    recordVisit: Boolean = false
): ClassicHistoryEntry {
    current ?: return incoming
    val metadata = if (recordVisit && current.contentUpdatedAtEpochMillis > incoming.contentUpdatedAtEpochMillis) current else incoming
    return metadata.copy(
        title = classicTitleOf(metadata.title, current.title),
        scrollAnchor = current.scrollAnchor,
        lastVisitedEpochMillis = if (recordVisit) {
            maxOf(current.lastVisitedEpochMillis, incoming.lastVisitedEpochMillis)
        } else current.lastVisitedEpochMillis
    )
}

fun ClassicTab.toVisitedHistoryEntry(visitedAtEpochMillis: Long) = ClassicHistoryEntry(
    canonicalUrl = canonicalUrl,
    originalUrl = originalUrl,
    boardKey = boardKey,
    boardName = boardName,
    threadNo = threadNo,
    title = title,
    thumbnailUrl = thumbnailUrl,
    replyCount = replyCount,
    contentUpdatedAtEpochMillis = contentUpdatedAtEpochMillis,
    scrollAnchor = scrollAnchor,
    lastVisitedEpochMillis = visitedAtEpochMillis
)
