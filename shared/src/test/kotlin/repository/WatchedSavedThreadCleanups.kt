package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.ProcessDied
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The background clean-ups of saved threads ([SavedThreadCleanups]) while a sweep kills processes. A clean-up dies with
 * its process: its [ProcessDied] ends here (thrown on, it failed whatever test ran next in this JVM), and any other
 * failure of one is told by [close]. [awaitAll] waits until none runs, so that none works on a disk already restarted.
 */
internal class WatchedSavedThreadCleanups : AutoCloseable {
    private val others = ConcurrentLinkedQueue<Throwable>()
    private val job = SupervisorJob()

    init {
        SavedThreadCleanups.scopeForTest = CoroutineScope(job + Dispatchers.IO + CoroutineExceptionHandler { _, failure ->
            if (failure !is ProcessDied) others += failure
        })
    }

    suspend fun awaitAll() = job.children.forEach { it: Job -> it.join() }

    override fun close() {
        SavedThreadCleanups.scopeForTest = null
        job.cancel()
        others.firstOrNull()?.let { throw AssertionError("${others.size} clean-ups failed", it) }
    }
}
