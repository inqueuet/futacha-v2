package com.valoser.futacha.shared.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Launches [block] with [cleanUp] run once when the job ends, however it ends: an answer, a failure, a cancel while it
 * runs, and a cancel before it started. With a plain `launch`, a cancel before the start never runs the block, so a
 * `finally` inside it never ran either: a busy flag set before the launch (and the work it guards) stayed on for good
 * when the scope ended first, also when the flag lived longer than the scope (a process-wide flag, a holder handed a
 * longer or shorter scope).
 *
 * What it keeps:
 * - [block] does nothing after a cancel before its start: the job is started atomically and checks for the cancel first,
 *   inside the `try` its `finally` runs [cleanUp] from (a block that never suspends would otherwise run whole).
 * - [cleanUp] runs on the scope's dispatcher, as a `finally` inside the block did, exactly once, and gets the job, so a
 *   place that keeps only its newest job can tell whether it is still that one.
 * - A failure of [block] goes on as with `launch` (to the scope's handler); one of [cleanUp] too.
 */
@OptIn(DelicateCoroutinesApi::class)
fun CoroutineScope.launchAlwaysCleaning(
    context: CoroutineContext = EmptyCoroutineContext,
    cleanUp: (Job) -> Unit,
    block: suspend CoroutineScope.() -> Unit,
): Job = launch(context, CoroutineStart.ATOMIC) {
    val self = coroutineContext.job
    try {
        ensureActive()
        block()
    } finally {
        cleanUp(self)
    }
}
