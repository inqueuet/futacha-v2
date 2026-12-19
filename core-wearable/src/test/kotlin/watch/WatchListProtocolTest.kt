package com.valoser.futacha.shared.watch

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.watch.v10.WatchCommand as Phase10Command
import com.valoser.futacha.shared.watch.v269.WatchCommand as Old269Command
import com.valoser.futacha.shared.watch.v269.WatchSnapshot as Old269Snapshot

/**
 * The watch's list crosses with every version: an older watch reads a snapshot carrying it, a watch reads an older
 * phone's snapshot as "no list", and the list's delete is the one command an older phone cannot read (so the watch
 * sends it only for a list a phone sent).
 */
class WatchListProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val item = WatchListItem(
        key = "https://may.2chan.net/b/res/123.htm", boardId = "may-b", boardUrl = "https://may.2chan.net/b/",
        threadId = "123", title = "猫スレ", boardName = "虹裏", word = "猫", foundAtMillis = 1_700_000_000_000L, alive = true,
    )
    private val list = WatchList(listOf(item), listOf(item.copy(word = "犬")), 1, 1, titlesHidden = false, listOf(WatchListRemoveAnswer("c-1", true)))
    private val snapshot = WatchSnapshot(1_700_000_000_000L, emptyList(), emptyList(), emptyList(), 0, 0, 3L, 4L, watchList = list)

    @Test fun anOlderWatchReadsASnapshotWithTheListAndALaterOneReadsAnOlderPhonesAsNoList() {
        val old = json.decodeFromString(Old269Snapshot.serializer(), json.encodeToString(WatchSnapshot.serializer(), snapshot))
        assertEquals(snapshot.generatedAtMillis, old.generatedAtMillis)
        val fromOldPhone = json.decodeFromString(WatchSnapshot.serializer(), json.encodeToString(Old269Snapshot.serializer(), old))
        assertNull(fromOldPhone.watchList)
        assertEquals(list, json.decodeFromString(WatchSnapshot.serializer(), json.encodeToString(WatchSnapshot.serializer(), snapshot)).watchList)
    }

    @Test fun theDeleteIsTheOneCommandAnOlderPhoneCannotRead() {
        for (type in WatchCommandType.entries) {
            val sent = json.encodeToString(WatchCommand.serializer(), WatchCommand(type, "b", "u", "1", "c", WATCH_PROTOCOL_VERSION))
            val readByOld = listOf(
                runCatching { json.decodeFromString(Old269Command.serializer(), sent) }.isSuccess,
                runCatching { json.decodeFromString(Phase10Command.serializer(), sent) }.isSuccess,
            )
            assertEquals(listOf(type.readByEveryPhone, type.readByEveryPhone), readByOld, type.name)
        }
        assertEquals(listOf(WatchCommandType.RemoveFromWatchList), WatchCommandType.entries.filterNot { it.readByEveryPhone })
    }

    @Test fun aDeleteIsReadWithItsListItsItemAndItsIdOrRefusedWithTheReason() {
        fun receive(kind: WatchListKind?, key: String?, id: String?, foundAt: Long? = 7L) =
            receiveWatchCommand(WatchCommand(WatchCommandType.RemoveFromWatchList, commandId = id, listKind = kind, itemKey = key, itemFoundAtMillis = foundAt))
        val longest = "c".repeat(WATCH_LIST_COMMAND_ID_MAX_CHARS)
        assertEquals(
            WatchCommandReceipt.Accepted(ReceivedWatchCommand.RemoveFromWatchList(WatchListKind.Patrol, item.key, 7L, longest)),
            receive(WatchListKind.Patrol, item.key, longest),
        )
        val noItem = WatchCommandReceipt.Refused(WatchCommandType.RemoveFromWatchList, WatchCommandReceipt.Reason.NoListItem)
        val noId = WatchCommandReceipt.Refused(WatchCommandType.RemoveFromWatchList, WatchCommandReceipt.Reason.NoUsableCommandId)
        assertEquals(noItem, receive(null, item.key, "c"))
        // Without the result it names, a delete could remove a newer result of the same address: none is removed.
        assertEquals(noItem, receive(WatchListKind.Patrol, item.key, "c", foundAt = null))
        assertEquals(noItem, receive(WatchListKind.WatchWordMatch, null, "c"))
        assertEquals(noItem, receive(WatchListKind.WatchWordMatch, " ", "c"))
        assertEquals(noItem, receive(WatchListKind.WatchWordMatch, "u".repeat(WATCH_LIST_ADDRESS_MAX_CHARS + 1), "c"))
        assertEquals(noId, receive(WatchListKind.Patrol, item.key, null))
        assertEquals(noId, receive(WatchListKind.Patrol, item.key, " "))
        assertEquals(noId, receive(WatchListKind.Patrol, item.key, longest + "c"))
        // A field the watch's other commands carry does not make a delete.
        assertTrue(receiveWatchCommand(WatchCommand(WatchCommandType.RemoveFromWatchList, "b", "u", "1", "c")) is WatchCommandReceipt.Refused)
    }

    @Test fun theDeleteKeepsItsShapeOnTheWire() {
        val command = WatchCommand(
            WatchCommandType.RemoveFromWatchList, commandId = "c1", listKind = WatchListKind.WatchWordMatch, itemKey = "k", itemFoundAtMillis = 5L,
        )
        val encoded = """{"type":"RemoveFromWatchList","commandId":"c1","listKind":"WatchWordMatch","itemKey":"k","itemFoundAtMillis":5}"""
        assertEquals(encoded, json.encodeToString(WatchCommand.serializer(), command))
        assertEquals(command, json.decodeFromString(WatchCommand.serializer(), encoded))
        assertEquals(listOf("WatchWordMatch", "Patrol"), WatchListKind.entries.map { it.name })
    }
}
