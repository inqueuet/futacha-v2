package com.valoser.futacha

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import com.valoser.futacha.architecture.ProductionCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A request launched as one job is answered exactly once, however it ends. */
class AnsweredOnceTest {
    /** The caller's side: the first answer counts, as the service's AnswerOnce. */
    private class Caller {
        private val answered = AtomicBoolean(false)
        val answers = mutableListOf<String>()
        fun answer(what: String) { if (answered.compareAndSet(false, true)) answers += what }
    }

    private fun run(caller: Caller, scope: CoroutineScope, work: suspend CoroutineScope.() -> Unit) =
        launchAnsweredOnce(scope, answerFailure = { caller.answer("failed") }, answerEnd = { caller.answer("cancelled") }, work = work)

    @Test fun everyEndingIsAnsweredOnce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        // An answer, a failure, a cancel while it runs, and a cancel before it started.
        val answered = Caller().also { c -> run(c, CoroutineScope(SupervisorJob() + dispatcher)) { c.answer("done") } }
        val failed = Caller().also { c -> run(c, CoroutineScope(SupervisorJob() + dispatcher)) { error("read failed") } }
        val running = Caller()
        val started = CompletableDeferred<Unit>()
        val runningJob = run(running, CoroutineScope(SupervisorJob() + dispatcher)) { started.complete(Unit); awaitCancellation() }
        val beforeStart = Caller()
        val notStarted = run(beforeStart, CoroutineScope(SupervisorJob() + dispatcher)) { beforeStart.answer("done") }
        notStarted.cancel()
        testScheduler.advanceUntilIdle()
        started.await()
        runningJob.cancel()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("done"), answered.answers)
        assertEquals(listOf("failed"), failed.answers)
        assertEquals(listOf("cancelled"), running.answers)
        assertEquals(listOf("cancelled"), beforeStart.answers)
    }

    /** The service starts its requests' jobs only through it, and answers no failure by leaving it to the scope. */
    @Test fun theServiceLaunchesOnlyAnsweredJobs() {
        val service = blankCommentsAndStrings(ProductionCode.files.single { it.nameWithExtension == "FutachaAppFunctionService.kt" }.text)
        assertEquals(0, Regex("""applicationScopeProvider\.get\(\)\.launch""").findAll(service).count())
        assertTrue(service.contains("launchAnsweredOnce("))
    }
}
