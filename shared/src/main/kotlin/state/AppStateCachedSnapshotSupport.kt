package com.valoser.futacha.shared.state

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Changes a cached map: under [mutex], the map to change is the cached one, else the stored one read strictly
 * ([readForChange] throws when it cannot be read: nothing is changed, an unreadable map is never edited as an empty
 * one). Once its write starts, the write goes to its end whatever happens to the caller (its commit point), and the
 * cache follows the outcome: the written map, or none after a failure (the next change reads the storage again: a
 * failed write may have landed or not). Before 2026-12-15 a write that landed while its caller was cancelled put the old
 * map back in the cache, and the next change wrote over the landed one.
 */
internal suspend fun <T> mutateAppStateCachedSnapshot(
    mutex: Mutex,
    currentCachedValue: () -> T?,
    readForChange: suspend () -> T,
    setCachedValue: (T?) -> Unit,
    transform: (T) -> T,
    persistUpdatedValue: suspend (T) -> Unit,
    onReadFailure: (Throwable) -> Unit,
    onWriteFailure: (Throwable) -> Unit,
    rethrowIfCancellation: (Throwable) -> Unit
) {
    mutex.withLock {
        val current = currentCachedValue() ?: try {
            readForChange().also(setCachedValue)
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // any read failure; a cancellation goes on
            rethrowIfCancellation(failure)
            onReadFailure(failure)
            return@withLock
        }
        val updated = transform(current)
        if (updated === current || updated == current) {
            return@withLock
        }
        val failure = withContext(NonCancellable) {
            try {
                persistUpdatedValue(updated)
                setCachedValue(updated)
                null
            } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // any write failure, its outcome unknown
                setCachedValue(null)
                failure
            }
        }
        if (failure != null) {
            rethrowIfCancellation(failure)
            onWriteFailure(failure)
        }
    }
}
