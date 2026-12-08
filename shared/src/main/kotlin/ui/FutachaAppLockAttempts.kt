package com.valoser.futacha.shared.ui

import kotlin.time.TimeSource

/** Wrong-password counter and cool-down of the start lock, as it can be persisted. */
internal data class AppLockAttemptState(
    val failedAttempts: Int = 0,
    /**
     * Cool-down still to wait, in milliseconds; 0 when none. Stored as a remaining duration, not
     * as a wall-clock deadline, so neither setting the clock back (to stretch the wait) nor
     * forward (to skip it) changes it.
     */
    val lockoutRemainingMillis: Long = 0L
) {
    val isEmpty: Boolean get() = failedAttempts == 0 && lockoutRemainingMillis == 0L
}

/** Every this many wrong passwords in a row start a cool-down. */
internal const val APP_LOCK_MAX_FAILURES_BEFORE_WAIT = 5
/** The first cool-down (after 5 wrong passwords). */
internal const val APP_LOCK_FAILURE_WAIT_MILLIS = 15_000L
/** The cool-down after 20 or more wrong passwords in a row, and the most a stored wait can ask for. */
internal const val APP_LOCK_LONGEST_WAIT_MILLIS = 15L * 60L * 1_000L
/** The counter is kept up to here; past it, it steps back by one cycle, so a wait still comes every 5. */
internal const val APP_LOCK_MAX_COUNTED_FAILURES = 10_000

/**
 * The cool-down started by the [failures]th wrong password in a row (audit 2026-12-08 S15-02):
 * 15 s at 5, 1 min at 10, 5 min at 15, then 15 min at every further 5; 0 between them.
 */
internal fun appLockWaitMillisAfter(failures: Int): Long {
    if (failures <= 0 || failures % APP_LOCK_MAX_FAILURES_BEFORE_WAIT != 0) return 0L
    return when (failures / APP_LOCK_MAX_FAILURES_BEFORE_WAIT) {
        1 -> APP_LOCK_FAILURE_WAIT_MILLIS
        2 -> 60_000L
        3 -> 5L * 60L * 1_000L
        else -> APP_LOCK_LONGEST_WAIT_MILLIS
    }
}

/**
 * Tracks failed unlock attempts for the whole process, not for one screen instance. The previous
 * per-screen `rememberSaveable` state was lost when the app was force-stopped, and its cool-down
 * ran on the wall clock, so moving the clock back skipped the wait. The cool-down here counts
 * monotonic time only; a persisted [AppLockAttemptState] carries the remaining wait as a
 * duration (clamped, so a stored value cannot lock the app for longer than the longest wait).
 * The counter runs on until a correct password, so the waits grow (audit 2026-12-08 S15-02).
 */
internal class AppLockAttemptTracker(
    private val monotonicNowMillis: () -> Long = defaultMonotonicNowMillis
) {
    var failedAttempts: Int = 0
        private set
    private var lockoutEndMonotonicMillis: Long? = null
    private var restored = false

    fun remainingMillis(): Long {
        val end = lockoutEndMonotonicMillis ?: return 0L
        val remaining = end - monotonicNowMillis()
        if (remaining <= 0L) {
            lockoutEndMonotonicMillis = null
            return 0L
        }
        return remaining.coerceAtMost(APP_LOCK_LONGEST_WAIT_MILLIS)
    }

    fun isLockedOut(): Boolean = remainingMillis() > 0L

    /** Records a wrong password. Returns true when it started a cool-down. */
    fun recordFailure(): Boolean {
        failedAttempts += 1
        if (failedAttempts > APP_LOCK_MAX_COUNTED_FAILURES) {
            failedAttempts = APP_LOCK_MAX_COUNTED_FAILURES - APP_LOCK_MAX_FAILURES_BEFORE_WAIT + 1
        }
        val wait = appLockWaitMillisAfter(failedAttempts)
        if (wait > 0L) {
            lockoutEndMonotonicMillis = monotonicNowMillis() + wait
            return true
        }
        return false
    }

    fun recordSuccess() {
        failedAttempts = 0
        lockoutEndMonotonicMillis = null
    }

    /**
     * Adopts a persisted state once per process, and only while nothing was recorded yet: a
     * fresh process after a force-stop picks the counter and the remaining wait back up.
     */
    fun restoreOnce(state: AppLockAttemptState) {
        if (restored) return
        restored = true
        if (failedAttempts != 0 || lockoutEndMonotonicMillis != null) return
        failedAttempts = state.failedAttempts.coerceIn(0, APP_LOCK_MAX_COUNTED_FAILURES)
        val remaining = state.lockoutRemainingMillis.coerceIn(0L, APP_LOCK_LONGEST_WAIT_MILLIS)
        if (remaining > 0L) {
            lockoutEndMonotonicMillis = monotonicNowMillis() + remaining
        }
    }

    fun snapshot(): AppLockAttemptState {
        return AppLockAttemptState(
            failedAttempts = failedAttempts,
            lockoutRemainingMillis = remainingMillis()
        )
    }

    companion object {
        /** Shared by every lock screen of this process. */
        val Process = AppLockAttemptTracker()
    }
}

private val monotonicOrigin = TimeSource.Monotonic.markNow()
private val defaultMonotonicNowMillis: () -> Long = { monotonicOrigin.elapsedNow().inWholeMilliseconds }
