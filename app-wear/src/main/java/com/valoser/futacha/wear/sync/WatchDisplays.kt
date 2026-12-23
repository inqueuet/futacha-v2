package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.util.launchAlwaysCleaning
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.asAllowedNow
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
 *
 * Every target shows what the store has published at the moment it is shown ([shownNow]), never a value a caller
 * hands over: a save that published a history the phone's lock hid passed the history from before the hiding, and the
 * notice kept its title (the tile and the complication read the store themselves). A post that ends after a newer
 * request was asked meanwhile is posted again at once with what shows then.
 *
 * The reading notice is a target of its own with its generations, posted at once: one the system refuses stays owed and
 * is posted again with the retries. When the snapshot shows no titles (the phone's lock)
 * and the post is refused, the notice is removed instead, also tried again, since the notice shown may still carry the
 * title (before, the notice was posted once outside the retries, and a refused post or removal was only logged: the old
 * title stayed until the next snapshot or the notice's 10-minute timeout).
 */
internal class WatchDisplays(
    private val scope: CoroutineScope,
    /** What the store shows now (published, with the phone's lock applied). */
    private val shownNow: () -> WatchSnapshot?,
    private val elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
    private val minIntervalMillis: Long = 60_000L,
    private val targets: Targets = Targets.Android,
) {
    /** The calls to the system, one per target (a test's fakes in place of the system). */
    interface Targets {
        /** Shows [snapshot]'s reading in the notice, or removes the notice when none goes on: whether the system took it. */
        fun notice(context: Context, snapshot: WatchSnapshot?): NoticeAnswer
        /** Removes the notice: whether the system took it. */
        fun removeNotice(context: Context): NoticeAnswer
        fun tile(context: Context)
        fun complication(context: Context)

        object Android : Targets {
            override fun notice(context: Context, snapshot: WatchSnapshot?) = ReadAloudLiveUpdateNotifier.update(context, snapshot)

            override fun removeNotice(context: Context) = ReadAloudLiveUpdateNotifier.cancel(context)

            override fun tile(context: Context) =
                TileService.getUpdater(context.applicationContext).requestUpdate(FutachaTileService::class.java)

            override fun complication(context: Context) = ComplicationDataSourceUpdateRequester.create(
                context.applicationContext,
                ComponentName(context.applicationContext, UnreadComplicationService::class.java)
            ).requestUpdateAll()
        }
    }

    /**
     * How soon the tile and the complication are asked. Given by every caller (no default): titles hidden under the
     * phone's lock waited for the spacing like any update, and a process frozen meanwhile kept them shown.
     */
    enum class Urgency {
        /** At most once per interval: the system drops more. */
        Spaced,

        /** Now, whatever the interval: what was shown must stop showing (titles under the phone's lock). */
        AtOnce,
    }

    /** What the system answered a post or removal of the reading notice. */
    enum class NoticeAnswer { Taken, Refused }

    /** One target's generations: what was asked for and what the system took. */
    private class Generations {
        var asked = 0L
        var delivered = 0L
        val owed get() = asked > delivered
    }

    private val lock = Any()
    private val notice = Generations()
    private val tile = Generations()
    private val complication = Generations()
    private var lastRequestElapsed = Long.MIN_VALUE
    private var retryScheduled = false
    private var failuresInARow = 0

    /**
     * What the store published is to be shown ([shownNow]). [unreadMayChange] false (only the reading changed) does not
     * ask the complication, which shows the count alone. Never throws: each target's failure is logged and tried again.
     */
    fun shown(context: Context, urgency: Urgency, unreadMayChange: Boolean = true) {
        synchronized(lock) {
            notice.asked += 1
            tile.asked += 1
            if (unreadMayChange) complication.asked += 1
            failuresInARow = 0
        }
        deliver(context.applicationContext, urgency)
    }

    /** Posts the notice when owed, and asks the tile (and the complication when owed) now, or once the interval has passed. */
    private fun deliver(context: Context, urgency: Urgency) {
        val noticeDone = deliverNotice(context)
        val now = elapsedMillis()
        val (tileAsked, complicationAsked) = synchronized(lock) {
            if (!tile.owed && !complication.owed) {
                if (!noticeDone) failuresInARow += 1
                scheduleIfOwed(context)
                return
            }
            val since = now - lastRequestElapsed
            if (urgency == Urgency.Spaced && lastRequestElapsed != Long.MIN_VALUE && since in 0 until minIntervalMillis) {
                if (!noticeDone) failuresInARow += 1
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
            if (tileDone && complicationDone && noticeDone) failuresInARow = 0 else failuresInARow += 1
            scheduleIfOwed(context)
        }
    }

    /** What is still owed is tried again after the spacing, at most [MAX_RETRIES] failures in a row. Called holding [lock]. */
    private fun scheduleIfOwed(context: Context) {
        if (!notice.owed && !tile.owed && !complication.owed) return
        if (failuresInARow <= MAX_RETRIES) scheduleRetry(context, minIntervalMillis)
        else WearLog.w(TAG, "Display updates failed $MAX_RETRIES times in a row; waiting for the next save")
    }

    /**
     * Posts what shows now to the notice when owed; true when nothing is owed after. Refused while it shows no titles (the
     * phone's lock): the notice is removed instead, as the one shown may carry the title; the post stays owed either way.
     * A post taken while a newer request was asked is posted again at once (a few rounds, then the retries), so the last
     * post is of what shows last. Outside [lock] (CLAUDE.md: no outside call under a lock).
     */
    private fun deliverNotice(context: Context): Boolean {
        repeat(NOTICE_ROUNDS) {
            val asked = synchronized(lock) {
                if (!notice.owed) return true
                notice.asked
            }
            val snapshot = shownNow()
            val taken = noticeAttempt("Updating the read-aloud notice") { targets.notice(context, snapshot) }
            if (!taken && snapshot != null && snapshot.showsNoTitlesUnderTheLock()) {
                // Whether the removal was taken changes nothing here: the post stays owed, and the next try removes it again.
                val _ = noticeAttempt("Removing the read-aloud notice under the lock") { targets.removeNotice(context) }
            }
            if (!taken) return false
            // The last post taken is what shows: one that ends after a newer request leaves that request owed, and the next
            // round posts what shows then.
            synchronized(lock) { notice.delivered = asked }
        }
        return synchronized(lock) { !notice.owed }
    }

    /** Something to hide in it, and nothing of it readable: the phone's lock hid it. */
    private fun WatchSnapshot.showsNoTitlesUnderTheLock(): Boolean =
        (threads.isNotEmpty() || watchList != null) && asAllowedNow(titlesHiddenNow = true) == this

    private inline fun noticeAttempt(what: String, call: () -> NoticeAnswer): Boolean = try {
        when (call()) {
            NoticeAnswer.Taken -> true
            NoticeAnswer.Refused -> false
        }
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // a display: logged and tried again
        WearLog.failure(TAG, what, failure)
        false
    }

    /** One pending retry at a time; called holding [lock]. */
    private fun scheduleRetry(context: Context, waitMillis: Long) {
        if (retryScheduled) return
        retryScheduled = true
        // The mark goes however the wait ends: a cancel during the wait, or before it started, left it set, and no retry
        // was ever scheduled again.
        scope.launchAlwaysCleaning(cleanUp = { synchronized(lock) { retryScheduled = false } }) {
            delay(waitMillis)
            synchronized(lock) { retryScheduled = false }
            deliver(context, Urgency.Spaced)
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
        mapOf(
            "notice" to (notice.asked to notice.delivered),
            "tile" to (tile.asked to tile.delivered),
            "complication" to (complication.asked to complication.delivered),
        )
    }

    internal companion object {
        private const val TAG = "WatchDisplays"
        private const val MAX_RETRIES = 5
        private const val NOTICE_ROUNDS = 3

        /** [Urgency.AtOnce] when [next] shows no titles where [previous] showed some (the phone's lock), else spaced. */
        fun urgencyOf(previous: WatchSnapshot?, next: WatchSnapshot): Urgency =
            if (previous != null && next.asAllowedNow(titlesHiddenNow = true) == next &&
                previous.asAllowedNow(titlesHiddenNow = true) != previous
            ) Urgency.AtOnce else Urgency.Spaced
    }
}
