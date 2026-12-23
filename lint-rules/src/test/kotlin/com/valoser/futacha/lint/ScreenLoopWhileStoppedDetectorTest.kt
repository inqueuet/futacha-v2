package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class ScreenLoopWhileStoppedDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = ScreenLoopWhileStoppedDetector()
    override fun getIssues(): List<Issue> = listOf(ScreenLoopWhileStoppedDetector.ISSUE)

    private val compose: TestFile = kotlin(
        """
        package ui
        interface Scope { val isActive: Boolean }
        fun LaunchedEffect(vararg keys: Any?, block: suspend Scope.() -> Unit) {}
        class Holder<T>(var value: T)
        fun <T> produceState(initialValue: T, vararg keys: Any?, producer: suspend Holder<T>.() -> Unit): Holder<T> = Holder(initialValue)
        suspend fun delay(millis: Long) {}
        class Shown { suspend fun awaitShown() {} }
        suspend fun awaitShown() {}
        """,
    ).indented()

    /**
     * The forms the text check missed and the earlier ones: a guard with &&, an awaitShown inside an if, a loop without
     * braces, `delay (1)` with a space, a do-while and a for, a guard after the loop, a guard on a key that is not one.
     */
    fun testEveryLoopThatKeepsRunningIsFound() {
        lint().allowMissingSdk().files(
            compose,
            kotlin(
                """
                package app
                import ui.*
                fun screen(shown: Boolean, enabled: Boolean, s: Shown, other: Boolean, foreground: Boolean) {
                    LaunchedEffect(shown, enabled) { if (!shown && enabled) return@LaunchedEffect; while (true) { delay(1) } }
                    LaunchedEffect(enabled) { while (true) { if (enabled) s.awaitShown(); delay(1) } }
                    LaunchedEffect(Unit) { while (true) delay(1) }
                    LaunchedEffect(Unit) { while (true) { delay (1) } }
                    LaunchedEffect(Unit) { do { delay(1) } while (true) }
                    LaunchedEffect(Unit) { for (i in 0..10) { delay(1) } }
                    LaunchedEffect(shown) { while (true) { delay(1) }; if (!shown) return@LaunchedEffect }
                    LaunchedEffect(other) { if (!shown) return@LaunchedEffect; while (true) { delay(1) } }
                    LaunchedEffect(foreground) { if (!other) return@LaunchedEffect; while (true) { delay(1) } }
                    val v = produceState(0, enabled) { while (true) { delay(5); value++ } }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(10)
    }

    /** The forms that stop with the screen, and loops that do not wait. */
    fun testLoopsThatStopWithTheScreenAreLeft() {
        lint().allowMissingSdk().files(
            compose,
            kotlin(
                """
                package app
                import ui.*
                fun screen(shown: Boolean, enabled: Boolean, s: Shown, foreground: Boolean, more: () -> Boolean) {
                    LaunchedEffect(shown, enabled) { if (!shown || !enabled) return@LaunchedEffect; while (true) { delay(1) } }
                    LaunchedEffect(foreground) { if (!foreground) { return@LaunchedEffect }; while (true) { delay(1) } }
                    LaunchedEffect(enabled) { while (true) { s.awaitShown(); delay(1) } }
                    LaunchedEffect(enabled) { while (isActive) { awaitShown(); if (enabled) delay(1) } }
                    LaunchedEffect(Unit) { while (more()) { } }
                    val v = produceState(0, shown) { if (!shown) return@produceState; while (true) { delay(5); value++ } }
                    @Suppress("ScreenLoopWhileStopped") // a deadline that must pass in the background too
                    LaunchedEffect(Unit) { while (true) { delay(1) } }
                }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
