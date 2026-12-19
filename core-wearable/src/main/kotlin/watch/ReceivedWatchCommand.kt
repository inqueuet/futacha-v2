package com.valoser.futacha.shared.watch

/**
 * A command from the watch as the phone acts on it. It is changed once, right after it is read
 * ([receiveWatchCommand]), into the type of what it asks, each holding only the fields it needs and none of those null.
 * One that lacks what its type needs is refused with the reason.
 *
 * Before, the receiver passed [WatchCommand] (every field optional) on, and each handler looked for its own fields again;
 * a missing one ended the command silently. The form on the wire does not change: an older watch's commands (no
 * protocol version, no command id) read the same (Watch269CrossVersionTest, ReceivedWatchCommandTest).
 */
sealed interface ReceivedWatchCommand {
    /** The watch's id of the command, when it sent a usable one (not blank). */
    val commandId: String?

    data class Refresh(override val commandId: String?) : ReceivedWatchCommand

    data class OpenBoard(val board: WatchBoardAddress, override val commandId: String?) : ReceivedWatchCommand

    /** Opens a thread or reads it aloud: needs the board's id, the board's address and the thread. */
    data class OnThread(
        val act: ThreadAct,
        val boardId: String,
        val boardUrl: String,
        val threadId: String,
        override val commandId: String?,
    ) : ReceivedWatchCommand

    /**
     * Pauses or stops reading aloud. It acts at once on the thread's screen that is still there; the board's address
     * ([boardUrl]) is needed only to queue it behind a reading asked for just before, and without it only that screen is
     * told (as before).
     */
    data class ReducePlayback(
        val act: PlaybackReduction,
        val boardId: String,
        val threadId: String,
        val boardUrl: String?,
        override val commandId: String?,
    ) : ReceivedWatchCommand

    /**
     * Removes the result of [key] found at [foundAtMillis] from [kind] on the phone (not a newer result of the same
     * address). The answer goes back in the next snapshot under [commandId] (so one is needed: of at most
     * [WATCH_LIST_COMMAND_ID_MAX_CHARS] characters).
     */
    data class RemoveFromWatchList(
        val kind: WatchListKind,
        val key: String,
        val foundAtMillis: Long,
        override val commandId: String,
    ) : ReceivedWatchCommand

    enum class ThreadAct { Open, StartReadAloud, NextReadAloud, PreviousReadAloud }

    enum class PlaybackReduction { Pause, Stop }
}

/** Which board a [ReceivedWatchCommand.OpenBoard] opens: by its id (and its address when sent), or by its address alone. */
sealed interface WatchBoardAddress {
    data class Id(val boardId: String, val boardUrl: String?) : WatchBoardAddress

    data class Url(val boardUrl: String) : WatchBoardAddress
}

/** What [receiveWatchCommand] makes of a command: one to act on, or one refused for [Refused.reason]. */
sealed interface WatchCommandReceipt {
    data class Accepted(val command: ReceivedWatchCommand) : WatchCommandReceipt

    data class Refused(val type: WatchCommandType, val reason: Reason) : WatchCommandReceipt

    enum class Reason { NoBoard, NoBoardAddress, NoThread, NoListItem, NoUsableCommandId }
}

/** Changes [command] into the type of what it asks; a blank field counts as a missing one. */
fun receiveWatchCommand(command: WatchCommand): WatchCommandReceipt {
    val boardId = command.boardId?.takeIf { it.isNotBlank() }
    val boardUrl = command.boardUrl?.takeIf { it.isNotBlank() }
    val threadId = command.threadId?.takeIf { it.isNotBlank() }
    val commandId = command.commandId?.takeIf { it.isNotBlank() }
    fun refused(reason: WatchCommandReceipt.Reason) = WatchCommandReceipt.Refused(command.type, reason)
    fun onThread(act: ReceivedWatchCommand.ThreadAct): WatchCommandReceipt = when {
        boardId == null -> refused(WatchCommandReceipt.Reason.NoBoard)
        boardUrl == null -> refused(WatchCommandReceipt.Reason.NoBoardAddress)
        threadId == null -> refused(WatchCommandReceipt.Reason.NoThread)
        else -> WatchCommandReceipt.Accepted(ReceivedWatchCommand.OnThread(act, boardId, boardUrl, threadId, commandId))
    }
    fun reduce(act: ReceivedWatchCommand.PlaybackReduction): WatchCommandReceipt = when {
        boardId == null -> refused(WatchCommandReceipt.Reason.NoBoard)
        threadId == null -> refused(WatchCommandReceipt.Reason.NoThread)
        else -> WatchCommandReceipt.Accepted(ReceivedWatchCommand.ReducePlayback(act, boardId, threadId, boardUrl, commandId))
    }
    return when (command.type) {
        WatchCommandType.Refresh -> WatchCommandReceipt.Accepted(ReceivedWatchCommand.Refresh(commandId))
        WatchCommandType.SelectBoard -> when {
            boardId != null -> WatchCommandReceipt.Accepted(ReceivedWatchCommand.OpenBoard(WatchBoardAddress.Id(boardId, boardUrl), commandId))
            boardUrl != null -> WatchCommandReceipt.Accepted(ReceivedWatchCommand.OpenBoard(WatchBoardAddress.Url(boardUrl), commandId))
            else -> refused(WatchCommandReceipt.Reason.NoBoard)
        }
        WatchCommandType.OpenThreadOnPhone -> onThread(ReceivedWatchCommand.ThreadAct.Open)
        WatchCommandType.StartReadAloudOnPhone -> onThread(ReceivedWatchCommand.ThreadAct.StartReadAloud)
        WatchCommandType.NextReadAloudOnPhone -> onThread(ReceivedWatchCommand.ThreadAct.NextReadAloud)
        WatchCommandType.PreviousReadAloudOnPhone -> onThread(ReceivedWatchCommand.ThreadAct.PreviousReadAloud)
        WatchCommandType.PauseReadAloudOnPhone -> reduce(ReceivedWatchCommand.PlaybackReduction.Pause)
        WatchCommandType.StopReadAloudOnPhone -> reduce(ReceivedWatchCommand.PlaybackReduction.Stop)
        WatchCommandType.RemoveFromWatchList -> {
            val kind = command.listKind
            val key = command.itemKey?.takeIf { it.isNotBlank() && it.length <= WATCH_LIST_ADDRESS_MAX_CHARS }
            val foundAt = command.itemFoundAtMillis
            when {
                // No result named (a watch built before the generation was sent): which one to delete is unknown, so
                // none is; the watch says no answer came, and the next list shows what is there.
                kind == null || key == null || foundAt == null -> refused(WatchCommandReceipt.Reason.NoListItem)
                commandId == null || commandId.length > WATCH_LIST_COMMAND_ID_MAX_CHARS -> refused(WatchCommandReceipt.Reason.NoUsableCommandId)
                else -> WatchCommandReceipt.Accepted(ReceivedWatchCommand.RemoveFromWatchList(kind, key, foundAt, commandId))
            }
        }
    }
}

/** The longest command id a delete's answer carries back (the watch's ids are about 25 characters). */
const val WATCH_LIST_COMMAND_ID_MAX_CHARS = 64
