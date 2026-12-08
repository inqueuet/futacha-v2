package com.valoser.futacha.shared.watch.v10

import kotlinx.serialization.Serializable

// The phone <-> watch types exactly as the Phase 10 release (9aab95a) built them, frozen for the cross-version test
// (audit D11). Do not edit: a released watch or phone keeps these until the person updates it.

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
    val sessionId: Long = 0L,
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
    val commandId: String? = null,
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

// 9aab95a WatchDataProtocol.kt: the shape check the released watch applies to every snapshot it receives.
fun WatchSnapshot.hasValidTransportShape(): Boolean {
    if (
        generatedAtMillis <= 0L ||
        boards.size > 80 ||
        threads.size > 20 ||
        watchWords.size > 50 ||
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
                thread.previewPosts.size > 5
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
