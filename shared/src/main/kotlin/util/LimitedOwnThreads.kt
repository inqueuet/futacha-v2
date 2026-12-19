package com.valoser.futacha.shared.util

import java.util.concurrent.atomic.AtomicInteger

/**
 * A pool of threads of their own (a call held by a stuck app holds nothing anyone else waits on), limited to [max]
 * threads apart from any count kept by its users: past it, work is refused rather than given another thread.
 */
internal fun limitedOwnThreads(max: Int, name: String): java.util.concurrent.ThreadPoolExecutor {
    val count = AtomicInteger()
    return java.util.concurrent.ThreadPoolExecutor(
        0, max, 30L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue(),
    ) { runnable ->
        Thread(runnable, "$name-${count.incrementAndGet()}").apply { isDaemon = true }
    }
}
