package com.valoser.futacha.shared.util

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * At most [max] things at once (calls a stuck app may hold, threads a slow provider may keep), counted so that the count
 * cannot be broken by the order things end in. The only place such a count is kept (CountedPlacesArchitectureTest).
 *
 * What it promises (CountedPlacesTest checks each, with every order of give-backs and many threads at once):
 * - **Never past the cap**: a place is taken only while fewer than [max] are in use, so the count never passes [max],
 *   not even for a moment (counting first and checking after let it pass for a moment).
 * - **Given back once**: a [Place] gives back once however many times, and from however many threads, it is told to; a
 *   second give-back changes nothing (a late cancel gave an ended call's place back a second time, and the count went
 *   below 0 until the cap was gone).
 * - **Never below 0**: follows from the two above.
 * - **Thread and time**: no lock, no waiting; a refusal is at once.
 */
class CountedPlaces(val max: Int) {
    private val used = AtomicInteger()

    init {
        require(max > 0) { "max must be positive" }
    }

    /** A place, or null when [max] are in use. */
    fun tryTake(): Place? {
        while (true) {
            val n = used.get()
            if (n >= max) return null
            if (used.compareAndSet(n, n + 1)) return Place()
        }
    }

    /** Places taken and not yet given back. */
    fun inUse(): Int = used.get()

    inner class Place internal constructor() {
        private val given = AtomicBoolean(false)

        /** Gives the place back; true the first time only. */
        fun giveBack(): Boolean {
            if (!given.compareAndSet(false, true)) return false
            val _ = used.decrementAndGet()
            return true
        }
    }
}

/**
 * A pool of threads of their own (a call held by a stuck app holds nothing anyone else waits on), limited to [max]
 * threads apart from any count kept by its users: past it, work is refused rather than given another thread.
 */
internal fun limitedOwnThreads(max: Int, name: String): java.util.concurrent.ThreadPoolExecutor {
    val count = AtomicInteger()
    return java.util.concurrent.ThreadPoolExecutor(
        0, max, 30L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue(),
    ) { runnable ->
        Thread(runnable, "$name-${count.incrementAndGet()}").apply { isDaemon = true }
    }
}
