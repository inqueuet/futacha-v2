package com.valoser.futacha.shared.testing

/**
 * Times to try around each limit an async part keeps (a progress interval, a settle time, a back-off): one before, at,
 * and one after each, so a sweep tries every side of every limit instead of a few round numbers. A sweep of the order
 * of actions alone missed a lock changed back 200 ms after an unlock, inside the 1,000 ms settle time.
 *
 * [step] is the smallest time apart the part can tell (1 ms in virtual time). The result is sorted, without repeats and
 * without times below [from].
 */
fun timesAround(vararg limits: Long, step: Long = 1, from: Long = 1): List<Long> =
    limits.flatMap { listOf(it - step, it, it + step) }.filter { it >= from }.distinct().sorted()

/**
 * Every pair of times ([first], [first] + gap) for the gaps [timesAround] [limits], and each first time itself around
 * [firstAround]: a change at a first time and a change back after a gap, both on every side of the limits.
 */
fun changeAndChangeBack(firstAround: List<Long>, vararg limits: Long): List<Pair<Long, Long>> =
    firstAround.flatMap { first -> timesAround(*limits).map { gap -> first to first + gap } }
