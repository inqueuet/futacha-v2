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
    val sequence: Long = 0L,
    /**
     * What the phone watches (the list on the watch). Optional: null from an older phone, which also does not read
     * [WatchCommandType.RemoveFromWatchList]; so the watch offers a delete only for a list it was sent. An older watch
     * skips it.
     */
    val watchList: WatchList? = null,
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
    val totalMatches: Int? = null,
    /**
     * The phone's id of this alert, for the watch's reply once it shows it ([WATCH_ALERT_SHOWN_PATH]). Optional: null
     * from an older phone (the watch then does not reply), and an older watch skips it.
     */
    val alertId: String? = null,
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
    val protocolVersion: Int = 1,
    /** [WatchCommandType.RemoveFromWatchList]: which list. Absent from every other command (an older phone skips it). */
    val listKind: WatchListKind? = null,
    /** [WatchCommandType.RemoveFromWatchList]: the item's [WatchListItem.key]. */
    val itemKey: String? = null,
    /**
     * [WatchCommandType.RemoveFromWatchList]: the item's [WatchListItem.foundAtMillis], which result of the address the
     * watch showed. The phone deletes only that one: the same address found again since (after a delete on the phone)
     * is a newer result, which a delete from an older list does not remove.
     */
    val itemFoundAtMillis: Long? = null,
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
    PreviousReadAloudOnPhone,
    /**
     * Removes an item from what the phone watches. Not read by a phone that sends no [WatchSnapshot.watchList] (its
     * decoding fails and it drops the command), so the watch sends it only for an item of a list a phone sent.
     */
    RemoveFromWatchList,
}

/** The commands every phone of [WATCH_PROTOCOL_VERSION] 2 reads; the others only a phone that said it takes them. */
val WatchCommandType.readByEveryPhone: Boolean
    get() = when (this) {
        WatchCommandType.OpenThreadOnPhone, WatchCommandType.Refresh, WatchCommandType.SelectBoard,
        WatchCommandType.StartReadAloudOnPhone, WatchCommandType.PauseReadAloudOnPhone, WatchCommandType.StopReadAloudOnPhone,
        WatchCommandType.NextReadAloudOnPhone, WatchCommandType.PreviousReadAloudOnPhone -> true
        WatchCommandType.RemoveFromWatchList -> false
    }
