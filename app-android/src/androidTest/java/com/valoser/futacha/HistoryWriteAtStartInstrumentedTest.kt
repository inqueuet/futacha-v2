package com.valoser.futacha

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.createAppStateStore
import com.valoser.futacha.shared.state.room.history.HistoryRowWrites
import com.valoser.futacha.shared.util.createFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 12-S3 (design part 2, 1-7): the history's tables share the compatibility database's one connection (TRUNCATE), so
 * a history write right after start waits while the compatibility store's start-up repair (initializeOnce, one long
 * transaction) runs. Measured here on the device's own data: the first history read (the store's choice, and the
 * import on its first time), one history write alone, and one made while a compatibility store starts.
 */
class HistoryWriteAtStartInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun entry(at: Long) = ThreadHistoryEntry(
        threadId = "990001", boardId = "b", title = "計測", titleImageUrl = "", boardName = "二次元裏",
        boardUrl = "https://may.2chan.net/b/", lastVisitedEpochMillis = at, replyCount = 1,
    )

    private inline fun millis(block: () -> Unit): Long {
        val started = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000
    }

    @Test
    fun aHistoryWriteRightAfterStartIsTimedAloneAndDuringTheCompatibilityRepair(): Unit = runBlocking {
        val store = createAppStateStore(context, createFileSystem(context))
        lateinit var saved: List<ThreadHistoryEntry>
        val firstRead = millis { saved = store.history.first() }
        Log.i("HistoryWriteAtStart", "firstRead=${firstRead}ms entries=${saved.size}")
        try {
            repeat(5) { round ->
                val alone = millis { entry(2_000_000L + round * 2).let { e -> store.prependOrReplaceHistoryEntry(e, store.askHistoryOpen(e.threadId, e.boardId, e.boardUrl)) } }
                val compat = AndroidCompatibilityStore(context)
                try {
                    val repair = async(Dispatchers.IO) { millis { compat.initialize() } }
                    HistoryRowWrites.nanos.set(0)
                    val during = millis { entry(2_000_001L + round * 2).let { e -> store.prependOrReplaceHistoryEntry(e, store.askHistoryOpen(e.threadId, e.boardId, e.boardUrl)) } }
                    Log.i(
                        "HistoryWriteAtStart",
                        "round=${round + 1} alone=${alone}ms duringRepair=${during}ms transaction=${HistoryRowWrites.nanos.get() / 1_000_000}ms repair=${repair.await()}ms",
                    )
                } finally {
                    compat.closeForTest()
                }
            }
            assertEquals("990001", store.history.first().first().threadId)
        } finally {
            store.setHistory(saved)
            store.close()
        }
    }
}
