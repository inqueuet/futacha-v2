package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.util.cleanUpBestEffort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Outcomes kept before each write: a run cut short loses none, since the last ones are written at its end too. */
private const val WATCH_CHECK_WRITE_BATCH = 10

/**
 * How many threads of a kind the watch lists (its own WATCH_LIST_MAX_ITEMS; WatchListBuilderTest holds the two together, as
 * the watch's list is made from these results and this package cannot ask it back).
 */
internal const val WATCHED_THREADS_SHOWN = 20

/**
 * How far one liveness check may go; no defaults, so each caller decides what it takes from its run. [shown]: how many of
 * the newest results the watch lists; they take every other turn (see [livenessProbeOrder]).
 */
data class WatchLivenessLimits(val maxProbes: Int, val budgetMillis: Long, val probeTimeoutMillis: Long, val shown: Int)

/**
 * Which of [live] (newest first, as the watch lists them) are asked, in order: one the watch shows and one of the rest by
 * turns, each kind those asked longest ago first. By age alone, 100 kept results were asked from the oldest end while the
 * watch showed the 20 newest: a fallen one stayed on the watch for four runs. By what is shown alone, the rest would never
 * be asked. What this run already asked is left out.
 */
internal fun livenessProbeOrder(live: List<ClassicWatchResult>, nowEpochMillis: Long, shown: Int, max: Int): List<ClassicWatchResult> {
    // One asked "after now" was asked before the clock was set back: long ago, not just now.
    fun askedAt(result: ClassicWatchResult): Long =
        maxOf(result.checkedAtEpochMillis, result.triedAtEpochMillis).takeIf { it < nowEpochMillis } ?: 0L
    fun waiting(part: List<ClassicWatchResult>) = part
        .filter { it.checkedAtEpochMillis != nowEpochMillis && it.triedAtEpochMillis != nowEpochMillis }
        .sortedBy(::askedAt)
    val listed = waiting(live.take(shown))
    val others = waiting(live.drop(shown))
    return buildList {
        for (turn in 0 until maxOf(listed.size, others.size)) {
            listed.getOrNull(turn)?.let(::add)
            others.getOrNull(turn)?.let(::add)
        }
    }.take(max)
}

/**
 * Asks whether the results kept by [watcher] are still there and records the answers ([ClassicWatcherRepository.markCheckedAll]):
 * the results not known gone, in the order of [livenessProbeOrder], one at a time. Only [ThreadPresence.GONE] marks a
 * result fallen and only an answer counts as a check: a failure, a time-out or an unknown answer leaves it live and is told
 * to [onFailure], and only that it was tried is kept, so it neither passes for checked nor holds up the others.
 *
 * The one check of both kept lists (the patrol's results and ふたちゃ's watch-word matches): the second had none, so its
 * threads stayed "live" on the watch until their 7 days passed.
 *
 * Every write goes through [commitGate] (a mode switched meanwhile writes nothing), also the last one after a cancel or
 * the end of the time. Returns false when the time ran out first; what was not asked is asked first next time.
 */
suspend fun checkWatchResultsAlive(
    watcher: ClassicWatcherRepository,
    nowEpochMillis: Long,
    limits: WatchLivenessLimits,
    probe: suspend (ClassicWatchResult) -> ThreadPresence,
    commitGate: suspend (suspend () -> Unit) -> Boolean,
    onFailure: () -> Unit,
): Boolean {
    if (limits.budgetMillis <= 0L) return false
    val pending = linkedMapOf<ClassicWatchResult, ThreadPresence>()
    suspend fun flush() {
        if (pending.isEmpty()) return
        val batch = pending.toMap().also { pending.clear() }
        val _ = commitGate { watcher.markCheckedAll(batch, nowEpochMillis) }
    }
    suspend fun checkAll() {
        livenessProbeOrder(watcher.load(nowEpochMillis).filter { it.active }, nowEpochMillis, limits.shown, limits.maxProbes)
            .forEach { result ->
                val found = try {
                    withSilenceLimitOrNull(limits.probeTimeoutMillis) { probe(result) } ?: ThreadPresence.UNKNOWN
                } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
                    if (failure is CancellationException) throw failure
                    ThreadPresence.UNKNOWN
                }
                if (found == ThreadPresence.UNKNOWN) onFailure()
                pending[result] = found
                if (pending.size >= WATCH_CHECK_WRITE_BATCH) flush()
            }
    }
    try {
        if (limits.budgetMillis == Long.MAX_VALUE) {
            checkAll()
            return true
        }
        return withTimeoutOrNull(limits.budgetMillis) { checkAll(); true } ?: false
    } finally { // also after a cancel or a failure, and its own failure never replaces the first one
        cleanUpBestEffort("the watch checks") { flush() }
    }
}
