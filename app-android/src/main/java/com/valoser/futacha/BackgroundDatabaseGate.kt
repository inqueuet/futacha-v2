package com.valoser.futacha

import android.content.Context
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.util.Logger

/**
 * 12-S1 (design part 2, 1-4, "止まる画面の間の裏の入り口"): the background entry points - the WorkManager workers
 * (history refresh, storage maintenance, archive reports), the watch's requests and AppFunctions - wait for the
 * compatibility database's opening before they touch any store. When it stopped (the stop screen), failed this time,
 * or is still opening after the wait, they do nothing and finish quietly: a worker with Result.success() (the next
 * scheduled run tries again), the watch and AppFunctions with "unavailable". Nothing is thrown.
 * [CompatDatabases.awaitOpen] does the waiting (its stop, failure and timeout cases are tested in shared).
 */
internal object BackgroundDatabaseGate {
    /** The watch's listener callbacks run on a thread the platform waits for: they wait this long, not a minute. */
    const val WATCH_WAIT_MILLIS = 5_000L

    suspend fun isOpen(context: Context, timeoutMillis: Long = CompatDatabases.BACKGROUND_WAIT_MILLIS): Boolean {
        val app = context.applicationContext
        val open = CompatDatabases.awaitOpen(app, timeoutMillis = timeoutMillis)
        if (!open) Logger.w(TAG, "The compatibility database is not open (${CompatDatabases.status(app).value}); skipping this run")
        return open
    }

    /** [block] once the database is open; [quiet] without running it when it is not. */
    suspend fun <T> runWhenOpen(
        context: Context,
        quiet: T,
        timeoutMillis: Long = CompatDatabases.BACKGROUND_WAIT_MILLIS,
        block: suspend () -> T,
    ): T = runWhenOpen(isOpen = { isOpen(context, timeoutMillis) }, quiet = quiet, block = block)

    /**
     * The decision itself: [block] only when [isOpen] says so, otherwise [quiet]; never throws for a closed gate. A
     * cancellation is not a closed gate: it goes on to the caller (Gemini 12-07 whole-code audit; a stopped worker
     * returned Result.success() into its cancelled future).
     */
    suspend fun <T> runWhenOpen(isOpen: suspend () -> Boolean, quiet: T, block: suspend () -> T): T =
        if (com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { isOpen() }.getOrDefault(false)) block() else quiet

    private const val TAG = "BackgroundDatabaseGate"
}
