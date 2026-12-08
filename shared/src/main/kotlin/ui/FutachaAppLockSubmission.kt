package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.state.isLegacyAppLockPasswordHash
import com.valoser.futacha.shared.state.verifyAppLockPassword
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface AppLockSubmitOutcome {
    /** A check is already running; this press is not counted. */
    data object Ignored : AppLockSubmitOutcome
    data object LockedOut : AppLockSubmitOutcome
    data object Unlocked : AppLockSubmitOutcome
    data class Failed(val startedLockout: Boolean) : AppLockSubmitOutcome
}

/**
 * Runs one password check off the main thread (PBKDF2 takes ~200 ms). A second press while a
 * check runs is ignored, so it counts once against [AppLockAttemptTracker].
 */
internal class AppLockPasswordSubmitter(
    private val verify: suspend (password: String, storedHash: String) -> Boolean = { password, storedHash ->
        withContext(Dispatchers.Default) { verifyAppLockPassword(password, storedHash) }
    },
    /** Called after a `sha256-v1` hash unlocked; its failure does not fail the unlock. */
    private val migrateLegacyHash: suspend (password: String, verifiedHash: String) -> Unit = { _, _ -> }
) {
    var isChecking: Boolean = false
        private set

    suspend fun submit(input: String, storedHash: String, tracker: AppLockAttemptTracker): AppLockSubmitOutcome {
        if (isChecking) return AppLockSubmitOutcome.Ignored
        if (tracker.isLockedOut()) return AppLockSubmitOutcome.LockedOut
        isChecking = true
        val verified = try {
            verify(input, storedHash).also { ok ->
                if (ok && isLegacyAppLockPasswordHash(storedHash)) {
                    try {
                        migrateLegacyHash(input, storedHash)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The old hash stays; the next unlock tries again.
                    }
                }
            }
        } finally {
            isChecking = false
        }
        return if (verified) {
            tracker.recordSuccess()
            AppLockSubmitOutcome.Unlocked
        } else {
            AppLockSubmitOutcome.Failed(startedLockout = tracker.recordFailure())
        }
    }
}
