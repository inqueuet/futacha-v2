package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class CollectWhileStoppedDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = CollectWhileStoppedDetector()
    override fun getIssues(): List<Issue> = listOf(CollectWhileStoppedDetector.ISSUE)

    private val stubs: TestFile = kotlin(
        """
        package app
        interface Flow<T> { suspend fun collect(action: suspend (T) -> Unit) }
        suspend fun <T> Flow<T>.collectLatest(action: suspend (T) -> Unit) {}
        fun <T> Flow<T>.flowWithLifecycle(lifecycle: Lifecycle): Flow<T> = this
        fun <T> snapshotFlow(block: () -> T): Flow<T> = TODO()
        class Lifecycle
        suspend fun Lifecycle.repeatOnLifecycle(block: suspend () -> Unit) {}
        fun LaunchedEffect(key: Any?, block: suspend () -> Unit) {}
        class Store { val history: Flow<List<String>> = TODO(); val ngWords: Flow<List<String>>? = null }
        fun <T, R> Flow<T>.map(transform: suspend (T) -> R): Flow<R> = TODO()
        fun <T, R> Flow<T>.flatMapLatest(transform: suspend (T) -> Flow<R>): Flow<R> = TODO()
        fun <A, B, R> Flow<A>.combine(other: Flow<B>, transform: suspend (A, B) -> R): Flow<R> = TODO()
        fun launch(block: suspend () -> Unit) {}
        """,
    ).indented()

    /** The toshiaki history and NG mirrors as they were: collected while the app was in the background. */
    fun testAStoreCollectedByAnEffectIsFound() {
        lint().allowMissingSdk().files(
            stubs,
            kotlin(
                """
                package app
                fun f(store: Store, stateStore: Store?, lifecycle: Lifecycle) {
                    LaunchedEffect(store) { store.history.collect { } }
                    LaunchedEffect(stateStore) { launch { stateStore?.ngWords?.collect { } } }
                    LaunchedEffect(store) { store.history.collectLatest { } }
                    // A source or a gate before a step that brings in another flow, or a word only in the chain's text.
                    LaunchedEffect(store) { snapshotFlow { 1 }.flatMapLatest { store.history }.collect { } }
                    LaunchedEffect(store) { store.history.flowWithLifecycle(lifecycle).combine(store.history) { a, _ -> a }.collect { } }
                    LaunchedEffect(store) { store.history.map { snapshotFlow { it } }.collect { } }
                    val interactions = store.history
                    LaunchedEffect(store) { interactions.map { it }.collect { } }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(7)
    }

    fun testScreenStateAGateAndCodeOutsideAnEffectAreLeft() {
        lint().allowMissingSdk().files(
            stubs,
            kotlin(
                """
                package app
                suspend fun f(store: Store, lifecycle: Lifecycle, shown: () -> Int) {
                    LaunchedEffect(store) { snapshotFlow { shown() }.collect { } }
                    LaunchedEffect(store) { store.history.flowWithLifecycle(lifecycle).collect { } }
                    LaunchedEffect(store) { lifecycle.repeatOnLifecycle { store.history.collect { } } }
                    LaunchedEffect(store) { store.history.flowWithLifecycle(lifecycle).map { it.size }.collect { } }
                    LaunchedEffect(store) { snapshotFlow { shown() }.map { it + 1 }.collect { } }
                    LaunchedEffect(store) { snapshotFlow { shown() }.flatMapLatest { store.history }.flowWithLifecycle(lifecycle).collect { } }
                    store.history.collect { }
                }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
