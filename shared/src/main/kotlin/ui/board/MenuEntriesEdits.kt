package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Writes a whole menu list. [written] is told once whether the store took it: false when the store refused it, the write
 * failed, or the work ended before it answered.
 */
fun interface MenuEntriesWrite<T> {
    fun write(entries: List<T>, written: (Boolean) -> Unit)
}

/**
 * A value the person changes step by step on a screen (a menu's order by ↑/↓ taps) while the store echoes each written
 * value back. Each step is made on the value shown, the last one asked, never on a stored echo of an earlier step: before,
 * the shown list was reset to each stored value, so a third tap made after the first tap's echo arrived dropped the second
 * tap's move. The stored value is shown again once every step sent has been echoed or answered.
 *
 * - A stored value that is one this screen sent ends that step and every one before it.
 * - A stored value from elsewhere (a reset, a restore) is shown at once when no step is in flight; while steps are in
 *   flight, they are written after it and win (each writes the whole list).
 * - A step whose write was refused is dropped; once none is in flight the stored value is shown, not the one asked.
 *
 * Its state is a few values in memory under its own lock (nothing slow is done under it): [written] may come from the
 * thread a cancel ran on.
 */
class EditsOverStored<T : Any>(initial: T) {
    var shown: T by mutableStateOf(initial)
        private set
    private val lock = Any()
    private var stored: T = initial
    private val sent = ArrayList<T>()

    /**
     * Applies [change] to the value shown; the value to write, or null when nothing changed (nothing to write). [change]
     * runs outside the lock, and is made again on the new value when the value shown moved meanwhile.
     */
    fun step(change: (T) -> T): T? {
        while (true) {
            val base = synchronized(lock) { shown }
            val next = change(base)
            synchronized(lock) {
                if (shown === base) {
                    if (next == base) return null
                    sent += next
                    shown = next
                    return next
                }
            }
        }
    }

    /** The store's value now (its echo of a write, or a change from elsewhere). */
    fun storedNow(value: T) = synchronized(lock) {
        stored = value
        val at = sent.indexOf(value)
        if (at >= 0) repeat(at + 1) { sent.removeAt(0) }
        if (sent.isEmpty()) shown = value
    }

    /** How the write of [value] (a value [step] gave) ended. */
    fun written(value: T, taken: Boolean) = synchronized(lock) {
        val at = sent.indexOf(value)
        if (at < 0) return@synchronized
        // Taken: its echo may still come, or never (a value equal to the one stored is not emitted again).
        if (!taken || value == stored) sent.removeAt(at)
        if (sent.isEmpty()) shown = stored
    }
}
