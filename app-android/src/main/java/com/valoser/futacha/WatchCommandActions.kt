package com.valoser.futacha

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.watch.ReceivedWatchCommand
import com.valoser.futacha.shared.watch.WatchBoardAddress

/**
 * The app's command for a watch command that waits for a screen (WatchSyncManager queues it). Made from the received
 * type only, so no field is looked for again here.
 */
internal fun watchAiCommandOf(command: ReceivedWatchCommand.OpenBoard): FutachaAiCommand = FutachaAiCommand(
    action = FutachaAiAction.OpenBoard,
    parameters = buildMap {
        when (val board = command.board) {
            is WatchBoardAddress.Id -> {
                put("boardId", board.boardId)
                board.boardUrl?.let { put("boardUrl", it) }
            }
            is WatchBoardAddress.Url -> put("boardUrl", board.boardUrl)
        }
        command.commandId?.let { put("commandId", it) }
    },
    source = WATCH_COMMAND_SOURCE,
)

internal fun watchAiCommandOf(command: ReceivedWatchCommand.OnThread): FutachaAiCommand =
    threadCommand(command.act.aiAction, command.boardId, command.boardUrl, command.threadId, command.commandId)

/** A pause or a stop queued behind a reading asked for just before; null without the board's address (as before). */
internal fun watchAiCommandOf(command: ReceivedWatchCommand.ReducePlayback): FutachaAiCommand? {
    val boardUrl = command.boardUrl ?: return null
    return threadCommand(command.act.aiAction, command.boardId, boardUrl, command.threadId, command.commandId)
}

private fun threadCommand(action: FutachaAiAction, boardId: String, boardUrl: String, threadId: String, commandId: String?) =
    FutachaAiCommand(
        action = action,
        parameters = mapOf("boardId" to boardId, "boardUrl" to boardUrl, "threadId" to threadId) +
            commandId?.let { mapOf("commandId" to it) }.orEmpty(),
        source = WATCH_COMMAND_SOURCE,
    )

internal val ReceivedWatchCommand.ThreadAct.aiAction: FutachaAiAction
    get() = when (this) {
        ReceivedWatchCommand.ThreadAct.Open -> FutachaAiAction.OpenThread
        ReceivedWatchCommand.ThreadAct.StartReadAloud -> FutachaAiAction.StartThreadReadAloud
        ReceivedWatchCommand.ThreadAct.NextReadAloud -> FutachaAiAction.NextThreadReadAloud
        ReceivedWatchCommand.ThreadAct.PreviousReadAloud -> FutachaAiAction.PreviousThreadReadAloud
    }

internal val ReceivedWatchCommand.PlaybackReduction.aiAction: FutachaAiAction
    get() = when (this) {
        ReceivedWatchCommand.PlaybackReduction.Pause -> FutachaAiAction.PauseThreadReadAloud
        ReceivedWatchCommand.PlaybackReduction.Stop -> FutachaAiAction.StopThreadReadAloud
    }

private const val WATCH_COMMAND_SOURCE = "wear-os"
