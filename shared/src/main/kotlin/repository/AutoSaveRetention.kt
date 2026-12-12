package com.valoser.futacha.shared.repository

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Total size the history auto-save folder may use before its oldest saves are removed. */
internal const val AUTO_SAVE_MAX_TOTAL_BYTES = 2L * 1024L * 1024L * 1024L

/**
 * Saves newer than this are never evicted for size. A displayed thread is re-saved every
 * 60 s (a run is capped at 180 s), so this also covers the thread currently on screen.
 */
internal const val AUTO_SAVE_EVICTION_RECENT_GRACE_MILLIS = 10L * 60L * 1000L

internal fun autoSaveRetentionKey(threadId: String, boardId: String?): String =
    "${boardId?.trim()?.lowercase().orEmpty()}\u0000${threadId.trim()}"

/**
 * Threads whose auto-save is being written right now (screen or background). The size
 * eviction never removes them, so a running save cannot lose its seed folder.
 */
internal object AutoSaveRetentionRegistry {
    private val mutex = Mutex()
    private val holders = mutableMapOf<String, Int>()

    suspend fun <T> retain(threadId: String, boardId: String?, block: suspend () -> T): T {
        val key = autoSaveRetentionKey(threadId, boardId)
        mutex.withLock { holders[key] = (holders[key] ?: 0) + 1 }
        try {
            return block()
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    val remaining = (holders[key] ?: 1) - 1
                    if (remaining <= 0) holders.remove(key) else holders[key] = remaining
                }
            }
        }
    }

    suspend fun snapshot(): Set<String> = mutex.withLock { holders.keys.toSet() }
}
