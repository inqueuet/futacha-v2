package com.valoser.futacha.shared.watch

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.watch.v269.WatchAlert as Old269Alert
import com.valoser.futacha.shared.watch.v269.WatchAlertMatch as Old269AlertMatch
import com.valoser.futacha.shared.watch.v269.WatchBoard as Old269Board
import com.valoser.futacha.shared.watch.v269.WatchCommand as Old269Command
import com.valoser.futacha.shared.watch.v269.WatchCommandType as Old269CommandType
import com.valoser.futacha.shared.watch.v269.WatchPhoneStatus as Old269PhoneStatus
import com.valoser.futacha.shared.watch.v269.WatchPostPreview as Old269Preview
import com.valoser.futacha.shared.watch.v269.WatchReadAloudPlaybackState as Old269PlaybackState
import com.valoser.futacha.shared.watch.v269.WatchReadAloudStatus as Old269Status
import com.valoser.futacha.shared.watch.v269.WatchReadAloudStatusUpdate as Old269StatusUpdate
import com.valoser.futacha.shared.watch.v269.WatchSnapshot as Old269Snapshot
import com.valoser.futacha.shared.watch.v269.WatchThreadSummary as Old269Thread
import com.valoser.futacha.shared.watch.v269.decodeWatchClockRequestPayload as old269DecodeClockRequest
import com.valoser.futacha.shared.watch.v269.encodeWatchClockRequestPayload as old269EncodeClockRequest
import com.valoser.futacha.shared.watch.v269.hasValidTransportShape as old269ShapeIsValid

/**
 * Phase 14 stage 1, design 3-5: the public 14.9 (269) phone and watch against this build, one side updated at a
 * time. [WatchCrossVersionTest] does the same against the Phase 10 copy, which is newer than 269: 269 sends no
 * protocol version anywhere. The messages 269 sends are pinned as bytes (taken from 2cef639a's types, frozen in
 * [com.valoser.futacha.shared.watch.v269]); a failure here means a released device would read or send something else.
 *
 * What happens to a mixed pair above the bytes is decided elsewhere and pinned there: this phone answers a watch that
 * declares no version, and lacks the v2 capability, with 「unsupported」 and an update notice
 * (app-android OutdatedWatchDecisionTest, Watch269PhoneSideTest); this watch shows 「phone outdated」 for a snapshot
 * without a version once the grace period is over (app-wear WatchPeerStateTest).
 */
class Watch269CrossVersionTest {
    /** Both versions decode with this configuration (2cef639a: WatchSyncManager, PhoneCommandClient, the listener, the store). */
    private val json = Json { ignoreUnknownKeys = true }

    private val old269Status = Old269Status("may-b", "https://may.2chan.net/b/", "1", Old269PlaybackState.Paused, "2", 1, 42, 1_700_000_000_100L)

    @Test
    fun theMessagesA269PhoneSendsKeepTheirBytes() {
        val snapshot = Old269Snapshot(
            1_700_000_000_000L, listOf(Old269Board("may-b", "may/b", "二次元", "https://may.2chan.net/b/", true)),
            listOf(
                Old269Thread(
                    "1", "may-b", "may/b", "https://may.2chan.net/b/", "スレ😀", null, 42, 40, 2, 1_699_999_999_000L, true,
                    listOf(Old269Preview("2", "本文", "12:00")), old269Status
                )
            ),
            listOf("ワード"), 2, 1
        )
        assertEquals(SNAPSHOT_FROM_269, json.encodeToString(Old269Snapshot.serializer(), snapshot))
        assertEquals(
            ALERT_FROM_269,
            json.encodeToString(Old269Alert.serializer(), Old269Alert(9L, listOf(Old269AlertMatch("1", "may-b", "may/b", "https://may.2chan.net/b/", "スレ", 3))))
        )
        assertEquals(PHONE_STATUS_FROM_269, json.encodeToString(Old269PhoneStatus.serializer(), Old269PhoneStatus(1_700_000_000_200L, 1_700_000_000_150L, true)))
        assertEquals(UPDATE_FROM_269, json.encodeToString(Old269StatusUpdate.serializer(), Old269StatusUpdate(old269Status, 1_700_000_000_100L, 3L, 4L)))
    }

    @Test
    fun theMessagesA269WatchSendsKeepTheirBytes() {
        assertEquals(
            COMMAND_FROM_269,
            json.encodeToString(Old269Command.serializer(), Old269Command(Old269CommandType.OpenThreadOnPhone, "may-b", "https://may.2chan.net/b/", "1", "c-1"))
        )
        assertEquals(BARE_COMMAND_FROM_269, json.encodeToString(Old269Command.serializer(), Old269Command(Old269CommandType.Refresh)))
        assertEquals(REQUEST_FROM_269, old269EncodeClockRequest(1_700_000_000_150L).decodeToString())
    }

