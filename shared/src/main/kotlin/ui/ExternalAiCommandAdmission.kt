package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.first
import kotlin.coroutines.cancellation.CancellationException

/** Whether the app was shown unlocked, and how many times that changed before (each lock and each unlock counts). */
data class AppLockView(val unlocked: Boolean, val change: Long)

/**
 * Whether the app is shown unlocked now, process-wide: written by the app's lock holder at each change
 * ([FutachaAppLockHolder], on the main thread), read by callers outside the screens (another app's request). False until
 * the screens said otherwise, so a process started by such a request counts as locked.
 */
object AppShownUnlocked {
    private val state = kotlinx.coroutines.flow.MutableStateFlow(AppLockView(unlocked = false, change = 0))

    /** Each change as it comes (work from another app waits here for the unlock, see [awaitShownUnlocked]). */
    val views: kotlinx.coroutines.flow.StateFlow<AppLockView> = state

    val view: AppLockView get() = state.value

    val value: Boolean get() = view.unlocked

    /** The screens are shown unlocked ([unlocked]) or not; a change counts once. */
    @Synchronized
    internal fun report(unlocked: Boolean) {
        val now = state.value
        if (now.unlocked != unlocked) state.value = AppLockView(unlocked, now.change + 1)
    }

    /** Returns once the app is shown unlocked (at once when it is); suspends while the lock screen is shown. */
    suspend fun awaitShownUnlocked() {
        val _ = views.first { it.unlocked }
    }

    /** For tests: back to the start. */
    @Synchronized
    internal fun resetForTest() {
        state.value = AppLockView(unlocked = false, change = 0)
    }
}

/**
 * How the lock looked when a command from another app arrived: taken first, before any wait (the database opening, the
 * activity starting), and checked again where the command is queued. A command that arrived while the app was locked
 * is refused even when the app was unlocked meanwhile: the person unlocked it for something else.
 */
class ExternalAiArrival private constructor(internal val lock: AppLockView) {
    companion object {
        fun now(): ExternalAiArrival = ExternalAiArrival(AppShownUnlocked.view)
    }
}

/** What became of a command from another app at the queue. */
sealed interface ExternalAiQueueing {
    data object Queued : ExternalAiQueueing

    data class Refused(val reason: ExternalAiCommandRefusal) : ExternalAiQueueing

    /** The queue is full. */
    data object Busy : ExternalAiQueueing
}

/**
 * Queues [command] from another app, or refuses it: the lock and the AI setting are checked against [arrival] and
 * queued in one step on [lockThread] (the main thread, where the lock changes), so a lock set between the check and
 * the queue cannot let it in, nor an unlock after a locked arrival. Refused when the lock is set and the app is not shown
 * unlocked now, or was not when it arrived, or was locked or unlocked in between; refused when AI commands are off. A
 * setting that cannot be read counts as the safe side (locked, off).
 */
suspend fun queueExternalAiCommand(
    command: FutachaAiCommand,
    arrival: ExternalAiArrival,
    readLockSet: suspend () -> Boolean,
    readAiCommandsOn: suspend () -> Boolean,
    lockThread: kotlin.coroutines.CoroutineContext,
    enqueue: (FutachaAiCommand) -> Boolean,
): ExternalAiQueueing {
    val lockSet = readLockSet()
    val aiOn = readAiCommandsOn()
    return kotlinx.coroutines.withContext(lockThread) {
        val now = AppShownUnlocked.view
        val lockChanged = now.change != arrival.lock.change || !arrival.lock.unlocked
        val refusal = externalAiCommandRefusal(lockSet, now.unlocked && !lockChanged, aiOn, command)
        when {
            refusal != null -> ExternalAiQueueing.Refused(refusal)
            enqueue(command) -> ExternalAiQueueing.Queued
            else -> ExternalAiQueueing.Busy
        }
    }
}

/** Whether the app lock is set, as [store] says; unreadable counts as set. */
suspend fun externalAiLockSet(store: AppStateStore): Boolean = try {
    store.appLockPasswordHash.first() != null
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
    Logger.e("ExternalAiCommand", "The app lock setting could not be read; the command is refused", failure)
    true
}

/** Whether AI commands are on, as [store] says; unreadable counts as off. */
suspend fun externalAiCommandsOn(store: AppStateStore): Boolean = readPersistedAiCommandEnabled(store, fallback = false)

/** Why a command from another app (an assistant through App Functions) is refused before it is queued. */
enum class ExternalAiCommandRefusal {
    /** The app lock is set and the app is not shown unlocked: nothing is queued to run after the next unlock. */
    Locked,

    /** AI app commands are off in the settings, and the command is not one allowed then. */
    AiCommandsOff,
}

/**
 * The refusal for [command] from another app, or null when it may be queued. Refused while the app lock is set and the
 * app is not shown unlocked ([AppShownUnlocked]), and while AI commands are off: before, the command was queued and
 * answered "accepted", then waited for the next unlock (or was refused only later, on screen). A setting that cannot be
 * read counts as the safe side (locked, off).
 */
suspend fun externalAiCommandRefusal(store: AppStateStore, command: FutachaAiCommand, arrival: ExternalAiArrival): ExternalAiCommandRefusal? =
    externalAiCommandRefusal(
        lockSet = externalAiLockSet(store),
        shownUnlocked = arrival.lock.unlocked && AppShownUnlocked.view.change == arrival.lock.change,
        aiCommandsOn = externalAiCommandsOn(store),
        command = command,
    )

/** [externalAiCommandRefusal] from what was read (tests give each case). */
fun externalAiCommandRefusal(
    lockSet: Boolean,
    shownUnlocked: Boolean,
    aiCommandsOn: Boolean,
    command: FutachaAiCommand,
): ExternalAiCommandRefusal? = when {
    lockSet && !shownUnlocked -> ExternalAiCommandRefusal.Locked
    !aiCommandsOn && !command.isAllowedWhenAiCommandsDisabled() -> ExternalAiCommandRefusal.AiCommandsOff
    else -> null
}
