package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** State goes to the watch as an urgent DataItem only (Phase 9, 9-1), the snapshot with its protocol version. */
class PhoneWatchStateTransportSourceContractTest {
    private val source = File("src/main/java/com/valoser/futacha/WatchSyncManager.kt").readText()

    @Test
    fun snapshotsAndReadAloudStatusAreNotSentAsMessages() {
        assertFalse(source.contains("sendMessage(node.id, WATCH_SNAPSHOT_PATH"))
        assertFalse(source.contains("sendMessage(node.id, WATCH_READ_ALOUD_STATUS_PATH"))
        assertEquals(2, Regex("""asPutDataRequest\(\)\.setUrgent\(\)""").findAll(source).count())
    }

    @Test
    fun theSnapshotCarriesTheProtocolVersion() {
        assertTrue(source.contains("dataMap.putLong(WATCH_PROTOCOL_VERSION_KEY, WATCH_PROTOCOL_VERSION.toLong())"))
    }
}
