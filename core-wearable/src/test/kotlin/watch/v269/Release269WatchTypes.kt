package com.valoser.futacha.shared.watch.v269

import kotlinx.serialization.Serializable

// The phone <-> watch types and helpers exactly as 14.9 (versionCode 269, wear 100000037; built from 2cef639a) has
// them, frozen for Phase 14 design 3-5: 269 is the public release, older than the Phase 10 copy in v10 (no protocol
// version anywhere: not in commands, the phone status, the snapshot request or the snapshot DataMap). Do not edit:
// a released watch or phone keeps these until the person updates it.

@Serializable
data class WatchSnapshot(
    val generatedAtMillis: Long,
    val boards: List<WatchBoard>,
    val threads: List<WatchThreadSummary>,
    val watchWords: List<String>,
    val unreadTotal: Int,
    val watchMatchTotal: Int
)

@Serializable
data class WatchBoard(
    val id: String,
    val name: String,
    val category: String,
    val url: String,
    val pinned: Boolean
)

@Serializable
data class WatchThreadSummary(
    val threadId: String,
    val boardId: String,
    val boardName: String,
    val boardUrl: String,
    val title: String,
    val thumbnailUrl: String?,
    val replyCount: Int,
    val previousReplyCount: Int?,
    val newReplyCount: Int,
    val lastVisitedEpochMillis: Long,
    val isWatchWordMatch: Boolean,
    val previewPosts: List<WatchPostPreview>,
    val readAloudStatus: WatchReadAloudStatus? = null
)

@Serializable
data class WatchPostPreview(
    val postId: String,
    val text: String,
    val postedAtText: String?
)

@Serializable
data class WatchThreadKey(
    val boardId: String,
    val boardUrl: String,
    val threadId: String
)

@Serializable
data class WatchReadAloudStatus(
    val boardId: String,
    val boardUrl: String,
    val threadId: String,
    val state: WatchReadAloudPlaybackState,
    val postId: String?,
    val currentIndex: Int,
    val totalPosts: Int,
    val updatedAtMillis: Long
)

@Serializable
data class WatchReadAloudStatusUpdate(
    val status: WatchReadAloudStatus?,
    val updatedAtMillis: Long,
    /**
     * Identifies the phone process that sent this update. Optional: 0 (absent) from
     * an older phone app, in which case the watch orders by [updatedAtMillis] as before.
     */
    val sessionId: Long = 0L,
    /**
     * Monotonic per-[sessionId] counter (1, 2, 3, ...; 0 = absent). Lets the watch order
     * updates without relying on either device's clock.
     */
    val sequence: Long = 0L
)

@Serializable
data class WatchAlert(
    val detectedAtMillis: Long,
    val matches: List<WatchAlertMatch>
)

@Serializable
data class WatchAlertMatch(
    val threadId: String,
    val boardId: String,
    val boardName: String,
    val boardUrl: String,
    val title: String,
    val replyCount: Int
)

@Serializable
enum class WatchReadAloudPlaybackState {
    Speaking,
    Paused
}

@Serializable
data class WatchCommand(
    val type: WatchCommandType,
    val boardId: String? = null,
    val boardUrl: String? = null,
    val threadId: String? = null,
    val commandId: String? = null
)

@Serializable
enum class WatchCommandType {
    OpenThreadOnPhone,
    Refresh,
    SelectBoard,
    StartReadAloudOnPhone,
    PauseReadAloudOnPhone,
    StopReadAloudOnPhone,
    NextReadAloudOnPhone,
    PreviousReadAloudOnPhone
}

// 2cef639a WatchDataProtocol.kt
const val WATCH_SNAPSHOT_MAX_BOARDS = 80
const val WATCH_SNAPSHOT_MAX_THREADS = 20
const val WATCH_SNAPSHOT_MAX_WATCH_WORDS = 50
const val WATCH_SNAPSHOT_MAX_PREVIEW_POSTS_PER_THREAD = 5

fun WatchSnapshot.hasValidTransportShape(): Boolean {
    if (
        generatedAtMillis <= 0L ||
        boards.size > WATCH_SNAPSHOT_MAX_BOARDS ||
        threads.size > WATCH_SNAPSHOT_MAX_THREADS ||
        watchWords.size > WATCH_SNAPSHOT_MAX_WATCH_WORDS ||
        unreadTotal < 0 ||
        watchMatchTotal < 0
    ) {
        return false
    }
    if (threads.any { thread ->
            thread.replyCount < 0 ||
                (thread.previousReplyCount != null && thread.previousReplyCount < 0) ||
                thread.newReplyCount < 0 ||
                thread.lastVisitedEpochMillis < 0L ||
                thread.previewPosts.size > WATCH_SNAPSHOT_MAX_PREVIEW_POSTS_PER_THREAD
        }
    ) {
        return false
    }
    val expectedUnreadTotal = threads
        .sumOf { it.newReplyCount.toLong() }
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()
    return unreadTotal == expectedUnreadTotal &&
        watchMatchTotal == threads.count { it.isWatchWordMatch }
}

@Serializable
data class WatchPhoneStatus(
    val phoneNowMillis: Long,
    /** The watch clock value carried by the request being answered; 0 when it had none. */
    val watchSentAtMillis: Long = 0L,
    /** False when the phone is not in a mode that serves the watch (only ふたちゃ does). */
    val isSupported: Boolean = true
)

private const val WATCH_CLOCK_REQUEST_PAYLOAD_MAX_BYTES = 24

fun encodeWatchClockRequestPayload(watchNowMillis: Long): ByteArray =
    watchNowMillis.toString().encodeToByteArray()

fun decodeWatchClockRequestPayload(payload: ByteArray): Long {
    if (payload.isEmpty() || payload.size > WATCH_CLOCK_REQUEST_PAYLOAD_MAX_BYTES) return 0L
    return payload.decodeToString().trim().toLongOrNull()?.takeIf { it > 0L } ?: 0L
}
