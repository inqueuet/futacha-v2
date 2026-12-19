package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.ThreadPresence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Threads a probe answered [ThreadPresence.GONE], by the key the caller gave them. The only proof a thread is gone that may
 * remove a record kept for it (hidden, watched, marked): a thread missing from a fetched list is not gone, since the list
 * may have been cut short, read in part, or limited to a count. Made only by [probe], so a fetched list cannot be passed
 * where this is asked for.
 */
class ConfirmedGoneThreads private constructor(val keys: Set<String>) {
    operator fun contains(key: String): Boolean = key in keys

    companion object {
        /**
         * Probes at most [maxProbes] of [candidates], within [totalTimeoutMillis] in all (counted on the caller's clock),
         * and keeps those answered [ThreadPresence.GONE]. A candidate past the cap or the time, or answered
         * [ThreadPresence.UNKNOWN] (a failure, a busy server), or whose probe threw, is not gone.
         */
        suspend fun <T> probe(
            candidates: List<T>,
            maxProbes: Int,
            totalTimeoutMillis: Long,
            key: (T) -> String,
            probe: suspend (T) -> ThreadPresence,
        ): ConfirmedGoneThreads {
            val gone = mutableSetOf<String>()
            withTimeoutOrNull(totalTimeoutMillis) {
                candidates.take(maxProbes).forEach { candidate ->
                    val answer = try {
                        probe(candidate)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        ThreadPresence.UNKNOWN
                    }
                    if (answer == ThreadPresence.GONE) gone += key(candidate)
                }
            }
            return ConfirmedGoneThreads(gone)
        }
    }
}

/**
 * The ids among [vanished] (threads that left the catalog's list) a probe found gone: at most [maxProbes] are probed,
 * within [totalTimeoutMillis] in all. Only a [ThreadPresence.GONE] answer counts; a thread past the cap, past the time, or
 * answered [ThreadPresence.UNKNOWN] (a failure, a busy server) is not gone. Before, the store was told which were alive
 * and took every other one as deleted, so a thread past the 64th, or one whose probe met a 503, was recorded as 削除.
 * One part for every mode that tracks dropped threads.
 */
internal suspend fun probeVanishedThreadsGone(
    vanished: List<CatalogItem>,
    maxProbes: Int,
    totalTimeoutMillis: Long,
    probe: suspend (CatalogItem) -> ThreadPresence,
): Set<String> = ConfirmedGoneThreads.probe(vanished, maxProbes, totalTimeoutMillis, CatalogItem::id, probe).keys
