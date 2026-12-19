package com.valoser.futacha.shared.mode

import com.valoser.futacha.shared.util.Logger
import kotlin.coroutines.cancellation.CancellationException
/** The durable journal operations a mode-switch coordinator uses to undo a failed switch. */
interface ModeSwitchRollbackStore {
    suspend fun readJournal(): ModeSwitchJournal?
    suspend fun readGeneration(): Long
    suspend fun writeJournal(journal: ModeSwitchJournal)
    suspend fun persistProfile(journal: ModeSwitchJournal)
    suspend fun clearJournal(journal: ModeSwitchJournal)
}

/** How a rollback ended: [RolledBack] to the origin with a new generation, or [Pending] (the next start finishes it). */
sealed interface ModeSwitchRollback {
    data class RolledBack(val generation: Long) : ModeSwitchRollback

    /** A step failed ([cause]): the rollback's journal is left (or may be), and the next launch completes it. */
    data class Pending(val cause: Throwable) : ModeSwitchRollback
}

/**
 * Returns the app to [origin] after a switch failed in this process (M-2).
 *
 * A journal left behind made every commit gate refuse work for the rest of the
 * process (picker results, settings, workers) and was silently completed on the
 * next launch. The rollback is itself journaled (towards [origin]), so a crash
 * while undoing still converges on the profile the user was told they are in.
 * [origin] gets a new generation: work quiesced or captured for the abandoned
 * switch is invalidated, and the schedulers keyed on the generation restart.
 *
 * It always writes [origin] back, never deciding from what the store reads: after a write that did not reach the disk,
 * Android's memory may show the journal gone (or the profile changed) while the disk holds the switch. A rollback that
 * read "no journal" did nothing, and the person was told they stayed in [origin] while the disk held the new mode.
 * What it reads only raises the new generation past every one begun (a generation too high is always safe): the
 * generation stored, and the journal's (a caller cancelled while its first write went on never learnt the generation
 * that write began, and the store's reads come after that write).
 * [failedTarget] is the mode the switch was going to; [failedGeneration] the generation it began, when it got that far. Only [ModeSwitchRollback.RolledBack]
 * says the app is back in [origin]; never thrown (but a cancellation, which the caller does not make: it runs it
 * NonCancellable).
 */
suspend fun rollBackFailedModeSwitch(
    store: ModeSwitchRollbackStore,
    origin: ExperienceProfile,
    failedTarget: ExperienceProfile,
    failedGeneration: Long?,
    reconcileOrigin: suspend () -> Unit
): ModeSwitchRollback = try {
    val rollback = ModeSwitchJournal(
        from = failedTarget,
        to = origin,
        phase = ModeSwitchPhase.OLD_PROFILE_QUIESCED,
        generation = nextExperienceProfileGeneration(
            maxOf(failedGeneration ?: 0L, store.readGeneration(), store.readJournal()?.generation ?: 0L)
        )
    )
    store.writeJournal(rollback)
    store.persistProfile(rollback)
    try {
        reconcileOrigin()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        // The launcher icon is not the profile. Keeping the journal over an icon
        // failure would block every commit again; the next switch reconciles it.
        Logger.w("ModeSwitchRollback", "Icon reconcile failed during rollback: ${failure.message}")
    }
    store.clearJournal(rollback.copy(phase = ModeSwitchPhase.ROOT_REBUILT))
    ModeSwitchRollback.RolledBack(rollback.generation)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Throwable) {
    ModeSwitchRollback.Pending(failure)
}

/**
 * Body of the dialog shown after a failed mode switch (M-2). The coordinator
 * rolled the switch back unless the rollback failed too, which it records as a
 * suppressed exception.
 */
fun modeSwitchFailureMessage(error: Throwable, rolledBack: Boolean = error.suppressedExceptions.isEmpty()): String {
    val reason = error.message?.takeIf(String::isNotBlank)?.let { "\n\n$it" }.orEmpty()
    return if (rolledBack) {
        "現在のモードのまま使用できます。もう一度お試しください。$reason"
    } else {
        "アプリを再起動してください。$reason"
    }
}
