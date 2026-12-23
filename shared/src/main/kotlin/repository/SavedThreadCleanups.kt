package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/**
 * The process's one place for the clean-ups of saved threads that outlast the call that started them (folders of
 * dropped or replaced saves, media evicted for size, a purge cut off by a restart): they finish whoever asked. A
 * repository is made for each manual save, and each made a scope of its own that no one ended, and kept the folders it
 * had queued for ever (ScopeEndedArchitectureTest).
 */
internal object SavedThreadCleanups {
    private val lasting: CoroutineScope = CoroutineScope(SupervisorJob() + AppDispatchers.io)

    /** Tests that kill the process at a call of a clean-up put their own here, to wait for what is running in it. */
    @Volatile internal var scopeForTest: CoroutineScope? = null

    val scope: CoroutineScope get() = scopeForTest ?: lasting

    private val queued = HashSet<String>()

    /** Whether [storageId] was not queued yet, queuing it; give it back with [done] when its clean-up ends. */
    fun queue(storageId: String): Boolean = synchronized(queued) { queued.add(storageId) }

    fun done(storageId: String) {
        synchronized(queued) { queued.remove(storageId) }
    }

    /** Tests: how many folders are queued now. */
    internal fun queuedForTest(): Int = synchronized(queued) { queued.size }
}
