package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class WorkOutlivingTheScreenDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = WorkOutlivingTheScreenDetector()
    override fun getIssues(): List<Issue> = listOf(WorkOutlivingTheScreenDetector.ISSUE)

    private val stubs: TestFile = kotlin(
        """
        package kotlinx.coroutines
        interface Job
        interface CoroutineScope
        fun CoroutineScope.launch(block: suspend CoroutineScope.() -> Unit): Job = TODO()
        """,
    ).indented()

    private val parts: TestFile = kotlin(
        """
        package com.valoser.futacha.shared.util
        annotation class OutlivesTheScreen
        """,
    ).indented()

    private val lasting: TestFile = kotlin(
        """
        package com.valoser.futacha.shared.ui
        import kotlinx.coroutines.*
        class LastingWork(val asScope: CoroutineScope) {
            fun launch(block: suspend CoroutineScope.() -> Unit): Job = TODO()
            fun launchAlwaysCleaning(cleanUp: (Job) -> Unit, block: suspend CoroutineScope.() -> Unit): Job = TODO()
        }
        """,
    ).indented()

    private val store: TestFile = kotlin(
        """
        package app.store
        import com.valoser.futacha.shared.util.OutlivesTheScreen
        class Store { @OutlivesTheScreen suspend fun save(value: String) {} }
        fun CoroutineScope2.launchAction(block: suspend () -> Unit) {}
        class CoroutineScope2
        class Work { fun run(@OutlivesTheScreen block: suspend () -> Unit) {} }
        class Deps(@OutlivesTheScreen val runSave: suspend (String) -> Unit = Store()::save)
        """,
    ).indented()

    /** The old forms: a save on the screen's scope, a reference handed to it, a helper of the screen that is not marked. */
    fun testASaveOnTheScreensScopeIsFound() {
        lint().allowMissingSdk().files(
            stubs, parts, lasting, store,
            kotlin(
                "src/app/ui/Screen.kt",
                """
                package app.ui
                import kotlinx.coroutines.*
                import app.store.Store
                fun onTap(screen: CoroutineScope, store: Store) { screen.launch { store.save("a") } }
                fun handed(store: Store): suspend (String) -> Unit = store::save
                suspend fun helper(store: Store) { store.save("b") }
                fun throughADependency(screen: CoroutineScope, deps: app.store.Deps) { screen.launch { deps.runSave("e") } }
                fun locals(screen: CoroutineScope, store: Store) {
                    suspend fun send() { store.save("f") }
                    fun runRemote(label: String, block: suspend () -> Unit) { screen.launch { block() } }
                    runRemote("x") { store.save("g") }
                }
                // A launch on the screen's scope inside lasting work: the nearest decides.
                fun relaunched(lasting: com.valoser.futacha.shared.ui.LastingWork, screen: CoroutineScope, store: Store) {
                    lasting.launch { screen.launch { store.save("h") } }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(7)
    }

    fun testASaveOnLastingWorkIsLeft() {
        lint().allowMissingSdk().files(
            stubs, parts, lasting, store,
            kotlin(
                "src/app/ui/Screen.kt",
                """
                package app.ui
                import kotlinx.coroutines.*
                import app.store.*
                import com.valoser.futacha.shared.ui.LastingWork
                import com.valoser.futacha.shared.util.OutlivesTheScreen
                fun onTap(lasting: LastingWork, store: Store) { lasting.launch { store.save("a") } }
                fun onTapCleaning(lasting: LastingWork, store: Store) { lasting.launchAlwaysCleaning(cleanUp = {}) { store.save("a") } }
                fun onTapHelper(lasting: LastingWork, store: Store) { lasting.asScope.launch { store.save("a") } }
                fun onTapInner(lasting: LastingWork, store: Store) { lasting.launch { launch { store.save("a") }; this.launch { store.save("a") } } }
                fun given(work: Work, store: Store) { work.run { store.save("c") } }
                @OutlivesTheScreen suspend fun helper(store: Store) { store.save("b") }
                fun throughADependency(lasting: LastingWork, deps: Deps) { lasting.launch { deps.runSave("e") } }
                fun locals(lasting: LastingWork, store: Store) {
                    @OutlivesTheScreen suspend fun send() { store.save("f") }
                    fun runRemote(label: String, @OutlivesTheScreen block: suspend () -> Unit) { lasting.launch { block() } }
                    runRemote("x") { store.save("g") }
                    runRemote(label = "y", block = { send() })
                }
                """,
            ).indented(),
            // Outside the screens' code (a repository, a worker) the rule does not apply.
            kotlin(
                "src/app/repo/Worker.kt",
                """
                package app.repo
                import app.store.Store
                suspend fun work(store: Store) { store.save("d") }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
