package com.valoser.futacha.shared.ui.media

import com.valoser.futacha.shared.ui.LastingWork
import com.valoser.futacha.shared.util.OutlivesTheScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps the newest state of one edit outside the screen, so the person's work survives the process ending.
 *
 * - One writer on work that outlives the screen: a screen that goes right after the last edit does not cut its write.
 * - States are written one at a time, in the order they were given, and always the newest one last: a state replaced
 *   before it was written is not written. (Each write had its own coroutine and encoded first, so an older edit that
 *   took longer to encode was written after a newer one.) At most one state waits, however slow the storage is.
 * - A state given before [begin] ended is written after it. (It was dropped, and the picture came back without its mask.)
 * - The last of [letGo] and [end] to be asked first wins, once; its clean-up runs after every write. Nothing is written
 *   after it. The screen that made this asks one of them when it goes, or the writer waits for the process's end.
 */
internal class NewestKept<T : Any>(
    work: LastingWork,
    /** Makes the place the states go to; false when it could not (told in the log by it): nothing is then written. */
    @OutlivesTheScreen begin: suspend () -> Boolean,
    @OutlivesTheScreen write: suspend (T) -> Unit,
) {
    private val newest = AtomicReference<T?>(null)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val atTheEnd = AtomicReference<(suspend () -> Unit)?>(null)

    private val writer: Job = work.launch {
        val begun = begin()
        for (signal in wake) {
            val state = newest.getAndSet(null) ?: continue
            if (begun) write(state)
        }
        atTheEnd.get()?.invoke()
    }

    /** [state] is the newest now. */
    fun keep(state: T) {
        if (atTheEnd.get() != null) return
        newest.set(state)
        val _ = wake.trySend(Unit) // conflated: refused only once this has ended
    }

    /** The screen goes, the edit stays kept: the newest state is still written, then [cleanUp] runs. */
    fun letGo(@OutlivesTheScreen cleanUp: suspend () -> Unit = {}): Job {
        if (atTheEnd.compareAndSet(null, cleanUp)) { val _ = wake.close() }
        return writer
    }

    /** The edit is over (closed, saved, turned off): what waits is not written, and [cleanUp] removes what was kept. */
    fun end(@OutlivesTheScreen cleanUp: suspend () -> Unit): Job {
        if (atTheEnd.compareAndSet(null, cleanUp)) { newest.set(null); val _ = wake.close() }
        return writer
    }
}
