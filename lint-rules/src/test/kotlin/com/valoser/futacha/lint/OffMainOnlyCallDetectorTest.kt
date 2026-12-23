package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class OffMainOnlyCallDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = OffMainOnlyCallDetector()
    override fun getIssues(): List<Issue> = listOf(OffMainOnlyCallDetector.ISSUE)

    private val stubs: TestFile = kotlin(
        """
        package kotlinx.coroutines
        import kotlin.coroutines.CoroutineContext
        interface CoroutineScope { }
        interface Job
        object Dispatchers { val IO: CoroutineContext = TODO(); val Main: CoroutineContext = TODO(); val Default: CoroutineContext = TODO() }
        suspend fun <T> withContext(context: CoroutineContext, block: suspend CoroutineScope.() -> T): T = TODO()
        fun CoroutineScope.launch(context: CoroutineContext = TODO(), block: suspend CoroutineScope.() -> Unit): Job = TODO()
        """,
    ).indented()

    private val flows: TestFile = kotlin(
        """
        package kotlinx.coroutines.flow
        import kotlin.coroutines.CoroutineContext
        interface Flow<out T>
        fun <T, R> Flow<T>.map(transform: suspend (T) -> R): Flow<R> = TODO()
        fun <T> Flow<T>.flowOn(context: CoroutineContext): Flow<T> = TODO()
        """,
    ).indented()

    private val mark: TestFile = kotlin(
        """
        package com.valoser.futacha.shared.util
        annotation class OffMainOnly
        """,
    ).indented()

    private val heavy: TestFile = kotlin(
        """
        package app
        import com.valoser.futacha.shared.util.OffMainOnly
        @OffMainOnly fun decodeAll(raw: String): List<String> = raw.split(",")
        class Picked { @OffMainOnly fun discard() {} }
        """,
    ).indented()

    /** The forms of the old code: in a screen's scope, a suspend function that does not switch, a flow without flowOn. */
    fun testEveryCallThatMayRunOnTheMainThreadIsFound() {
        lint().allowMissingSdk().files(
            stubs, flows, mark, heavy,
            kotlin(
                """
                package app
                import kotlinx.coroutines.*
                import kotlinx.coroutines.flow.*
                fun onTap(scope: CoroutineScope, raw: String) { scope.launch { decodeAll(raw) } }
                suspend fun read(raw: String) = decodeAll(raw)
                fun watch(rows: Flow<String>) = rows.map { decodeAll(it) }
                fun watchOnMain(rows: Flow<String>) = rows.map { decodeAll(it) }.flowOn(Dispatchers.Main)
                suspend fun drop(picked: List<Picked>) = withContext(Dispatchers.Main) { picked.forEach(Picked::discard) }
                suspend fun <T> plain(block: (String) -> T): T = block("")
                suspend fun boards() = plain { raw -> decodeAll(raw) }
                // A switch back inside a background one: the nearest decides.
                suspend fun back(raw: String) = withContext(Dispatchers.IO) { withContext(Dispatchers.Main) { decodeAll(raw) } }
                suspend fun onTheScreen(screen: CoroutineScope, raw: String) = withContext(Dispatchers.IO) { screen.launch { decodeAll(raw) } }
                class View { fun post(action: () -> Unit): Boolean = true }
                suspend fun posted(view: View, raw: String) = withContext(Dispatchers.IO) { view.post { decodeAll(raw) } }
                """,
            ).indented(),
        ).run().expectErrorCount(9)
    }

    fun testCallsOffTheMainThreadAreLeft() {
        lint().allowMissingSdk().files(
            stubs, flows, mark, heavy,
            kotlin(
                """
                package app
                import com.valoser.futacha.shared.util.OffMainOnly
                import kotlinx.coroutines.*
                import kotlinx.coroutines.flow.*
                fun onTap(scope: CoroutineScope, raw: String) { scope.launch(Dispatchers.IO) { decodeAll(raw) } }
                suspend fun read(raw: String) = withContext(Dispatchers.Default) { decodeAll(raw) }
                fun watch(rows: Flow<String>) = rows.map { decodeAll(it) }.flowOn(Dispatchers.Default)
                suspend fun drop(picked: List<Picked>) = withContext(Dispatchers.IO) { picked.forEach(Picked::discard) }
                @OffMainOnly fun decodeTwice(raw: String) = decodeAll(raw) + decodeAll(raw)
                // A launch on the block's own scope keeps the background dispatcher around it.
                suspend fun inner(raw: String) = withContext(Dispatchers.IO) { launch { decodeAll(raw) }; this.launch { decodeAll(raw) } }
                class Store {
                    suspend fun <T> locked(@OffMainOnly block: (String) -> T): T = withContext(Dispatchers.IO) { block("") }
                    suspend fun boards() = locked { raw -> decodeAll(raw) }
                }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
