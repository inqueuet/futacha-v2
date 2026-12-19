package com.valoser.futacha.shared.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Whether a thread's title and board are kept out of what the system shows outside the app (the save's notification,
 * the read-aloud media controls on the lock screen, the shade, Bluetooth and a car): hidden while the app lock is set,
 * locked or not, as the continue-reading shortcut is. Hidden until the app has read whether the lock is set, so
 * something shown before that never carries a title. The app tells it once per change of the setting
 * ([setLockSet]); every place that shows a title outside reads it (OutsideTitlesArchitectureTest).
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

    /** The app lock is set ([lockSet]) or not: titles are hidden while it is. */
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
