package com.valoser.futacha.shared.util

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

/** A source that fails, shared into a long-lived scope, reaches no uncaught handler once it ends quietly. */
class SharedFlowFailureTest {
    private fun failing() = flow<Int> { emit(1); throw IOException("read failed") }

    @Test fun aFailingSourceEndsQuietlyAndKeepsItsLastValue() = runTest {
        val uncaught = mutableListOf<Throwable>()
        val told = mutableListOf<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + CoroutineExceptionHandler { _, e -> uncaught += e })
        val shared = failing().endingQuietlyOnFailure("test", "A value") { told += it }.stateIn(scope, SharingStarted.Eagerly, 0)
        advanceUntilIdle()
        assertEquals(emptyList(), uncaught)
        assertEquals(listOf("read failed"), told.map { it.message })
        assertEquals(1, shared.value)
        scope.cancel()
    }

    /** Without it, the failure reaches the scope's uncaught handler: on Android, the end of the process. */
    @Test fun withoutItTheFailureIsUncaught() = runTest {
        val uncaught = mutableListOf<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + CoroutineExceptionHandler { _, e -> uncaught += e })
        val _ = failing().shareIn(scope, SharingStarted.Eagerly, replay = 1)
        advanceUntilIdle()
        assertEquals(listOf("read failed"), uncaught.map { it.message })
        scope.cancel()
    }
}
