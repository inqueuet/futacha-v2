package com.valoser.futacha

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.watch.ReceivedWatchCommand
import com.valoser.futacha.shared.watch.WatchCommand
import com.valoser.futacha.shared.watch.WatchCommandReceipt
import com.valoser.futacha.shared.watch.WatchCommandType
import com.valoser.futacha.shared.watch.readByEveryPhone
import com.valoser.futacha.shared.watch.receiveWatchCommand
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The typed receiver ([receiveWatchCommand], [watchAiCommandOf]) does what the receiver before it did, for every type
 * and every combination of missing, blank and present fields: the same app command queued, the same read-aloud screen
 * told, the same refresh. The old one is written out here from WatchSyncManager before the change.
 */
class WatchCommandReceptionComparisonTest {
    /** What the phone does with a command, as far as the command decides it. */
    private sealed interface Done {
        data object Nothing : Done
        data object Refresh : Done
        data class Queued(val command: FutachaAiCommand) : Done
        /** A pause or a stop: the screen told ([boardId], [threadId], whether an address was given), and what is queued behind a reading. */
        data class Reduced(val act: FutachaAiAction, val boardId: String, val threadId: String, val hasUrl: Boolean, val queued: FutachaAiCommand?) : Done
    }

    private fun old(command: WatchCommand): Done {
        fun threadAction(action: FutachaAiAction): FutachaAiCommand? {
            val boardId = command.boardId?.takeIf { it.isNotBlank() } ?: return null
            val boardUrl = command.boardUrl?.takeIf { it.isNotBlank() } ?: return null
            val threadId = command.threadId?.takeIf { it.isNotBlank() } ?: return null
            return FutachaAiCommand(
                action = action,
                // Since then the address alone names the board: the id may have been given out again (aBoardIsNamedByItsAddress).
                parameters = mapOf("boardUrl" to boardUrl, "threadId" to threadId) +
                    command.commandId?.takeIf { it.isNotBlank() }?.let { mapOf("commandId" to it) }.orEmpty(),
                source = "wear-os",
            )
        }
        fun reduce(action: FutachaAiAction): Done {
            val boardId = command.boardId?.takeIf { it.isNotBlank() } ?: return Done.Nothing
            val threadId = command.threadId?.takeIf { it.isNotBlank() } ?: return Done.Nothing
            return Done.Reduced(action, boardId, threadId, !command.boardUrl.isNullOrBlank(), threadAction(action))
        }
        return when (command.type) {
            WatchCommandType.Refresh -> Done.Refresh
            WatchCommandType.SelectBoard -> {
                val boardId = command.boardId?.takeIf { it.isNotBlank() }
                val boardUrl = command.boardUrl?.takeIf { it.isNotBlank() }
                if (boardId == null && boardUrl == null) Done.Nothing else Done.Queued(
                    FutachaAiCommand(
                        action = FutachaAiAction.OpenBoard,
                        parameters = buildMap {
                            if (boardUrl == null) boardId?.let { put("boardId", it) }
                            boardUrl?.let { put("boardUrl", it) }
                            command.commandId?.takeIf { it.isNotBlank() }?.let { put("commandId", it) }
                        },
                        source = "wear-os",
                    ),
                )
            }
            WatchCommandType.OpenThreadOnPhone -> threadAction(FutachaAiAction.OpenThread)?.let(Done::Queued) ?: Done.Nothing
            WatchCommandType.StartReadAloudOnPhone -> threadAction(FutachaAiAction.StartThreadReadAloud)?.let(Done::Queued) ?: Done.Nothing
            WatchCommandType.NextReadAloudOnPhone -> threadAction(FutachaAiAction.NextThreadReadAloud)?.let(Done::Queued) ?: Done.Nothing
            WatchCommandType.PreviousReadAloudOnPhone -> threadAction(FutachaAiAction.PreviousThreadReadAloud)?.let(Done::Queued) ?: Done.Nothing
            WatchCommandType.PauseReadAloudOnPhone -> reduce(FutachaAiAction.PauseThreadReadAloud)
            WatchCommandType.StopReadAloudOnPhone -> reduce(FutachaAiAction.StopThreadReadAloud)
            WatchCommandType.RemoveFromWatchList -> error("came after the typed receiver: not compared")
        }
    }

