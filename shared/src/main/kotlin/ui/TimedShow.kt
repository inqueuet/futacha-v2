package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay

/**
 * A value shown for a while: a notice, a highlight. Each set is a show of its own, also of the same value, and [shows]
 * counts them. A timer keyed by the show restarts for a new show of the same text, and [endShow] ends only the show it
 * waited for. Timers were keyed by the value: the same notice or the same row shown again within the time was ended by
 * the first show's timer (a second jump to one post lost its highlight 0.2 seconds later).
 *
 * Use it as the state of `var x by` (it is a [MutableState]) and end its shows with [EndsAfter], or with [shows] and
 * [endShow] in a coroutine of its own. Main thread only, as the snapshot state it is.
 */
@Stable
internal class TimedShowState<T : Any>(initial: T? = null) : MutableState<T?> {
    private val shown = mutableStateOf(initial)
    private val count = mutableLongStateOf(0L)

    /** The number of shows so far: the current show's number. */
    val shows: Long get() = count.longValue

    override var value: T?
        get() = shown.value
        set(next) {
            shown.value = next
            count.longValue += 1
        }

    override fun component1(): T? = value

    override fun component2(): (T?) -> Unit = { value = it }

    /** Ends the show [show], unless a later show began since. */
    fun endShow(show: Long) {
        if (count.longValue == show) value = null
    }
}

/**
 * Ends each show of this state after [millis] of it. The time runs while [running], from the start again each time it
 * becomes true. A new show, also of the same value, starts its own time.
 */
@Composable
internal fun <T : Any> TimedShowState<T>.EndsAfter(running: Boolean = true, millis: (T) -> Long) {
    val show = shows
    LaunchedEffect(this, show, running) {
        val shownValue = value ?: return@LaunchedEffect
        if (!running) return@LaunchedEffect
        delay(millis(shownValue))
        endShow(show)
    }
}
