package com.valoser.futacha.shared.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.supervisorScope
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Whether a thread's title and board are kept out of what the system shows outside the app (the save's notification,
 * the read-aloud media controls on the lock screen, the shade, Bluetooth and a car): hidden while the app lock is set,
 * locked or not, as the continue-reading shortcut is. Hidden until the app has read whether the lock is set, so
 * something shown before that never carries a title. The app follows the setting with [followLockSetting], the one
 * caller of [setLockSet]; every place that shows a title outside reads it (OutsideTitlesArchitectureTest).
 */
object TitlesOutsideTheApp {
    private val hiddenState = MutableStateFlow(true)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var told = false

    val hidden: StateFlow<Boolean> = hiddenState.asStateFlow()

    /**
     * Whether the app read that the lock is set: not merely hidden until known. What is sent away from the phone for the
     * lock (the watch told to hide its titles) waits for it, so a start does not hide the watch's titles without a lock.
     */
    val lockKnownSet: Boolean get() = told && hiddenState.value

    /**
     * Follows the app lock setting for as long as the caller runs: [lockSet] gives whether a lock is set, and each value
     * is told here first ([setLockSet]), then to [onEach]. A read that fails (the flow throws) is tried again after a
     * pause, 1 s doubling up to 1 min, for as long as it takes: the titles stay as they were meanwhile (hidden, until a
     * value was read). Before, the app collected the setting once: a read that failed at the start ended it for good, so
     * the lock set later in that process was never told, and the shortcut kept its title.
     *
     * [onEach] runs in a scope where a child that fails ends neither the others nor the following (its failure goes to
     * the caller's exception handler). Only a failure is tried again: a flow that ends (the app's never does) ends the
     * following, so it is never read again in a loop.
     */
    suspend fun followLockSetting(
        lockSet: Flow<Boolean>,
        pause: suspend (millis: Long) -> Unit = { delay(it) },
        onFailure: (Throwable) -> Unit = {},
        onEach: suspend CoroutineScope.(lockSet: Boolean) -> Unit,
    ) {
        var wait = FIRST_RETRY_MILLIS
        while (true) {
            try {
                supervisorScope {
                    lockSet.collect { set ->
                        setLockSet(set)
                        wait = FIRST_RETRY_MILLIS
                        onEach(set)
                    }
                }
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // whatever the read threw
                onFailure(failure)
            }
            pause(wait)
            wait = (wait * 2).coerceAtMost(MAX_RETRY_MILLIS)
        }
    }

    private const val FIRST_RETRY_MILLIS = 1_000L
    private const val MAX_RETRY_MILLIS = 60_000L

    /**
     * The app lock is set ([lockSet]) or not: titles are hidden while it is. In the app, told only by [followLockSetting]
     * (OutsideTitlesArchitectureTest); tests set it directly.
     */
    fun setLockSet(lockSet: Boolean) {
        told = true
        if (hiddenState.value == lockSet) return
        hiddenState.value = lockSet
        listeners.forEach { it() }
    }

    /** Calls [listener] on each change (on the changing thread) until the returned function is called. */
    fun addListener(listener: () -> Unit): () -> Unit {
        listeners += listener
        return { listeners -= listener }
    }

    /** For tests: back to the start (hidden until known). */
    internal fun resetForTest() {
        told = false
        hiddenState.value = true
    }
}
