package com.valoser.futacha.shared.util

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** How many media a bulk save downloads at once (v1 review R-1a: 3-4; Futaba tolerates a few parallel fetches). */
internal const val MEDIA_BATCH_CONCURRENCY = 4

/**
 * Runs [block] for every item with at most [concurrency] running at once and returns the results in the
 * input order. A failure of one block cancels the rest, like a plain sequential loop would stop.
 */
internal suspend fun <T, R> List<T>.mapOrderedBounded(
    concurrency: Int,
    block: suspend (index: Int, item: T) -> R
): List<R> {
    require(concurrency >= 1)
    if (isEmpty()) return emptyList()
    return coroutineScope {
        val permits = Semaphore(concurrency)
        mapIndexed { index, item -> async { permits.withPermit { block(index, item) } } }.awaitAll()
    }
}

/**
 * A bulk save into one folder: saves one file at a time until one succeeds (that save creates the folder, which
 * SAF must not do twice at once), then the rest with at most [concurrency] at once. Results are in input order.
 */
internal suspend fun <T, R> List<T>.mapFolderSaveBounded(
    concurrency: Int,
    succeeded: (R) -> Boolean,
    block: suspend (index: Int, item: T) -> R
): List<R> {
    val results = ArrayList<R>(size)
    var next = 0
    while (next < size) {
        val result = block(next, this[next])
        results += result
        next += 1
        if (succeeded(result)) break
    }
    if (next < size) {
        val offset = next
        results += subList(offset, size).mapOrderedBounded(concurrency) { index, item -> block(offset + index, item) }
    }
    return results
}