    private fun new(command: WatchCommand): Done = when (val receipt = receiveWatchCommand(command)) {
        is WatchCommandReceipt.Refused -> Done.Nothing
        is WatchCommandReceipt.Accepted -> when (val received = receipt.command) {
            is ReceivedWatchCommand.Refresh -> Done.Refresh
            is ReceivedWatchCommand.OpenBoard -> Done.Queued(watchAiCommandOf(received))
            is ReceivedWatchCommand.OnThread -> Done.Queued(watchAiCommandOf(received))
            is ReceivedWatchCommand.ReducePlayback ->
                Done.Reduced(received.act.aiAction, received.boardId, received.threadId, received.boardUrl != null, watchAiCommandOf(received))
            is ReceivedWatchCommand.RemoveFromWatchList -> error("came after the typed receiver: not compared")
        }
    }

    @Test fun everyCommandDoesWhatItDidBefore() {
        val values = listOf(null, "", "  ", "x")
        var compared = 0
        var acted = 0
        // The commands that were there before the typed receiver (the list's delete came after it).
        val before = WatchCommandType.entries.filter { it.readByEveryPhone }
        for (type in before) for (boardId in values) for (boardUrl in values) for (threadId in values) for (commandId in values) {
            val command = WatchCommand(type, boardId?.let { if (it == "x") "b" else it }, boardUrl?.let { if (it == "x") "https://may.2chan.net/b/" else it },
                threadId?.let { if (it == "x") "123" else it }, commandId?.let { if (it == "x") "c-1" else it })
            val before = old(command)
            assertEquals(command.toString(), before, new(command))
            compared++
            if (before != Done.Nothing) acted++
        }
        assertEquals(before.size * 256, compared)
        // Zero is not a pass: every type acts on some of the commands compared.
        assertEquals(true, acted > before.size)
    }

    /** The watch keeps the row's id with the address. The id was may's and is img's now: only the address is passed on. */
    @Test fun aBoardIsNamedByItsAddress() {
        for (type in listOf(WatchCommandType.OpenThreadOnPhone, WatchCommandType.SelectBoard)) {
            val command = WatchCommand(type, boardId = "b", boardUrl = "https://may.2chan.net/b/", threadId = "123")
            val queued = new(command) as Done.Queued
            assertEquals("https://may.2chan.net/b/", queued.command.parameters["boardUrl"])
            assertEquals(null, queued.command.parameters["boardId"])
        }
    }

    /** A refused command tells why, where the old one ended silently. */
    @Test fun aCommandMissingWhatItNeedsIsRefusedWithTheReason() {
        assertEquals(
            WatchCommandReceipt.Refused(WatchCommandType.OpenThreadOnPhone, WatchCommandReceipt.Reason.NoBoardAddress),
            receiveWatchCommand(WatchCommand(WatchCommandType.OpenThreadOnPhone, boardId = "b", threadId = "1")),
        )
        assertEquals(
            WatchCommandReceipt.Refused(WatchCommandType.SelectBoard, WatchCommandReceipt.Reason.NoBoard),
            receiveWatchCommand(WatchCommand(WatchCommandType.SelectBoard, boardId = " ")),
        )
        assertEquals(
            WatchCommandReceipt.Refused(WatchCommandType.StopReadAloudOnPhone, WatchCommandReceipt.Reason.NoThread),
            receiveWatchCommand(WatchCommand(WatchCommandType.StopReadAloudOnPhone, boardId = "b")),
        )
    }
}
