@file:MustUseReturnValues

package com.valoser.futacha.compat

import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ModeSwitchPhase
import com.valoser.futacha.shared.mode.recoverInterruptedModeSwitch
import com.valoser.futacha.shared.mode.ModeSwitchRollback
import com.valoser.futacha.shared.mode.rollBackFailedModeSwitch
import com.valoser.futacha.shared.model.AppIconVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

class AndroidModeSwitchCoordinator(
    private val profileStore: AndroidExperienceProfileStore,
    private val aliasReconciler: AndroidLauncherAliasReconciler,
    // A failure here rolls back as one at the alias step does. Since H-09 a switch from the screen never reaches the
    // alias step, so the instrumented test of the rollback (ModeSwitchFailureAppLockInstrumentedTest) fails here.
    private val afterProfilePersisted: suspend () -> Unit = {},
) {
    private val mutex = Mutex()

    /**
     * [reconcileAliases] false (Gemini 12-07 H-09): the launcher aliases are left as they are. A switch made from the
     * visible MainActivity relies on its held icon change (AppIconManager, applied once the app is hidden): changing an
     * alias here closed the task or sent the relaunch through the application, which API 35+ blocks from the background.
     */
    suspend fun switchTo(
        target: ExperienceProfile,
        preferredFutachaIcon: AppIconVariant,
        reconcileAliases: Boolean = true,
        quiesceOldProfile: suspend () -> Unit = {}
    ): Result<Long> = try {
        Result.success(mutex.withLock {
            // Application recovery runs asynchronously. A user action can otherwise reach this
            // coordinator first and overwrite the durable journal left by the previous process.
            // Always finish that generation before deciding whether the new request is a no-op.
            // A failure here rolled nothing back, so it is reported as such (M4-1).
            if (withContext(Dispatchers.IO) { profileStore.readJournal() } != null) {
                recoverInterruptedModeSwitch { recoverIncompleteSwitchLocked(reconcileAliases) }
            }
            val current = withContext(Dispatchers.IO) { profileStore.readActiveProfile() }
            if (current == target) {
                return@withLock withContext(Dispatchers.IO) { profileStore.readGeneration() }
            }
            // Every mode shares the one app icon setting (ふたばー風 and, since its settings gained the choice,
            // としあき(仮) as well), so the choice made in the mode being left must be kept whichever it is.
            withContext(Dispatchers.IO) {
                profileStore.savePreferredFutachaIcon(preferredFutachaIcon)
            }
            // The generation the switch began, once known: the rollback starts past it.
            var begun: Long? = null
            try {
                var journal = withContext(Dispatchers.IO) {
                    profileStore.beginSwitchWithCommitBarrier(current, target)
                }
                begun = journal.generation
                quiesceOldProfile()
                journal = withContext(Dispatchers.IO) {
                    profileStore.advanceSwitch(journal, ModeSwitchPhase.OLD_PROFILE_QUIESCED)
                }
                journal = withContext(Dispatchers.IO) {
                    profileStore.persistRequestedProfileWithCommitBarrier(journal)
                }
                if (reconcileAliases) {
                    withContext(Dispatchers.IO) {
                        aliasReconciler.reconcile(target, profileStore.readPreferredFutachaIcon())
                    }
                }
                afterProfilePersisted()
                journal = withContext(Dispatchers.IO) {
                    profileStore.advanceSwitch(journal, ModeSwitchPhase.LAUNCHER_ALIAS_UPDATED)
                }
                withContext(Dispatchers.IO) {
                    profileStore.completeSwitch(journal.copy(phase = ModeSwitchPhase.ROOT_REBUILT))
                }
                journal.generation
            } catch (failure: Throwable) {
                // Includes cancellation: an abandoned journal blocks every commit
                // gate for the rest of the process.
                cleanUpAfter(failure) { rollBackFailedSwitchLocked(current, target, begun, failure, reconcileAliases) }
                throw failure
            }
        })
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        Result.failure(error)
    }

    suspend fun recoverIfNeeded(): Result<ExperienceProfile> = try {
        Result.success(mutex.withLock {
            recoverIncompleteSwitchLocked()
        })
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        Result.failure(error)
    }

    // Gemini 12-07 r2 R2-M08: a switch that left the aliases (H-09) leaves them in its rollback and recovery too.
    /**
     * Undoes a failed switch to [target] back to [origin]. Only a rollback that wrote [origin] back says so; one left
     * pending is recorded on [failure] as suppressed, which the screen reads as "restart the app"
     * ([com.valoser.futacha.shared.mode.modeSwitchFailureMessage]).
     */
    private suspend fun rollBackFailedSwitchLocked(
        origin: ExperienceProfile,
        target: ExperienceProfile,
        begunGeneration: Long?,
        failure: Throwable,
        reconcileAliases: Boolean = true,
    ) {
        val outcome = withContext(NonCancellable + Dispatchers.IO) {
            rollBackFailedModeSwitch(rollbackStore, origin, target, begunGeneration) {
                if (reconcileAliases) aliasReconciler.reconcile(origin, profileStore.readPreferredFutachaIcon())
            }
        }
        when (outcome) {
            is ModeSwitchRollback.RolledBack -> Unit
            // The journal stays; the next launch recovers it before showing UI.
            is ModeSwitchRollback.Pending -> failure.addSuppressed(outcome.cause)
        }
    }

    private val rollbackStore = profileStore.asRollbackStore()

    private suspend fun recoverIncompleteSwitchLocked(reconcileAliases: Boolean = true): ExperienceProfile {
        var journal = withContext(Dispatchers.IO) { profileStore.readJournal() }
        if (journal == null) {
            // A completed switch already selected the launcher alias. Do not
            // force it again on every process start: launchers and users can
            // retain a subsequently selected icon without it reverting to the
            // compatibility head icon after force-stop/relaunch.
            return withContext(Dispatchers.IO) { profileStore.readActiveProfile() }
        }
        val target = requireNotNull(journal).to
        if (requireNotNull(journal).phase < ModeSwitchPhase.PROFILE_PERSISTED) {
            journal = withContext(Dispatchers.IO) {
                profileStore.persistRequestedProfileWithCommitBarrier(journal)
            }
        }
        if (reconcileAliases) {
            withContext(Dispatchers.IO) {
                aliasReconciler.reconcile(target, profileStore.readPreferredFutachaIcon())
            }
        }
        withContext(Dispatchers.IO) {
            profileStore.completeSwitch(requireNotNull(journal).copy(phase = ModeSwitchPhase.ROOT_REBUILT))
        }
        return target
    }
}
