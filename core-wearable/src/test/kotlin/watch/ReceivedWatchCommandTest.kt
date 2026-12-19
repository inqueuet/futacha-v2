package com.valoser.futacha.shared.watch

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import com.valoser.futacha.shared.watch.v269.WatchCommand as Old269Command
import com.valoser.futacha.shared.watch.v269.WatchCommandType as Old269CommandType

/** A watch command is changed into its type right after it is read; the wire form of every watch still reads. */
class ReceivedWatchCommandTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun fromOldWatch(command: Old269Command): WatchCommand =
        json.decodeFromString(WatchCommand.serializer(), json.encodeToString(Old269Command.serializer(), command))

    /** Every command of the 269 watch (no protocol version) reads into the type it asks for, with its fields. */
    @Test fun everyCommandOfTheOldWatchReadsIntoItsType() {
        for (type in Old269CommandType.entries) {
            val received = receiveWatchCommand(fromOldWatch(Old269Command(type, "b", "https://may.2chan.net/b/", "123", "c-1")))
            val command = assertIs<WatchCommandReceipt.Accepted>(received, type.name).command
            assertEquals("c-1", command.commandId)
            when (command) {
                is ReceivedWatchCommand.Refresh -> assertEquals(Old269CommandType.Refresh, type)
                is ReceivedWatchCommand.OpenBoard -> assertEquals(WatchBoardAddress.Id("b", "https://may.2chan.net/b/"), command.board)
                is ReceivedWatchCommand.OnThread -> assertEquals(listOf("b", "https://may.2chan.net/b/", "123"), listOf(command.boardId, command.boardUrl, command.threadId))
                is ReceivedWatchCommand.ReducePlayback -> assertEquals(listOf("b", "https://may.2chan.net/b/", "123"), listOf(command.boardId, command.boardUrl, command.threadId))
                is ReceivedWatchCommand.RemoveFromWatchList -> error("the 269 watch has no delete from the list")
            }
        }
        // The commands an older watch sends are the ones every phone reads; the list's delete came later.
        assertEquals(Old269CommandType.entries.map { it.name }, WatchCommandType.entries.filter { it.readByEveryPhone }.map { it.name })
    }

    /** A later watch's command (a version this phone does not know, a field it does not know) reads the same way. */
    @Test fun aLaterVersionReadsTheSame() {
        val later = """{"type":"OpenThreadOnPhone","boardId":"b","boardUrl":"https://may.2chan.net/b/","threadId":"9","commandId":"c","protocolVersion":99,"newField":1}"""
        val received = receiveWatchCommand(json.decodeFromString(WatchCommand.serializer(), later))
        assertEquals(
            WatchCommandReceipt.Accepted(ReceivedWatchCommand.OnThread(ReceivedWatchCommand.ThreadAct.Open, "b", "https://may.2chan.net/b/", "9", "c")),
            received,
        )
    }

    /** The same command delivered again reads the same (the repeat is dropped by its id before this). */
    @Test fun aCommandDeliveredAgainReadsTheSame() {
        val command = WatchCommand(WatchCommandType.SelectBoard, boardUrl = "https://may.2chan.net/b/", commandId = "c")
        assertEquals(receiveWatchCommand(command), receiveWatchCommand(command.copy()))
        assertEquals(
            WatchCommandReceipt.Accepted(ReceivedWatchCommand.OpenBoard(WatchBoardAddress.Url("https://may.2chan.net/b/"), "c")),
            receiveWatchCommand(command),
        )
    }

    /** A pause or a stop without the board's address is still taken (it tells the shown screen), with no address. */
    @Test fun aPauseWithoutTheAddressIsTakenWithNone() {
        assertEquals(
            WatchCommandReceipt.Accepted(ReceivedWatchCommand.ReducePlayback(ReceivedWatchCommand.PlaybackReduction.Pause, "b", "1", null, null)),
            receiveWatchCommand(WatchCommand(WatchCommandType.PauseReadAloudOnPhone, boardId = "b", boardUrl = " ", threadId = "1")),
        )
    }
}
