package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class UnguardedCleanupDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = UnguardedCleanupDetector()
    override fun getIssues(): List<Issue> = listOf(UnguardedCleanupDetector.ISSUE)

    private val stubs: TestFile = kotlin(
        """
        package kotlinx.coroutines
        import kotlin.coroutines.CoroutineContext
        interface CoroutineScope
        object NonCancellable : CoroutineContext.Element { override val key: CoroutineContext.Key<*> get() = TODO() }
        suspend fun <T> withContext(context: CoroutineContext, block: suspend CoroutineScope.() -> T): T = TODO()
        suspend fun currentCoroutineContext(): CoroutineContext = TODO()
        interface Job { suspend fun join() }
        """,
    ).indented()

    private val mark: TestFile = kotlin(
        """
        package com.valoser.futacha.shared.util
        annotation class OnlyCancelFails
        class Lock { suspend fun <T> withLock(block: () -> T): T = block() }
        """,
    ).indented()

    private val app: TestFile = kotlin(
        """
        package app
        suspend fun work() {}
        suspend fun cleanUp() {}
        suspend fun remove(): Result<Unit> = Result.success(Unit)
        suspend inline fun <T> runSuspendCatchingPreservingCancellation(block: () -> T): Result<T> = runCatching(block)
        """,
    ).indented()

    /** The old forms: a finally that a cancel stops, a rethrowing catch, a guard without a catch, a catch around it all. */
    fun testEveryUnguardedCleanupIsFound() {
        lint().allowMissingSdk().files(
            stubs, app,
            kotlin(
                """
                package app
                import kotlinx.coroutines.*
                suspend fun a() { try { work() } finally { cleanUp() } }
                suspend fun b() { try { work() } catch (failure: Throwable) { cleanUp(); throw failure } }
                suspend fun c() { try { work() } finally { withContext(NonCancellable) { cleanUp() } } }
                suspend fun d() { try { try { work() } finally { withContext(NonCancellable) { cleanUp() } } } catch (e: Exception) { } }
                suspend fun e() { try { work() } finally { runSuspendCatchingPreservingCancellation { cleanUp() } } }
                suspend fun g() { try { work() } finally { remove() } }
                suspend fun f() {
                    suspend fun flush() { cleanUp() }
                    try { work() } finally { withContext(NonCancellable) { flush() } }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(8) // e: the catching call and the clean-up in it both lack the guard
    }

    /** A call whose only failure is a cancel needs only to be uncancellable; the mark's promise is checked. */
    fun testACallThatOnlyACancelEndsNeedsNoCatch() {
        lint().allowMissingSdk().files(
            stubs, app, mark,
            kotlin(
                """
                package app
                import kotlinx.coroutines.*
                import com.valoser.futacha.shared.util.*
                val lock = Lock()
                @OnlyCancelFails suspend fun leave() = lock.withLock { 1 }
                suspend fun a(job: Job) { try { work() } finally { withContext(NonCancellable) { leave(); job.join() } } }
                suspend fun b() { try { work() } finally { leave() } }
                @OnlyCancelFails suspend fun broken() { cleanUp(); throw IllegalStateException() }
                """,
            ).indented(),
        ).run().expectErrorCount(3) // b's cancellable leave, and broken's suspend call and throw
    }

    fun testGuardedCleanupsAndOtherCodeAreLeft() {
        lint().allowMissingSdk().files(
            stubs, app,
            kotlin(
                """
                package app
                import kotlinx.coroutines.*
                suspend fun a() { try { work() } finally { withContext(NonCancellable) { runSuspendCatchingPreservingCancellation { cleanUp() } } } }
                suspend fun b() { withContext(NonCancellable) { try { work() } finally { runSuspendCatchingPreservingCancellation { cleanUp() } } } }
                suspend fun c() { try { work() } catch (failure: Throwable) { currentCoroutineContext(); println(failure) } }
                suspend fun d() { try { work() } catch (failure: Exception) { cleanUp(); throw failure } }
                suspend fun e() { try { work() } finally { withContext(NonCancellable) { try { cleanUp() } catch (e: Exception) { println(e) } } } }
                suspend fun f() { try { work() } finally { withContext(NonCancellable) { remove() } } }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
