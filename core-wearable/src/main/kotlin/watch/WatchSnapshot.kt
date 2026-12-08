package com.valoser.futacha.shared.watch

import kotlinx.serialization.Serializable

@Serializable
data class WatchSnapshot(
    val generatedAtMillis: Long,
    val boards: List<WatchBoard>,
    val threads: List<WatchThreadSummary>,
    val watchWords: List<String>,
    val unreadTotal: Int,
    val watchMatchTotal: Int,
    /**
     * The send order (12-7 (a)), in the shape of [WatchReadAloudStatusUpdate]: the phone process that built the
     * snapshot. Optional: 0 (absent) from an older phone, and an older watch skips it (ignoreUnknownKeys).
     */
    val sessionId: Long = 0L,
    /** Monotonic per-[sessionId] counter (1, 2, 3, ...; 0 = absent). See [shouldAcceptWatchSnapshot]. */
    val sequence: Long = 0L
)

/** True when the snapshot carries a send order (12-7 (a)); a half mark counts as none. */
val WatchSnapshot.hasSendOrder: Boolean get() = sessionId != 0L && sequence > 0L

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
    val matches: List<WatchAlertMatch>,
    /**
     * How many threads matched on the phone; [matches] holds the first few only (audit 73). Optional: null from an
     * older phone, and an older watch skips it (ignoreUnknownKeys), so neither side needs the other updated.
     */
    val totalMatches: Int? = null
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
    val commandId: String? = null,
    /** The sender's [WATCH_PROTOCOL_VERSION]; an older watch never sends it (audit 1). */
    val protocolVersion: Int = 1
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
