package com.valoser.futacha

import com.valoser.futacha.shared.watch.WATCH_ALERT_SHOWN_PATH
import com.valoser.futacha.shared.watch.WATCH_COMMAND_PATH
import com.valoser.futacha.shared.watch.WATCH_REQUEST_SNAPSHOT_PATH
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_ACK_PATH
import com.valoser.futacha.shared.watch.WATCH_WATCH_CAPABILITY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.async
import java.io.File

/** Pins how the phone listener sorts what the watch sends (Phase 9, 9-1). */
class PhoneWatchListenerRoutingTest {
    @Test
    fun onlyTheSnapshotReceiptIsReadAsADataItem() {
        // An older watch queued requests and commands as DataItems while disconnected; they would run late.
        assertEquals(PhoneWatchRoute.Ignore, routePhoneWatchDataItem(WATCH_REQUEST_SNAPSHOT_PATH))
        assertEquals(PhoneWatchRoute.SnapshotAck, routePhoneWatchDataItem(WATCH_SNAPSHOT_ACK_PATH))
        assertEquals(PhoneWatchRoute.Ignore, routePhoneWatchDataItem(WATCH_COMMAND_PATH))
        assertEquals(PhoneWatchRoute.Ignore, routePhoneWatchDataItem("/futacha/unknown"))
    }

    @Test
    fun onlyRequestsAndCommandsAreReadAsMessages() {
        assertEquals(PhoneWatchRoute.RequestSnapshot, routePhoneWatchMessage(WATCH_REQUEST_SNAPSHOT_PATH))
        assertEquals(PhoneWatchRoute.Ignore, routePhoneWatchMessage(WATCH_SNAPSHOT_ACK_PATH))
        assertEquals(PhoneWatchRoute.Command, routePhoneWatchMessage(WATCH_COMMAND_PATH))
        assertEquals(PhoneWatchRoute.Ignore, routePhoneWatchMessage(null))
    }

    @Test
    fun theManifestWakesTheListenerOnTheV2WatchCapabilityAndTheWatchPaths() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val service = manifest.substringAfter(".PhoneWatchDataLayerListenerService").substringBefore("</service>")
        assertFalse(service.contains("com.google.android.gms.wearable.NODE_CHANGED"))
        assertTrue(service.contains("com.google.android.gms.wearable.CAPABILITY_CHANGED"))
        val paths = Regex("""android:path="(/futacha/[^"]+)"""").findAll(service).map { it.groupValues[1] }.toSet()
        assertEquals(setOf(WATCH_REQUEST_SNAPSHOT_PATH, WATCH_COMMAND_PATH, WATCH_SNAPSHOT_ACK_PATH, WATCH_ALERT_SHOWN_PATH), paths)
        val filters = Regex("""<intent-filter>(.*?)</intent-filter>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(service).map { it.groupValues[1] }.toList()
        fun pathsFor(action: String) = filters.filter { it.contains(action) }
            .flatMap { f -> Regex("""android:path="([^"]+)"""").findAll(f).map { it.groupValues[1] }.toList() }.toSet()
        assertEquals(setOf("/$WATCH_WATCH_CAPABILITY"), pathsFor("CAPABILITY_CHANGED"))
        assertEquals(setOf(WATCH_SNAPSHOT_ACK_PATH), pathsFor("DATA_CHANGED"))
        assertEquals(setOf(WATCH_REQUEST_SNAPSHOT_PATH, WATCH_COMMAND_PATH, WATCH_ALERT_SHOWN_PATH), pathsFor("MESSAGE_RECEIVED"))
        // The watch's reply is taken before the mode, the database and the sync: the send waits for it.
        val listener = File("src/main/java/com/valoser/futacha/PhoneWatchDataLayerListenerService.kt").readText()
        val received = listener.indexOf("override fun onMessageReceived(")
        assertTrue(listener.indexOf("takeWatchAlertShown(", received) in received until listener.indexOf("isFutachaMode()", received))
    }

    /** Audit 06: a command that arrives before the phone is ready is reported back as dropped, not lost silently. */
    @Test
    fun onlyACommandWithoutAManagerIsReportedAsDropped() {
        assertTrue(phoneWatchMessageDroppedWithoutManager(PhoneWatchRoute.Command))
        assertFalse(phoneWatchMessageDroppedWithoutManager(PhoneWatchRoute.RequestSnapshot))
        assertFalse(phoneWatchMessageDroppedWithoutManager(PhoneWatchRoute.Ignore))
    }

    /** A watch's reply reaches the waiting send; one of no sane size, or of another path, does not. */
    @Test
    fun aWatchsReplyThatItShowsTheAlertReachesTheWaitingSend() = kotlinx.coroutines.runBlocking {
        val replies = WatchAlertShownReplies()
        val shown = async {
            replies.allShown("id", listOf("watch"), waitMillis = 5_000) {
                assertFalse(takeWatchAlertShown(WATCH_COMMAND_PATH, "id".encodeToByteArray(), "watch", replies))
                assertTrue(takeWatchAlertShown(WATCH_ALERT_SHOWN_PATH, ByteArray(0), "watch", replies))
                assertTrue(takeWatchAlertShown(WATCH_ALERT_SHOWN_PATH, ByteArray(65) { 'a'.code.toByte() }, "watch", replies))
                assertEquals(1, replies.waitingCount)
                assertTrue(takeWatchAlertShown(WATCH_ALERT_SHOWN_PATH, "id".encodeToByteArray(), "watch", replies))
                true
            }
        }
        assertTrue(shown.await())
    }
}
