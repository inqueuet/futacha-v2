package com.valoser.futacha.shared.util

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One [Mutex] per key (Phase 14 stage 4, 11-S7: in place of seven hand-written tables, four of which never let a key
 * go). A key's entry lives while someone holds or waits for its lock and is dropped after the last one leaves, so the
 * table does not grow with every key ever used.
 */
internal class KeyedMutex<K : Any> {
    private class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)

    private val guard = Mutex()
    private val entries = HashMap<K, Entry>()

    /** Runs [block] holding [key]'s lock, waiting for it as long as it takes. */
    suspend fun <T> withLock(key: K, block: suspend () -> T): T {
        val entry = enter(key)
        try {
            return entry.mutex.withLock { block() }
        } finally {
            withContext(NonCancellable) { leave(key, entry) }
        }
    }

    /** Runs [block] holding [key]'s lock if it can be had within [timeoutMillis] (at least 1); null otherwise. */
    suspend fun <T> withLockOrNull(key: K, timeoutMillis: Long, block: suspend () -> T): T? {
        val entry = enter(key)
        try {
            return when (val waited = entry.mutex.withLockWithin(timeoutMillis) { block() }) {
                is Waited.Ran -> waited.value
                Waited.GaveUp -> null
            }
        } finally {
            withContext(NonCancellable) { leave(key, entry) }
        }
    }

    /** Runs [block] holding [key]'s lock if it is free now; [Busy] without waiting otherwise. */
    suspend fun <T> tryWithLock(key: K, block: suspend () -> T): TryLock<T> {
        val entry = guard.withLock {
            val entry = entries.getOrPut(key) { Entry() }
            if (!entry.mutex.tryLock()) return TryLock.Busy
            entry.users += 1
            entry
        }
        try {
            return TryLock.Ran(block())
        } finally {
            entry.mutex.unlock()
            withContext(NonCancellable) { leave(key, entry) }
        }
    }

    /** The keys with an entry now (for tests: nothing is left once every lock is released). */
    internal suspend fun keysInUse(): Set<K> = guard.withLock { entries.keys.toSet() }

    private suspend fun enter(key: K): Entry = guard.withLock {
        entries.getOrPut(key) { Entry() }.also { it.users += 1 }
    }

    /** Called in `withContext(NonCancellable)`: a cancelled caller still gives its place back. */
    @OnlyCancelFails
    private suspend fun leave(key: K, entry: Entry) {
        guard.withLock {
            entry.users -= 1
            if (entry.users <= 0 && entries[key] === entry) entries.remove(key)
        }
    }

    sealed interface TryLock<out T> {
        data object Busy : TryLock<Nothing>
        data class Ran<T>(val value: T) : TryLock<T>
    }
}
