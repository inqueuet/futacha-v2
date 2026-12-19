package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A stopped reading stays stopped on the watch: a full snapshot of before the stop sent again, the watch app ending and a
 * late update of before the stop, and a phone clock set back a little under the phone's numbering.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadAloudOrderAcrossRestartTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val boardUrl = "https://may.2chan.net/b/"

    @Before
    fun reset() {
        WatchSnapshotStoreAccess.forget()
        for (name in listOf("futacha_watch_snapshot", "futacha_watch_read_aloud", "futacha_watch_read_aloud_order")) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun speaking(at: Long) = WatchReadAloudStatus("may-b", boardUrl, "1", WatchReadAloudPlaybackState.Speaking, null, 0, 10, at)

    private fun snapshot(generatedAt: Long, status: WatchReadAloudStatus?) = WatchSnapshot(
        generatedAt, listOf(WatchBoard("may-b", "may/b", "", boardUrl, false)),
        listOf(WatchThreadSummary("1", "may-b", "may/b", boardUrl, "スレ", null, 10, 10, 0, generatedAt, false, emptyList(),
            readAloudStatus = status)),
        emptyList(), 10, 0
    )

    private fun shownStatus() = WatchSnapshotStore.observe().value?.threads?.single()?.readAloudStatus

    @Test
    fun aStopStaysStoppedAcrossACopyOfBeforeItAndARestart() = runBlocking {
        val now = System.currentTimeMillis()
        val before = snapshot(now - 5_000L, speaking(now - 5_000L))
        WatchSnapshotStore.save(context, before)
        val start = WatchReadAloudStatusUpdate(speaking(now - 4_000L), now - 4_000L, sessionId = 7L, sequence = 1L)
        val stop = WatchReadAloudStatusUpdate(status = null, updatedAtMillis = now - 3_000L, sessionId = 7L, sequence = 2L)
        WatchSnapshotStore.applyReadAloudStatusUpdate(context, start)
        WatchSnapshotStore.applyReadAloudStatusUpdate(context, stop)
        assertNull(shownStatus())

        // The full snapshot of before the stop arrives again.
        WatchSnapshotStore.save(context, before)
        assertNull("a copy of before the stop brought the reading back", shownStatus())

        // The watch app ends; a late copy of the update of before the stop arrives after the start.
        WatchSnapshotStoreAccess.forget()
        WatchSnapshotStore.applyReadAloudStatusUpdate(context, start)
        WatchSnapshotStore.save(context, before)
        assertNull("a late update of before the stop brought the reading back after a restart", shownStatus())

        // A reading started after the stop, in a snapshot made after it, is shown.
        val later = snapshot(now - 1_000L, speaking(now - 1_000L))
        WatchSnapshotStore.save(context, later)
        assertEquals(WatchReadAloudPlaybackState.Speaking, shownStatus()?.state)
    }

    @Test
    fun aNumberedUpdateIsTakenWhenThePhoneClockWentBack() = runBlocking {
        val now = System.currentTimeMillis()
        WatchSnapshotStore.save(context, snapshot(now - 5_000L, null))
        WatchSnapshotStore.applyReadAloudStatusUpdate(context,
            WatchReadAloudStatusUpdate(speaking(now - 2_000L), now - 2_000L, sessionId = 9L, sequence = 1L))
        assertEquals(WatchReadAloudPlaybackState.Speaking, shownStatus()?.state)
        // The phone's clock was set back a little: the stop carries an earlier time, and a higher number.
        WatchSnapshotStore.applyReadAloudStatusUpdate(context,
            WatchReadAloudStatusUpdate(status = null, updatedAtMillis = now - 2_500L, sessionId = 9L, sequence = 2L))
        assertNull("a stop with a higher number and an earlier time did not take effect", shownStatus())
        val paused = speaking(now - 2_600L).copy(state = WatchReadAloudPlaybackState.Paused)
        WatchSnapshotStore.applyReadAloudStatusUpdate(context,
            WatchReadAloudStatusUpdate(paused, now - 2_600L, sessionId = 9L, sequence = 3L))
        assertEquals(WatchReadAloudPlaybackState.Paused, shownStatus()?.state)
    }
}
