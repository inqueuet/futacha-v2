package com.valoser.futacha

import com.google.android.gms.wearable.DataMap
import com.valoser.futacha.shared.watch.WATCH_ALERT_KEY
import com.valoser.futacha.shared.watch.WATCH_UPDATED_AT_KEY
import com.valoser.futacha.shared.watch.WatchAlert
import com.valoser.futacha.shared.watch.WatchAlertMatch
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 14 stage 1, design 3-5, the phone's side. A 269 watch (the public 14.9, bytes from 2cef639a, pinned in
 * core-wearable's Watch269CrossVersionTest) declares no protocol version, so this phone takes it as version 1: when the
 * capability lookup shows it lacks the v2 capability, it is answered 「unsupported」 with an update notice; when the
 * lookup failed it is served as before. Also the 8 KiB cap on the alert message this phone sends.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class Watch269PhoneSideTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun a269WatchDeclaresVersionOneAndIsRefusedOnlyWhenTheLookupSaysSo() {
        val request = "1700000000150".encodeToByteArray()
        val command = """{"type":"OpenThreadOnPhone","boardId":"may-b","boardUrl":"https://may.2chan.net/b/","threadId":"1","commandId":"c-1"}"""
            .encodeToByteArray()
        assertEquals(1, declaredWatchProtocolVersion(PhoneWatchRoute.RequestSnapshot, request))
        assertEquals(1, declaredWatchProtocolVersion(PhoneWatchRoute.Command, command))
        assertEquals(1, declaredWatchProtocolVersion(PhoneWatchRoute.Command, """{"type":"Refresh"}""".encodeToByteArray()))

        assertTrue(isOutdatedWatchRequest("watch-269", v2WatchNodeIds = setOf("watch-new")))
        assertTrue(isOutdatedWatchRequest("watch-269", v2WatchNodeIds = emptySet()))
        assertFalse("a failed lookup serves it as before", isOutdatedWatchRequest("watch-269", v2WatchNodeIds = null))
        assertFalse(isOutdatedWatchRequest("watch-269", v2WatchNodeIds = setOf("watch-269")))
    }

    private fun sentAlert(payload: ByteArray): WatchAlert {
        assertTrue("${payload.size} bytes", payload.size <= 8 * 1024)
        val map = DataMap.fromByteArray(payload)
        val sent = json.decodeFromString(WatchAlert.serializer(), checkNotNull(map.getString(WATCH_ALERT_KEY)))
        assertEquals(sent.detectedAtMillis, map.getLong(WATCH_UPDATED_AT_KEY))
        return sent
    }

    /** Over 8 KiB the titles (48 characters) and board names (24) are cut first; every match is kept when that is enough. */
    @Test
    fun anOverLongAlertHasItsTitlesCutFirst() {
        assertEquals(8 * 1024, WATCH_ALERT_PAYLOAD_MAX_BYTES)
        val detected = WatchAlert(
            detectedAtMillis = 1_700_000_002_000L, totalMatches = 60,
            matches = List(8) { WatchAlertMatch("$it", "may-b", "may/b".repeat(40), "https://may.2chan.net/b/", "スレ".repeat(600), it) }
        )
        val sent = sentAlert(checkNotNull(fittedWatchAlertPayload(detected, json)))
        assertEquals(60, sent.totalMatches)
        assertEquals((0 until 8).map { "$it" }, sent.matches.map { it.threadId })
        assertTrue(sent.matches.all { it.title.length == 48 && it.title.endsWith("…") })
        assertTrue(sent.matches.all { it.boardName.length == 24 && it.boardName.endsWith("…") })
    }

    /** When cutting is not enough, matches are dropped from the end, as many as needed and no more. */
    @Test
    fun thenMatchesAreDroppedFromTheEnd() {
        val detected = WatchAlert(
            detectedAtMillis = 1_700_000_002_000L, totalMatches = 8,
            matches = List(8) { WatchAlertMatch("$it", "may-b", "may/b", "https://may.2chan.net/b/" + "x".repeat(1_500), "スレ", it) }
        )
        val payload = checkNotNull(fittedWatchAlertPayload(detected, json))
        val sent = sentAlert(payload)
        assertEquals(8, sent.totalMatches)
        assertTrue(sent.matches.size in 1 until 8)
        assertEquals((0 until sent.matches.size).map { "$it" }, sent.matches.map { it.threadId })
        val oneMore = detected.copy(matches = detected.matches.take(sent.matches.size + 1))
        assertTrue("one more match would not fit", checkNotNull(fittedWatchAlertPayload(oneMore, json)).let { sentAlert(it).matches.size } == sent.matches.size)
    }

    @Test
    fun aSmallAlertIsSentUnchanged() {
        val detected = WatchAlert(9L, listOf(WatchAlertMatch("1", "may-b", "may/b", "https://may.2chan.net/b/", "スレ", 3)), totalMatches = 1)
        val map = DataMap.fromByteArray(fittedWatchAlertPayload(detected, json)!!)
        assertEquals(detected, json.decodeFromString(WatchAlert.serializer(), map.getString(WATCH_ALERT_KEY)!!))
    }

    @Test
    fun anAlertThatCannotBeShortenedEnoughIsNotSent() {
        val detected = WatchAlert(9L, listOf(WatchAlertMatch("1", "may-b", "may/b", "https://may.2chan.net/b/" + "x".repeat(9_000), "スレ", 3)), totalMatches = 1)
        assertNull(fittedWatchAlertPayload(detected, json))
    }
}
