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
    /**
     * The read-aloud order of the statuses this snapshot carries: the phone's newest read-aloud update when it read them
     * (the statuses are at least that new). The watch lays an update over the snapshot only when that update comes after
     * this order, with no clock (a snapshot made before a stop, sent again, was compared by the phone's clock, and a
     * clock set back a second let it bring the reading back). Optional: null from an older phone, which the watch orders
     * by the clock as before, and an older watch skips it.
     */
    val readAloudOrder: WatchReadAloudOrder? = null,
    /**
     * The phone process that built the snapshot among the phone's processes ([WatchReadAloudOrder.sessionOrder]), with
     * [sessionId] and [sequence] its place with no clock ([madeOrder]). The watch compares it with the order the phone
     * sent with its lock ([WatchTitlesHiddenWord]): a snapshot with titles made after it proves the lock was taken off
     * since, whatever either clock says. Optional: 0 from an older phone (the watch then decides by the clock as before),
     * and an older watch skips it.
     */
    val sessionOrder: Long = 0L,
)

/** Where the phone made this snapshot among all its snapshots, with no clock; null without a full order (older phone). */
val WatchSnapshot.madeOrder: WatchReadAloudOrder?
    get() = if (hasSendOrder && sessionOrder > 0L) WatchReadAloudOrder(sessionOrder, sessionId, sequence) else null

/**
 * Where a read-aloud update stands among all of one phone's updates, with no clock: [sessionOrder] places the phone
 * process among the phone's processes (later is larger: the boot count, then the process's start on the clock since
 * boot, which nobody sets), [sequence] places the update within its process ([sessionId] tells the process apart).
 */
@Serializable
data class WatchReadAloudOrder(val sessionOrder: Long, val sessionId: Long, val sequence: Long)

/**
 * Whether [this] comes after [other] (positive), before (negative) or is the same (0); null when the two cannot be told
 * apart without a clock: either lacks the order (an older phone), or they share a [WatchReadAloudOrder.sessionOrder] but
 * not the process.
 */
fun WatchReadAloudOrder.compareWithoutClock(other: WatchReadAloudOrder): Int? = when {
    sessionOrder <= 0L || other.sessionOrder <= 0L || sessionId == 0L || other.sessionId == 0L -> null
    sessionOrder != other.sessionOrder -> sessionOrder.compareTo(other.sessionOrder)
    sessionId != other.sessionId -> null
    else -> sequence.compareTo(other.sequence)
}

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
    val readAloudStatus: WatchReadAloudStatus? = null,
    /**
     * How many replies were read on the phone (0 when none were), apart from what the watch received. [previousReplyCount]
     * mixes the two (the larger of the watch's acknowledged count and the phone's read count) and stays as it was for an
     * older watch. A watch that reads this field takes the larger of its own read count and this one, so a reply only
     * received never counts as read, and a read on one side never makes replies read on the other new again. Optional:
     * null from an older phone (the watch then goes on as before); an older watch skips it (ignoreUnknownKeys).
     */
    val phoneReadCount: Int? = null,
)

@Serializable
data class WatchPostPreview(
    val postId: String,
    val text: String,
    val postedAtText: String?
)

/**
 * One thread's name for matching what the phone keeps (the counts the watch took, the preview pages, the read-aloud
 * status) with what it sends. Made only by [of] (the constructor is private): the board's address is kept in one
 * spelling, whichever form the writer kept ([watchBoardNameOf]). Before, the history's rows held a thread's address in
 * some modes and the board's in others, the counts were kept by the board's and looked up by the row's, and the lookup
 * never hit (the watch was told 0 new replies), nor did a read-aloud status of the thread screen's board.
 */
@ConsistentCopyVisibility
@Serializable
data class WatchThreadKey private constructor(
    val boardId: String,
    val boardUrl: String,
    val threadId: String
) {
    companion object {
        /** The key of the thread [threadId] on the board [boardId] whose address, in any form a writer keeps, is [boardUrl]. */
        fun of(boardId: String, boardUrl: String, threadId: String): WatchThreadKey =
            WatchThreadKey(boardId = boardId, boardUrl = watchBoardNameOf(boardUrl), threadId = threadId)
    }
}

/**
 * The board an address names, in one spelling: the host (lower case) and the board's path, with no scheme, query,
 * fragment, page file or thread part. The forms the writers keep: the board (`https://may.2chan.net/b/`), its page
 * (`.../b/futaba.php`, `.../b/futaba.htm`, with a query), a Futaba thread (`.../b/res/123.htm`), an あいもげ board
 * (`https://host/b/slug/`) and its thread (`.../b/slug/thread/UUID`), `http` or none for the scheme.
 */
fun watchBoardNameOf(address: String): String {
    val bare = address.trim().substringBefore('#').substringBefore('?')
    val afterScheme = if ("://" in bare) bare.substringAfter("://") else bare
    val host = afterScheme.substringBefore('/').lowercase()
    val segments = afterScheme.substringAfter('/', "").split('/').filter { it.isNotEmpty() }
    val board = when {
        segments.size >= 2 && segments[segments.size - 2].lowercase() in THREAD_PARTS -> segments.dropLast(2)
        segments.lastOrNull()?.contains('.') == true -> segments.dropLast(1)
        else -> segments
    }
    return (listOf(host) + board).joinToString("/")
}

/** The path part before a thread's own name: Futaba's `res/123.htm`, あいもげ's `thread/UUID`. */
private val THREAD_PARTS = setOf("res", "thread")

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
    val sequence: Long = 0L,
    /**
     * The phone process's place among the phone's processes ([WatchReadAloudOrder.sessionOrder]). Optional: 0 from an
     * older phone. Without it a late update of a process the watch never heard from was taken as a newer process.
     */
    val sessionOrder: Long = 0L,
)

/** The update's place among the phone's updates, or null when the phone does not say (an older phone). */
val WatchReadAloudStatusUpdate.order: WatchReadAloudOrder?
    get() = if (sessionOrder > 0L && sessionId != 0L && sequence > 0L) WatchReadAloudOrder(sessionOrder, sessionId, sequence) else null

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
    /**
     * Where the phone stood among its snapshots when it detected the alert, with no clock (a place of its own, after
     * every snapshot numbered before it). The watch compares it with the order the phone sent with its lock: an alert
     * detected at or before it keeps no titles, whatever either clock says (an alert dated after the lock by a clock set
     * back was shown with its titles). Optional: null from an older phone (the watch then goes by the clock as before),
     * and an older watch skips it.
     */
    val madeOrder: WatchReadAloudOrder? = null,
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
