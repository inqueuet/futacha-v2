package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins how the released watch stores snapshots (Phase 5, P5-0) before P5-1 changes the saved form:
 * the preference file and key, the stored JSON, "same content → no save (no ack)", and older snapshots ignored.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchSnapshotStoreRobolectricTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = Json { ignoreUnknownKeys = true }

    private fun snapshot(generatedAt: Long, title: String = "スレ") = WatchSnapshot(
        generatedAtMillis = generatedAt,
        boards = listOf(WatchBoard("may-b", "may/b", "二次元", "https://may.2chan.net/b/", false)),
        threads = listOf(
            WatchThreadSummary(
                "123", "may-b", "may/b", "https://may.2chan.net/b/", title, null,
                10, 8, 2, 0L, false, emptyList()
            )
        ),
        watchWords = emptyList(),
        unreadTotal = 2,
        watchMatchTotal = 0
    )

    private val prefs get() = context.getSharedPreferences("futacha_watch_snapshot", Context.MODE_PRIVATE)

    @Before
    fun reset() {
        // The store is a process-wide object; start every test without a snapshot in memory.
        val field = WatchSnapshotStore::class.java.getDeclaredField("snapshotState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(WatchSnapshotStore) as MutableStateFlow<WatchSnapshot?>).value = null
        prefs.edit().clear().commit()
    }

    @Test
    fun aSavedSnapshotIsWrittenUnderTheReleasedKeyAsItsJson() = runBlocking {
        val s = snapshot(System.currentTimeMillis() - 1_000L)
        assertTrue(WatchSnapshotStore.save(context, s))
        val stored = prefs.getString("snapshot_json", null)
        assertEquals(json.encodeToString(WatchSnapshot.serializer(), s), stored)
        assertEquals(s, WatchSnapshotStore.observe().value)
    }

    @Test
    fun theSameContentIsNotSavedAgainSoNoAckIsSent() = runBlocking {
        val s = snapshot(System.currentTimeMillis() - 1_000L)
        assertTrue(WatchSnapshotStore.save(context, s))
        assertFalse(WatchSnapshotStore.save(context, s))
    }

    @Test
    fun anOlderSnapshotDoesNotReplaceANewerOne() = runBlocking {
        val now = System.currentTimeMillis()
        val newer = snapshot(now - 1_000L, "新しい")
        assertTrue(WatchSnapshotStore.save(context, newer))
        assertFalse(WatchSnapshotStore.save(context, snapshot(now - 60_000L, "古い")))
        assertEquals(newer, WatchSnapshotStore.observe().value)
    }

    @Test
    fun aSnapshotStoredByTheReleasedWatchIsReadBack() = runBlocking {
        // What an already-installed watch has on disk; an updated watch must still read it.
        val s = snapshot(System.currentTimeMillis() - 1_000L)
        prefs.edit().putString("snapshot_json", json.encodeToString(WatchSnapshot.serializer(), s)).commit()
        assertEquals(s, WatchSnapshotStore.getSnapshot(context))
    }

    @Test
    fun aBrokenOrBadlyShapedStoredSnapshotIsIgnored() = runBlocking {
        prefs.edit().putString("snapshot_json", "{broken").commit()
        assertNull(WatchSnapshotStore.getSnapshot(context))
        val badTotals = snapshot(System.currentTimeMillis()).copy(unreadTotal = 99)
        assertNull(WatchSnapshotStore.decodeSnapshot(json.encodeToString(WatchSnapshot.serializer(), badTotals)))
    }

    /**
     * Audit 03: a snapshot already saved through the Data Layer read at app open was never acknowledged when the
     * listener delivered the same item, so the phone kept waiting for the ACK.
     */
    @Test
    fun theSameSnapshotDeliveredAgainIsStillAcknowledged() = runBlocking {
        val s = snapshot(System.currentTimeMillis() - 1_000L)
        assertTrue(WatchSnapshotStore.save(context, s))
        val acked = java.util.concurrent.CountDownLatch(1)
        WatchSnapshotStore.saveEncodedAsync(context, json.encodeToString(WatchSnapshot.serializer(), s)) { acked.countDown() }
        assertTrue(acked.await(5, java.util.concurrent.TimeUnit.SECONDS))
    }

    /**
     * 12-7 (a): snapshots from one phone process are ordered by their send order, not by the phone clock, also after a
     * cold start (the stored JSON keeps the mark). A late older one stays out (audit 04).
     */
    @Test
    fun snapshotsOfOnePhoneProcessAreOrderedBySendOrder() = runBlocking {
        val now = System.currentTimeMillis()
        val first = snapshot(now - 1_000L, "1").copy(sessionId = 7L, sequence = 5L)
        assertTrue(WatchSnapshotStore.save(context, first))
        reset()
        prefs.edit().putString("snapshot_json", json.encodeToString(WatchSnapshot.serializer(), first)).commit()
        // Sent later, dated a minute earlier (the phone clock was set back): taken.
        val afterClockSetBack = snapshot(now - 61_000L, "2").copy(sessionId = 7L, sequence = 6L)
        assertTrue(WatchSnapshotStore.save(context, afterClockSetBack))
        // Sent earlier, arriving late with a later date: refused.
        assertFalse(WatchSnapshotStore.save(context, snapshot(now, "古い").copy(sessionId = 7L, sequence = 4L)))
        assertEquals(afterClockSetBack, WatchSnapshotStore.observe().value)
        // A new phone process falls back to the time comparison.
        assertFalse(WatchSnapshotStore.save(context, snapshot(now - 120_000L, "別").copy(sessionId = 8L, sequence = 1L)))
        assertTrue(WatchSnapshotStore.save(context, snapshot(now - 30_000L, "新").copy(sessionId = 8L, sequence = 1L)))
    }

    /** Audit 02: after a listener-only cold start (nothing in memory) an older snapshot must not replace the saved one. */
    @Test
    fun anOlderSnapshotAfterAColdStartDoesNotReplaceTheSavedOne() = runBlocking {
        val now = System.currentTimeMillis()
        val newer = snapshot(now - 1_000L, "新しい")
        assertTrue(WatchSnapshotStore.save(context, newer))
        reset()
        prefs.edit().putString("snapshot_json", json.encodeToString(WatchSnapshot.serializer(), newer)).commit()
        assertFalse(WatchSnapshotStore.save(context, snapshot(now - 60_000L, "古い")))
        assertEquals(newer, WatchSnapshotStore.observe().value)
        assertEquals(json.encodeToString(WatchSnapshot.serializer(), newer), prefs.getString("snapshot_json", null))
    }
}
