package com.valoser.futacha.shared.watch

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.util.cutTextMarked

// 11-9: audit 08 (an alert over 8 KiB was dropped whole), 73 (the total) and 23 (fields no watch shows), and the
// old/new phone x watch combinations.
class WatchAlertPayloadFittingTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun size(alert: WatchAlert) = json.encodeToString(WatchAlert.serializer(), alert).encodeToByteArray().size

    private fun match(i: Int, title: String) = WatchAlertMatch("$i", "b", "板", "https://may.2chan.net/b/", title, i)

    @Test fun longTitlesAreCutBeforeAnyMatchIsDropped() {
        val alert = WatchAlert(1L, (1..8).map { match(it, "猫".repeat(600)) }, totalMatches = 163)
        assertTrue(size(alert) > 8 * 1024)
        val fitted = assertNotNull(fitWatchAlertWithinPayload(alert, 8 * 1024, ::size))
        assertEquals(8, fitted.matches.size)
        assertEquals(163, fitted.totalMatches)
        assertTrue(fitted.matches.all { it.title.length <= WATCH_ALERT_FITTED_TITLE_CHARS && it.title.endsWith("…") })
        assertTrue(size(fitted) <= 8 * 1024)
    }

    @Test fun matchesAreDroppedFromTheEndWhenCuttingIsNotEnough() {
        val alert = WatchAlert(1L, (1..8).map { match(it, "t") }, totalMatches = 8)
        val limit = size(alert.copy(matches = alert.matches.take(3)))
        val fitted = assertNotNull(fitWatchAlertWithinPayload(alert, limit, ::size))
        assertEquals(listOf("1", "2", "3"), fitted.matches.map { it.threadId })
        assertEquals(8, fitted.totalMatches)
        assertNull(fitWatchAlertWithinPayload(alert, 10, ::size))
        // One that fits is left as it is.
        assertEquals(alert, fitWatchAlertWithinPayload(alert, 8 * 1024, ::size))
    }

    @Test fun aCutNeverSplitsASurrogatePair() {
        val cut = ("a".repeat(WATCH_ALERT_FITTED_TITLE_CHARS - 2) + "😀😀").cutTextMarked(WATCH_ALERT_FITTED_TITLE_CHARS)
        assertTrue(cut.none { it.isSurrogate() } || cut.count { it.isHighSurrogate() } == cut.count { it.isLowSurrogate() })
        assertTrue(cut.endsWith("…"))
    }

    /** The alert as a watch before 11-9 decodes it: no totalMatches. */
    @Serializable private data class OldWatchAlert(val detectedAtMillis: Long, val matches: List<WatchAlertMatch>)

    @Test fun oldAndNewPhonesAndWatchesReadEachOther() {
        val newAlert = WatchAlert(1L, listOf(match(1, "t")), totalMatches = 163)
        // New phone -> old watch: the total is skipped.
        val old = json.decodeFromString(OldWatchAlert.serializer(), json.encodeToString(WatchAlert.serializer(), newAlert))
        assertEquals(newAlert.matches, old.matches)
        // Old phone -> new watch: no total, as before.
        val fromOldPhone = json.decodeFromString(WatchAlert.serializer(),
            json.encodeToString(OldWatchAlert.serializer(), OldWatchAlert(1L, listOf(match(1, "t")))))
        assertNull(fromOldPhone.totalMatches)
    }

    /** A thread as a watch before 11-9 needs it: thumbnailUrl present (nullable, no default). */
    @Serializable private data class OldThread(val threadId: String, val thumbnailUrl: String?)
    @Serializable private data class OldSnapshot(val watchWords: List<String>, val threads: List<OldThread>)

    @Test fun theSentSnapshotEmptiesFieldsNoWatchShowsButKeepsTheirKeys() {
        val thread = WatchThreadSummary("1", "b", "板", "https://may.2chan.net/b/", "t", "https://may.2chan.net/b/thumb/1s.jpg",
            1, null, 0, 0L, false, emptyList())
        val snapshot = WatchSnapshot(1L, emptyList(), listOf(thread), listOf("猫"), 0, 0)
        val sent = snapshot.withoutFieldsTheWatchDoesNotShow()
        assertEquals(emptyList(), sent.watchWords)
        assertNull(sent.threads.single().thumbnailUrl)
        assertEquals(snapshot.threads.single().copy(thumbnailUrl = null), sent.threads.single())
        val text = Json.encodeToString(WatchSnapshot.serializer(), sent)
        assertTrue("\"watchWords\":[]" in text && "\"thumbnailUrl\":null" in text)
        // An older watch still decodes it.
        assertEquals(OldThread("1", null), json.decodeFromString(OldSnapshot.serializer(), text).threads.single())
    }
}
