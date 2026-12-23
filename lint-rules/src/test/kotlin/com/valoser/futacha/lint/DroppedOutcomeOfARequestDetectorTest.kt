package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class DroppedOutcomeOfARequestDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = DroppedOutcomeOfARequestDetector()
    override fun getIssues(): List<Issue> = listOf(DroppedOutcomeOfARequestDetector.ISSUE)

    private val marked: TestFile = kotlin(
        "src/com/valoser/futacha/shared/util/OutcomeOfARequest.kt",
        """
        package com.valoser.futacha.shared.util
        @Target(AnnotationTarget.FUNCTION)
        @Retention(AnnotationRetention.BINARY)
        annotation class OutcomeOfARequest
        """,
    ).indented()

    private val store: TestFile = kotlin(
        """
        package store
        import com.valoser.futacha.shared.util.OutcomeOfARequest
        class Watcher {
            @OutcomeOfARequest suspend fun delete(key: String): Result<Unit> = Result.success(Unit)
            /** Throws its failure. */
            @OutcomeOfARequest suspend fun deleteAll() {}
            suspend fun load(): Result<List<String>> = Result.success(emptyList())
            /** Gives a count only; throws its failure. */
            @OutcomeOfARequest @IgnorableReturnValue suspend fun clearAll(): Int = 0
        }
        @OutcomeOfARequest suspend fun Watcher.deleteEvery(): Boolean = true
        /** The same name, not marked: never found. */
        suspend fun delete(key: String): Result<Unit> = Result.success(Unit)
        """,
    ).indented()

    private val coroutines: TestFile = kotlin(
        """
        package kotlinx.coroutines
        import kotlin.coroutines.CoroutineContext
        interface CoroutineScope
        suspend fun <T> withContext(context: CoroutineContext, block: suspend CoroutineScope.() -> T): T = TODO()
        """,
    ).indented()

    /** Every way the old code (and its likes) threw the answer away. */
    fun testEveryWayOfThrowingTheAnswerAwayIsFound() {
        lint().allowMissingSdk().files(
            marked, store, coroutines,
            kotlin(
                """
                package app
                import kotlin.coroutines.EmptyCoroutineContext
                import kotlinx.coroutines.withContext
                import store.Watcher
                import store.deleteEvery as wipe
                suspend fun a(w: Watcher) { val _ = runCatching { w.delete("k") } }
                suspend fun b(w: Watcher) { val _ = w.delete("k") }
                suspend fun c(w: Watcher) { val _ = w.delete("k").getOrNull() }
                suspend fun d(w: Watcher) { w.delete("k"); println() }
                suspend fun e(w: Watcher) { val _ = w.wipe() }
                suspend fun f(w: Watcher, go: (suspend () -> Unit) -> Unit) { go { w.delete("k") } }
                suspend fun g(w: Watcher, on: Boolean) { if (on) { w.delete("k") } else { w.delete("j") } }
                suspend fun h(w: Watcher) { for (k in listOf("a")) w.delete(k) }
                suspend fun i(w: Watcher) { try { println() } finally { w.delete("k") } }
                suspend fun l(w: Watcher) { val _ = withContext(EmptyCoroutineContext) { w.delete("k") } }
                suspend fun m(w: Watcher) { val _ = runCatching { w.deleteAll() } }
                suspend fun n(w: Watcher, go: (suspend () -> Unit) -> Unit) { go { val _ = runCatching { w.deleteAll() } } }
                suspend fun o(w: Watcher) { w.delete("k").onSuccess { println() }; println() }
                suspend fun p(w: Watcher) { runCatching { w.deleteAll() }.onSuccess { println() }; println() }
                suspend fun q(w: Watcher) { runCatching { w.deleteAll() }.also { println() }.onSuccess { println() }; println() }
                suspend fun r(w: Watcher) { val _ = w.delete("k").map { 1 } }
                suspend fun s(w: Watcher) { val _ = runCatching { w.clearAll() } }
                suspend fun t(w: Watcher) { runCatching { w.clearAll() }.onSuccess { println(it) }; println() }
                // A catch that does nothing around a failure that travels as an exception.
                suspend fun u(w: Watcher) { try { w.deleteAll() } catch (_: Exception) { } }
                suspend fun v(w: Watcher) { try { println(); w.clearAll(); println() } catch (e: Throwable) { Unit } }
                suspend fun x(w: Watcher) { try { w.delete("k").getOrThrow() } catch (_: Exception) {} }
                suspend fun y(w: Watcher) { try { withContext(EmptyCoroutineContext) { w.deleteAll() } } catch (_: Exception) { } }
                """,
            ).indented(),
        ).run().expectErrorCount(23)
    }

    fun testAnAnswerToldOrActedOnIsNotFound() {
        lint().allowMissingSdk().files(
            marked, store, coroutines,
            kotlin(
                """
                package app
                import kotlin.coroutines.EmptyCoroutineContext
                import kotlinx.coroutines.withContext
                import store.Watcher
                import store.deleteEvery
                suspend fun a(w: Watcher): Boolean = w.delete("k").isSuccess
                suspend fun b(w: Watcher) { w.delete("k").onFailure { println(it) } }
                suspend fun c(w: Watcher): Result<Unit> = runCatching { w.delete("k").getOrThrow() }
                suspend fun d(w: Watcher) { if (!w.deleteEvery()) println("not deleted") }
                suspend fun e(w: Watcher) { val done = w.delete("k"); println(done) }
                suspend fun f(w: Watcher): Result<Unit> { return w.delete("k") }
                suspend fun g(w: Watcher) { val _ = w.load() }
                suspend fun h() { val _ = store.delete("k") }
                suspend fun i(w: Watcher): Result<Unit> = if (true) w.delete("a") else w.delete("b")
                suspend fun checked(call: suspend () -> Result<Unit>): Result<Unit> = call().onFailure { throw it }
                suspend fun k(w: Watcher) { checked { w.delete("k") } }
                suspend fun throwsOn(w: Watcher) { w.deleteAll(); println() }
                suspend fun last(w: Watcher) { w.deleteAll() }
                suspend fun told(w: Watcher) { runCatching { w.deleteAll() }.onFailure { println(it) } }
                suspend fun inLambda(w: Watcher, go: (suspend () -> Unit) -> Unit) { go { w.deleteAll() } }
                suspend fun wrapped(w: Watcher) { withContext(EmptyCoroutineContext) { w.deleteAll() } }
                suspend fun j(w: Watcher) { val shown = when (w.delete("k").isSuccess) { true -> "ok" else -> "no" }; println(shown) }
                suspend fun both(w: Watcher) { runCatching { w.deleteAll() }.onSuccess { println() }.onFailure { println(it) }; println() }
                suspend fun thenThrown(w: Watcher) { w.delete("k").onSuccess { println() }.getOrThrow(); println() }
                suspend fun mapped(w: Watcher): Result<Int> = w.delete("k").map { 1 }
                suspend fun counted(w: Watcher) { w.clearAll(); println() }
                suspend fun countInLambda(w: Watcher, go: (suspend () -> Unit) -> Unit) { go { w.clearAll() } }
                // A catch that tells, or one only for a cancellation, or a try around a lambda run elsewhere.
                suspend fun caughtAndTold(w: Watcher) { try { w.deleteAll() } catch (e: Exception) { println(e) } }
                suspend fun cancelOnly(w: Watcher) { try { w.deleteAll() } catch (_: kotlinx.coroutines.CancellationException) { } }
                suspend fun elsewhere(w: Watcher, go: (suspend () -> Unit) -> Unit) { try { go { w.deleteAll() } } catch (_: Exception) { } }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
