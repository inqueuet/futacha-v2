package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.util.isWithinEpochInterval

/**
 * [update] laid over the threads. [byNumber]: the update passed the phone's numbering (newer than every one applied), so
 * it is taken as it is: the clocks are not compared again (a phone clock set back a little kept a newer stop from taking
 * effect). Otherwise a status newer by the clock than the update stays.
 */
fun WatchSnapshot.withReadAloudStatusUpdate(
    update: WatchReadAloudStatusUpdate,
    nowMillis: Long,
    byNumber: Boolean
): WatchSnapshot {
    val activeStatus = update.status?.takeIf { it.isFreshAt(nowMillis) }
    val updatedThreads = threads.map { thread ->
        val key = WatchThreadKey(
            boardId = thread.boardId,
            boardUrl = thread.boardUrl,
            threadId = thread.threadId
        )
        val currentStatus = thread.readAloudStatus
        val nextStatus = when {
            byNumber -> activeStatus?.takeIf { it.matches(key) }
            activeStatus?.matches(key) == true &&
                currentStatus != null &&
                currentStatus.updatedAtMillis > activeStatus.updatedAtMillis -> currentStatus
            activeStatus?.matches(key) == true -> activeStatus
            currentStatus != null &&
                update.updatedAtMillis > 0L &&
                currentStatus.updatedAtMillis > update.updatedAtMillis -> currentStatus
            else -> null
        }
        if (thread.readAloudStatus == nextStatus) {
            thread
        } else {
            thread.copy(readAloudStatus = nextStatus)
        }
    }
    return copy(threads = updatedThreads)
}

// Moved from WatchSnapshotBuilder.kt in Phase 3; public because the builder stays in :shared.
fun WatchReadAloudStatus.matches(key: WatchThreadKey): Boolean {
    return boardId == key.boardId &&
        boardUrl == key.boardUrl &&
        threadId == key.threadId
}

fun WatchReadAloudStatus.isFreshAt(nowMillis: Long): Boolean {
    if (updatedAtMillis <= 0) return false
    // A phone clock a little ahead of this one (up to the snapshot's allowance) is still fresh.
    if (nowMillis < updatedAtMillis) return updatedAtMillis - nowMillis <= WATCH_SNAPSHOT_MAX_FUTURE_SKEW_MILLIS
    return isWithinEpochInterval(nowMillis, updatedAtMillis, WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS)
}
