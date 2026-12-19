package com.valoser.futacha.wear.sync

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.wear.WearLog
import com.valoser.futacha.wear.complication.UnreadComplicationService
import com.valoser.futacha.wear.live.ReadAloudLiveUpdateNotifier
import com.valoser.futacha.wear.tile.FutachaTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What the watch shows outside its screens after a save: the read-aloud notice, the tile and the unread complication.
 *
 * Kept apart from the save (2026-12-15): a save is decided by its commit alone, and nothing here can turn a saved
 * snapshot into a failure (before, an exception of the notice or of a requester did, and the phone's acknowledgement was
 * not sent). Each target keeps the generation asked for and the one delivered: a request that fails leaves the delivered
 * one where it was and is tried again after the spacing, at most [MAX_RETRIES] times in a row (before, the owed
 * complication was marked done before its request, and a failure lost it).
 *
 * The tile and the complication are asked at most once per [minIntervalMillis] (the system drops more); one asked inside
 * the interval is sent once it has passed, carrying what is owed then.
 */
internal class WatchDisplays(
    private val scope: CoroutineScope,
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
    private val minIntervalMillis: Long = 60_000L,
    private val targets: Targets = Targets.Android,
) {
    /** The calls to the system, one per target (a test's fakes in place of the system). */
    interface Targets {
        fun notice(context: Context, snapshot: WatchSnapshot)
        fun tile(context: Context)
        fun complication(context: Context)

        object Android : Targets {
            override fun notice(context: Context, snapshot: WatchSnapshot) = ReadAloudLiveUpdateNotifier.update(context, snapshot)

            override fun tile(context: Context) =
                TileService.getUpdater(context.applicationContext).requestUpdate(FutachaTileService::class.java)

            override fun complication(context: Context) = ComplicationDataSourceUpdateRequester.create(
                context.applicationContext,
                ComponentName(context.applicationContext, UnreadComplicationService::class.java)
            ).requestUpdateAll()
        }
    }

    /** One target's generations: what was asked for and what the system took. */
    private class Generations {
        var asked = 0L
        var delivered = 0L
        val owed get() = asked > delivered
    }

    private val lock = Any()
    private val tile = Generations()
    private val complication = Generations()
    private var lastRequestElapsed = Long.MIN_VALUE
    private var retryScheduled = false
    private var failuresInARow = 0

    /**
     * A saved [snapshot] is to be shown. [unreadMayChange] false (only the reading changed) does not ask the
     * complication, which shows the count alone. Never throws: each target's failure is logged and tried again.
     */
    fun shown(context: Context, snapshot: WatchSnapshot, unreadMayChange: Boolean = true) {
        try {
            targets.notice(context.applicationContext, snapshot)
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // a display, never the save's result
            WearLog.failure(TAG, "Updating the read-aloud notice", failure)
        }
        synchronized(lock) {
            tile.asked += 1
            if (unreadMayChange) complication.asked += 1
            failuresInARow = 0
        }
        deliver(context.applicationContext)
    }

    /** Asks the tile (and the complication when owed) now, or once the interval has passed. */
    private fun deliver(context: Context) {
        val now = elapsedMillis()
        val (tileAsked, complicationAsked) = synchronized(lock) {
            if (!tile.owed && !complication.owed) return
            val since = now - lastRequestElapsed
            if (lastRequestElapsed != Long.MIN_VALUE && since in 0 until minIntervalMillis) {
                scheduleRetry(context, minIntervalMillis - since)
                return
            }
            lastRequestElapsed = now
            tile.asked.takeIf { tile.owed } to complication.asked.takeIf { complication.owed }
        }
        // The system's calls run outside the lock (CLAUDE.md: no outside call under a lock).
        val tileDone = tileAsked == null || attempt("Requesting a tile update") { targets.tile(context) }
        val complicationDone = complicationAsked == null || attempt("Requesting a complication update") { targets.complication(context) }
        synchronized(lock) {
            if (tileDone && tileAsked != null) tile.delivered = maxOf(tile.delivered, tileAsked)
            if (complicationDone && complicationAsked != null) complication.delivered = maxOf(complication.delivered, complicationAsked)
            if (tileDone && complicationDone) failuresInARow = 0 else failuresInARow += 1
            if (tile.owed || complication.owed) {
                if (failuresInARow <= MAX_RETRIES) scheduleRetry(context, minIntervalMillis)
                else WearLog.w(TAG, "Display updates failed $MAX_RETRIES times in a row; waiting for the next save")
            }
        }
    }

    /** One pending retry at a time; called holding [lock]. */
    private fun scheduleRetry(context: Context, waitMillis: Long) {
        if (retryScheduled) return
        retryScheduled = true
        scope.launch {
            delay(waitMillis)
            synchronized(lock) { retryScheduled = false }
            deliver(context)
        }
    }

    private inline fun attempt(what: String, call: () -> Unit): Boolean = try {
        call()
        true
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // a display: logged and tried again
        WearLog.failure(TAG, what, failure)
        false
    }

    /** Tests: the generations of each target as (asked, delivered). */
    internal fun generationsForTest(): Map<String, Pair<Long, Long>> = synchronized(lock) {
        mapOf("tile" to (tile.asked to tile.delivered), "complication" to (complication.asked to complication.delivered))
    }

    private companion object {
        const val TAG = "WatchDisplays"
        const val MAX_RETRIES = 5
    }
}
