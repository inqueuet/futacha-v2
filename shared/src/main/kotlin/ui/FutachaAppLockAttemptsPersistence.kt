package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.classic.ClassicStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

/**
 * Preference holding the start lock's wrong-password counter and remaining cool-down, so that a
 * force-stop does not reset them. Shared by every mode (they all pass the same
 * [ClassicStore] to `FutachaApp`) and left out of settings backups.
 */
internal const val APP_LOCK_ATTEMPTS_PREFERENCE_KEY = "compat.appLock.attempts"

/** `"failedAttempts,remainingWaitMillis"`, or null for the empty state (the key is then removed). */
internal fun encodeAppLockAttemptState(state: AppLockAttemptState): String? {
    val attempts = state.failedAttempts.coerceIn(0, APP_LOCK_MAX_COUNTED_FAILURES)
    val remaining = state.lockoutRemainingMillis.coerceIn(0L, APP_LOCK_LONGEST_WAIT_MILLIS)
    if (attempts == 0 && remaining == 0L) return null
    return "$attempts,$remaining"
}

/** Out-of-range values are clamped; anything unreadable is the empty state. */
internal fun decodeAppLockAttemptState(raw: String?): AppLockAttemptState {
    val parts = raw?.trim()?.split(',') ?: return AppLockAttemptState()
    if (parts.size != 2) return AppLockAttemptState()
    val attempts = parts[0].trim().toIntOrNull() ?: return AppLockAttemptState()
    val remaining = parts[1].trim().toLongOrNull() ?: return AppLockAttemptState()
    return AppLockAttemptState(
        failedAttempts = attempts.coerceIn(0, APP_LOCK_MAX_COUNTED_FAILURES),
        lockoutRemainingMillis = remaining.coerceIn(0L, APP_LOCK_LONGEST_WAIT_MILLIS)
    )
}

/**
 * Reads and writes the persisted attempt state through [read] / [write] (a null write removes the
 * key). A write that would leave the stored value unchanged is skipped.
 */
internal class AppLockAttemptsStorage(
    private val read: suspend () -> String?,
    @com.valoser.futacha.shared.util.OutlivesTheScreen private val write: suspend (String?) -> Unit
) {
    private val mutex = Mutex()
    /** What is stored, as last read or written; null when nothing is. */
    private var stored: String? = null
    /** The stored value could not be read, so the next save writes whatever it has (never skipped as unchanged). */
    private var storedUnknown = false

    /**
     * The persisted state. A store that cannot be read is not taken for a first start (audit 37): a cool-down that
     * may be stored there goes on, as one whole wait, instead of being dropped with the counter.
     */
    suspend fun load(): AppLockAttemptState = mutex.withLock {
        val raw = try {
            read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            storedUnknown = true
            stored = null
            return@withLock AppLockAttemptState(lockoutRemainingMillis = APP_LOCK_FAILURE_WAIT_MILLIS)
        }?.takeIf { it.isNotBlank() }
        storedUnknown = false
        stored = raw
        decodeAppLockAttemptState(raw)
    }

    /** Returns true when something was written. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun save(state: AppLockAttemptState): Boolean = mutex.withLock {
        val encoded = encodeAppLockAttemptState(state)
        if (!storedUnknown && encoded == stored) return@withLock false
        try {
            write(encoded)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock false
        }
        stored = encoded
        storedUnknown = false
        true
    }
}

internal fun createAppLockAttemptsStorage(store: ClassicStore): AppLockAttemptsStorage =
    AppLockAttemptsStorage(
        read = {
            store.isLoaded.first { it }
            store.loadPreference(APP_LOCK_ATTEMPTS_PREFERENCE_KEY)
        },
        write = { encoded ->
            store.savePreferences(mapOf(APP_LOCK_ATTEMPTS_PREFERENCE_KEY to encoded))
        }
    )
