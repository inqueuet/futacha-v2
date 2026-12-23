package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.checks.infrastructure.TestMode
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class OpenedValueOfAWaitDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = OpenedValueOfAWaitDetector()
    override fun getIssues(): List<Issue> = listOf(OpenedValueOfAWaitDetector.ISSUE)

    private val coroutines: TestFile = kotlin(
        """
        package kotlinx.coroutines
        import kotlin.coroutines.CoroutineContext
        interface CoroutineScope
        suspend fun <T> withContext(context: CoroutineContext, block: suspend CoroutineScope.() -> T): T = TODO()
        suspend fun <T> runInterruptible(context: CoroutineContext = TODO(), block: () -> T): T = TODO()
        suspend fun <T> withTimeout(timeMillis: Long, block: suspend CoroutineScope.() -> T): T = TODO()
        suspend fun <T> withTimeoutOrNull(timeMillis: Long, block: suspend CoroutineScope.() -> T): T? = TODO()
        suspend fun <R> coroutineScope(block: suspend CoroutineScope.() -> R): R = TODO()
        interface Deferred<out T> { suspend fun await(): T }
        suspend fun <T> Collection<Deferred<T>>.awaitAll(): List<T> = TODO()
        """,
    ).indented()

    private val kept: TestFile = kotlin(
        "src/com/valoser/futacha/shared/util/KeepOpened.kt",
        """
        package com.valoser.futacha.shared.util
        class KeptOpening<T : Any> { fun keep(opened: T): T = opened }
        suspend fun <T : Any> keepOpened(close: suspend (T) -> Unit, open: suspend KeptOpening<T>.() -> T?): T? = TODO()
        """,
    ).indented()

    /** The six openings of the old code, named or not open...(): a stream, a descriptor, a provider's stream. */
    fun testEveryWaitWhoseValueMustBeClosedIsFound() {
        lint().allowMissingSdk().files(
            coroutines, kept,
            kotlin(
                """
                package app
                import java.io.File
                import java.io.InputStream
                import java.io.Closeable
                import kotlin.coroutines.EmptyCoroutineContext
                import kotlinx.coroutines.*
                class Handle : Closeable { override fun close() {} }
                fun handleFor(file: File): Handle = Handle()
                suspend fun reader(file: File): Handle = withContext(EmptyCoroutineContext) { handleFor(file) }
                suspend fun read(file: File): InputStream = runInterruptible { file.inputStream() }
                suspend fun limited(file: File): InputStream? = withTimeoutOrNull(5) { file.inputStream() }
                suspend fun scoped(file: File): InputStream = coroutineScope { file.inputStream() }
                suspend fun timed(file: File): Handle = withTimeout(5) { Handle() }
                """,
            ).indented(),
        )
            // Lint's type-alias mode also rewrites the stand-in waits' own `T` return into an alias of an unbound T, which
            // no real kotlinx.coroutines wait has; their type is then unknown in that mode only.
            .skipTestModes(TestMode.TYPE_ALIAS)
            .run().expectErrorCount(5)
    }

    fun testKeptOpeningsAndOtherValuesAreNotFound() {
        lint().allowMissingSdk().files(
            coroutines, kept,
            kotlin(
                """
                package app
                import java.io.File
                import java.io.InputStream
                import kotlin.coroutines.EmptyCoroutineContext
                import kotlinx.coroutines.*
                import com.valoser.futacha.shared.util.keepOpened
                suspend fun kept(file: File): InputStream? =
                    keepOpened<InputStream>(close = { it.close() }) { runInterruptible { keep(file.inputStream()) } }
                suspend fun bytes(file: File): ByteArray = withContext(EmptyCoroutineContext) { file.readBytes() }
                suspend fun used(file: File): Int = runInterruptible { file.inputStream().use { it.read() } }
                suspend fun counted(opening: Deferred<Int>): Int = opening.await()
                suspend fun results(file: File): Result<Int> = withContext(EmptyCoroutineContext) { runCatching { 1 } }
                """,
            ).indented(),
        ).run().expectClean()
    }

    /** The forms the first check missed: another coroutine's value awaited, and a value to close inside a wrapper. */
    fun testAwaitsAndWrappedValuesAreFound() {
        lint().allowMissingSdk().files(
            coroutines, kept,
            kotlin(
                """
                package app
                import java.io.File
                import java.io.InputStream
                import kotlin.coroutines.EmptyCoroutineContext
                import kotlinx.coroutines.*
                suspend fun awaited(opening: Deferred<InputStream>): InputStream = opening.await()
                suspend fun all(openings: List<Deferred<InputStream>>): List<InputStream> = openings.awaitAll()
                suspend fun wrapped(file: File): Result<InputStream> =
                    withContext(EmptyCoroutineContext) { runCatching { file.inputStream() } }
                suspend fun paired(file: File): Pair<InputStream, Int> = runInterruptible { file.inputStream() to 1 }
                """,
            ).indented(),
        ).skipTestModes(TestMode.TYPE_ALIAS).run().expectErrorCount(4)
    }

    /** A function named keepOpened that is not the real one exempts nothing. */
    fun testOnlyTheRealKeepOpenedExempts() {
        lint().allowMissingSdk().files(
            coroutines, kept,
            kotlin(
                """
                package app
                import java.io.File
                import java.io.InputStream
                import kotlinx.coroutines.*
                suspend fun <T : Any> keepOpened(open: suspend () -> T?): T? = open()
                suspend fun lookalike(file: File): InputStream? = keepOpened { runInterruptible { file.inputStream() } }
                """,
            ).indented(),
        ).skipTestModes(TestMode.TYPE_ALIAS).run().expectErrorCount(1)
    }
}
