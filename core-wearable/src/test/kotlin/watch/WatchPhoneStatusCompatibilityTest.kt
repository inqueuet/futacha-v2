package com.valoser.futacha.shared.watch

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WatchPhoneStatusCompatibilityTest {
    private val json = Json { ignoreUnknownKeys = true }

    /** The status as an older watch knows it. */
    @Serializable
    private data class OlderWatchPhoneStatus(val phoneNowMillis: Long, val watchSentAtMillis: Long = 0L, val isSupported: Boolean = true)

    @Test fun anOlderWatchReadsTheNewField() {
        val encoded = json.encodeToString(WatchPhoneStatus.serializer(), WatchPhoneStatus(5L, droppedCommand = true))
        assertEquals(OlderWatchPhoneStatus(5L), json.decodeFromString(OlderWatchPhoneStatus.serializer(), encoded))
        assertTrue(json.decodeFromString(WatchPhoneStatus.serializer(), encoded).droppedCommand)
    }

    @Test fun anOlderPhoneMeansNothingWasDropped() {
        val decoded = json.decodeFromString(WatchPhoneStatus.serializer(), """{"phoneNowMillis":5,"watchSentAtMillis":3,"isSupported":true}""")
        assertFalse(decoded.droppedCommand)
    }

    @Test fun anOlderPhoneHasProtocolVersionOne() {
        val decoded = json.decodeFromString(WatchPhoneStatus.serializer(), """{"phoneNowMillis":5}""")
        assertEquals(1, decoded.protocolVersion)
    }

    @Test fun theProtocolVersionTravelsAndAnOlderWatchIgnoresIt() {
        val encoded = json.encodeToString(WatchPhoneStatus.serializer(), WatchPhoneStatus(5L, protocolVersion = WATCH_PROTOCOL_VERSION))
        assertEquals(2, json.decodeFromString(WatchPhoneStatus.serializer(), encoded).protocolVersion)
        assertEquals(OlderWatchPhoneStatus(5L), json.decodeFromString(OlderWatchPhoneStatus.serializer(), encoded))
    }
}
