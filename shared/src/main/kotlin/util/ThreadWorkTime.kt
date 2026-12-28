package com.valoser.futacha.shared.util

import android.os.Debug
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.TimeSource

/**
 * The time the calling thread itself worked, for limits on work: the time it waited for a CPU, while other apps and
 * threads ran, is not counted. A limit on the clock took an ordinary NG pattern for a slow one whenever the phone was
 * busy, and the pattern was then not used until the app ended.
 *
 * A mark is read on the thread that made it, with nothing suspended in between. Where the system does not tell a
 * thread's work (the JVM of the tests), the clock is read instead.
 */
internal object ThreadWorkTime : TimeSource {
    override fun markNow(): ComparableTimeMark {
        val worked = Debug.threadCpuTimeNanos()
        return if (worked > 0) Mark(worked) else TimeSource.Monotonic.markNow()
    }

    private data class Mark(val worked: Long, val shift: Duration = Duration.ZERO) : ComparableTimeMark {
        override fun elapsedNow(): Duration = (Debug.threadCpuTimeNanos() - worked).nanoseconds - shift
        override fun plus(duration: Duration): ComparableTimeMark = copy(shift = shift + duration)
        override fun minus(other: ComparableTimeMark): Duration {
            require(other is Mark) { "marks of two clocks" }
            return (worked - other.worked).nanoseconds + shift - other.shift
        }
    }
}