    /** Old phone × new watch: everything a 269 phone sends is read, with the defaults for what 269 never sends. */
    @Test
    fun thisWatchReadsWhatA269PhoneSends() {
        val snapshot = json.decodeFromString(WatchSnapshot.serializer(), SNAPSHOT_FROM_269)
        assertTrue(snapshot.hasValidTransportShape())
        assertTrue(shouldAcceptWatchSnapshot(null, snapshot.generatedAtMillis, nowMillis = 1_700_000_000_500L))
        assertEquals("スレ😀", snapshot.threads.single().title)
        assertEquals(WatchReadAloudPlaybackState.Paused, snapshot.threads.single().readAloudStatus?.state)
        assertEquals(0L, snapshot.sessionId)
        assertEquals(0L, snapshot.sequence)

        val alert = json.decodeFromString(WatchAlert.serializer(), ALERT_FROM_269)
        assertNull(alert.totalMatches)
        assertEquals(listOf("1"), alert.matches.map { it.threadId })

        val status = json.decodeFromString(WatchPhoneStatus.serializer(), PHONE_STATUS_FROM_269)
        assertEquals(WatchPhoneStatus(1_700_000_000_200L, 1_700_000_000_150L, isSupported = true, droppedCommand = false, protocolVersion = 1), status)

        val update = json.decodeFromString(WatchReadAloudStatusUpdate.serializer(), UPDATE_FROM_269)
        assertEquals(3L, update.sessionId)
        assertEquals(4L, update.sequence)
        assertEquals("2", update.status?.postId)
    }

    /** New phone × old watch, the phone's side: a 269 watch declares version 1 in both requests and commands. */
    @Test
    fun thisPhoneReadsWhatA269WatchSends() {
        val command = json.decodeFromString(WatchCommand.serializer(), COMMAND_FROM_269)
        assertEquals(WatchCommand(WatchCommandType.OpenThreadOnPhone, "may-b", "https://may.2chan.net/b/", "1", "c-1", protocolVersion = 1), command)
        assertEquals(WatchCommand(WatchCommandType.Refresh, protocolVersion = 1), json.decodeFromString(WatchCommand.serializer(), BARE_COMMAND_FROM_269))

        val request = REQUEST_FROM_269.encodeToByteArray()
        assertEquals(1_700_000_000_150L, decodeWatchClockRequestPayload(request))
        assertEquals(1, decodeWatchClockRequestProtocolVersion(request))
    }

    /** New phone × old watch, the watch's side: what this phone sends (when it serves the watch at all) still decodes. */
    @Test
    fun a269WatchReadsWhatThisPhoneSends() {
        val threads = List(20) { i ->
            WatchThreadSummary(
                "$i", "may-b", "may/b", "https://may.2chan.net/b/", "スレ$i 😀", "https://may.2chan.net/b/thumb/${i}s.jpg",
                100 + i, 100, i, 1_700_000_000_000L, i % 3 == 0,
                List(5) { WatchPostPreview("${i}0$it", "本文".repeat(400), "12:00") },
                if (i == 0) WatchReadAloudStatus("may-b", "https://may.2chan.net/b/", "0", WatchReadAloudPlaybackState.Speaking, "5", 3, 9, 1_700_000_000_500L) else null
            )
        }
        val built = WatchSnapshot(
            1_700_000_001_000L, List(80) { WatchBoard("b$it", "板$it", "二次元", "https://may.2chan.net/b$it/", it < 3) },
            threads, List(50) { "ワード$it" }, watchUnreadTotal(threads), threads.count { it.isWatchWordMatch },
            sessionId = 0x7fff_0000_1234L, sequence = 41L
        )
        val fitted = fitWatchSnapshotWithinPayload(built.withoutFieldsTheWatchDoesNotShow(), 95 * 1024) {
            json.encodeToString(WatchSnapshot.serializer(), it)
        }!!
        val received = json.decodeFromString(Old269Snapshot.serializer(), fitted.encoded)
        assertTrue(received.old269ShapeIsValid(), "the 269 watch would drop it")
        assertEquals(fitted.snapshot.threads.map { it.threadId }, received.threads.map { it.threadId })
        assertEquals(fitted.snapshot.unreadTotal, received.unreadTotal)

        val alert = fitWatchAlertWithinPayload(
            WatchAlert(1_700_000_002_000L, List(60) { WatchAlertMatch("$it", "may-b", "may/b".repeat(10), "https://may.2chan.net/b/", "スレ".repeat(80), it) }),
            8 * 1024
        ) { json.encodeToString(WatchAlert.serializer(), it).encodeToByteArray().size }!!.copy(totalMatches = 60, madeOrder = WatchReadAloudOrder(7_000L, 41L, 9L))
        val oldAlert = json.decodeFromString(Old269Alert.serializer(), json.encodeToString(WatchAlert.serializer(), alert))
        assertEquals(alert.matches.map { it.threadId }, oldAlert.matches.map { it.threadId })

        // The refusal a 269 watch gets: the two newer fields are skipped, 「unsupported」 is read.
        val refusal = WatchPhoneStatus(1_700_000_003_000L, 0L, isSupported = false, droppedCommand = true, protocolVersion = WATCH_PROTOCOL_VERSION)
        val oldStatus = json.decodeFromString(Old269PhoneStatus.serializer(), json.encodeToString(WatchPhoneStatus.serializer(), refusal))
        assertEquals(Old269PhoneStatus(1_700_000_003_000L, 0L, isSupported = false), oldStatus)

        val update = WatchReadAloudStatusUpdate(null, 7L, 3L, 4L)
        assertEquals(Old269StatusUpdate(null, 7L, 3L, 4L), json.decodeFromString(Old269StatusUpdate.serializer(), json.encodeToString(WatchReadAloudStatusUpdate.serializer(), update)))
    }

