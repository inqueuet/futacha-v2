package com.valoser.futacha

import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test

/** The keep-alive job's registration failing after enqueue returned (WorkManager's own write) is told, not dropped. */
class TransferKeepAliveRegistrationTest {
    /** A registration result completed by the test. */
    private class Registration : ListenableFuture<Unit> {
        private val listeners = mutableListOf<Pair<Runnable, Executor>>()
        private var failure: Throwable? = null
        private var done = false

        fun fail(reason: Throwable) { failure = reason; finish() }
        fun succeed() = finish()
        private fun finish() { done = true; listeners.forEach { (listener, executor) -> executor.execute(listener) } }

        override fun addListener(listener: Runnable, executor: Executor) {
            if (done) executor.execute(listener) else listeners += listener to executor
        }
        override fun get() { failure?.let { throw ExecutionException(it) } }
        override fun get(timeout: Long, unit: TimeUnit) = get()
        override fun isDone() = done
        override fun isCancelled() = false
        override fun cancel(mayInterruptIfRunning: Boolean) = false
    }

    @Test fun aRegistrationThatFailsLaterIsToldWithItsReason() {
        val result = Registration()
        val told = mutableListOf<Throwable?>()
        TransferKeepAliveWorker.observeRegistration(result) { told += it }
        assertEquals(0, told.size)
        result.fail(IllegalStateException("database full"))
        assertEquals(listOf("database full"), told.map { it?.message })
    }

    @Test fun aRegistrationThatWorksIsToldAsWorking() {
        val result = Registration()
        val told = mutableListOf<Throwable?>()
        TransferKeepAliveWorker.observeRegistration(result) { told += it }
        assertEquals(0, told.size)
        result.succeed()
        assertEquals(listOf<Throwable?>(null), told)
    }
}