    /**
     * Old phone × new watch, the phone's side: a 269 phone takes this watch's commands (the version is skipped), but
     * reads no clock from this watch's request (`<millis>;2` is not a number to it), so it echoes 0 and this watch
     * learns no clock offset from that phone. Pinned as it is today.
     */
    @Test
    fun a269PhoneReadsWhatThisWatchSends() {
        for (type in WatchCommandType.entries.filter { it.readByEveryPhone }) {
            val sent = WatchCommand(type, "may-b", "https://may.2chan.net/b/", "1", "c-$type", WATCH_PROTOCOL_VERSION)
            val old = json.decodeFromString(Old269Command.serializer(), json.encodeToString(WatchCommand.serializer(), sent))
            assertEquals(Old269Command(Old269CommandType.valueOf(type.name), "may-b", "https://may.2chan.net/b/", "1", "c-$type"), old)
        }
        assertEquals(WatchCommandType.entries.filter { it.readByEveryPhone }.map { it.name }, Old269CommandType.entries.map { it.name })

        val request = encodeWatchClockRequestPayload(1_700_000_000_150L)
        assertEquals("1700000000150;$WATCH_PROTOCOL_VERSION", request.decodeToString())
        assertEquals(0L, old269DecodeClockRequest(request))
        assertFalse(request.decodeToString() == REQUEST_FROM_269)
    }

    private companion object {
        const val SNAPSHOT_FROM_269 = """{"generatedAtMillis":1700000000000,"boards":[{"id":"may-b","name":"may/b","category":"二次元","url":"https://may.2chan.net/b/","pinned":true}],"threads":[{"threadId":"1","boardId":"may-b","boardName":"may/b","boardUrl":"https://may.2chan.net/b/","title":"スレ😀","thumbnailUrl":null,"replyCount":42,"previousReplyCount":40,"newReplyCount":2,"lastVisitedEpochMillis":1699999999000,"isWatchWordMatch":true,"previewPosts":[{"postId":"2","text":"本文","postedAtText":"12:00"}],"readAloudStatus":{"boardId":"may-b","boardUrl":"https://may.2chan.net/b/","threadId":"1","state":"Paused","postId":"2","currentIndex":1,"totalPosts":42,"updatedAtMillis":1700000000100}}],"watchWords":["ワード"],"unreadTotal":2,"watchMatchTotal":1}"""
        const val ALERT_FROM_269 = """{"detectedAtMillis":9,"matches":[{"threadId":"1","boardId":"may-b","boardName":"may/b","boardUrl":"https://may.2chan.net/b/","title":"スレ","replyCount":3}]}"""
        const val PHONE_STATUS_FROM_269 = """{"phoneNowMillis":1700000000200,"watchSentAtMillis":1700000000150}"""
        const val UPDATE_FROM_269 = """{"status":{"boardId":"may-b","boardUrl":"https://may.2chan.net/b/","threadId":"1","state":"Paused","postId":"2","currentIndex":1,"totalPosts":42,"updatedAtMillis":1700000000100},"updatedAtMillis":1700000000100,"sessionId":3,"sequence":4}"""
        const val COMMAND_FROM_269 = """{"type":"OpenThreadOnPhone","boardId":"may-b","boardUrl":"https://may.2chan.net/b/","threadId":"1","commandId":"c-1"}"""
        const val BARE_COMMAND_FROM_269 = """{"type":"Refresh"}"""
        const val REQUEST_FROM_269 = "1700000000150"
    }
}
