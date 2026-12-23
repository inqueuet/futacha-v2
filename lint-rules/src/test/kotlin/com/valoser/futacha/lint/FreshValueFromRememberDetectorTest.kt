package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class FreshValueFromRememberDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = FreshValueFromRememberDetector()
    override fun getIssues(): List<Issue> = listOf(FreshValueFromRememberDetector.ISSUE)

    private val compose: TestFile = kotlin(
        """
        package ui
        annotation class Composable
        inline fun <T> remember(vararg keys: Any?, calculation: () -> T): T = calculation()
        interface Saver { fun save(path: String) }
        """,
    ).indented()

    /** A lambda, an object and a reference returned as they are made, in each form of return. */
    fun testFreshValuesAreFound() {
        lint().allowMissingSdk().files(
            compose,
            kotlin(
                """
                package app
                import ui.*
                fun open(path: String) {}
                @Composable
                fun rememberExporter(done: (Boolean) -> Unit): (String) -> Unit {
                    val waiting = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
                    return { path -> waiting[0] = done; println(path) }
                }
                @Composable
                fun rememberSaver(): Saver = object : Saver { override fun save(path: String) {} }
                @Composable
                fun rememberOpener(): (String) -> Unit {
                    println("made")
                    return ::open
                }
                """,
            ).indented(),
        ).run().expectErrorCount(3)
    }

    /** A remembered value, a lambda's own return, a function not named remember…, and one not composable are left. */
    fun testKeptValuesAreLeft() {
        lint().allowMissingSdk().files(
            compose,
            kotlin(
                """
                package app
                import ui.*
                @Composable
                fun rememberExporter(done: (Boolean) -> Unit): (String) -> Unit {
                    val waiting = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
                    return remember(waiting) { { path: String -> listOf(1).forEach { if (it > 0) return@forEach }; println(path) } }
                }
                @Composable
                fun rememberSaver(): Saver = remember { object : Saver { override fun save(path: String) {} } }
                @Composable
                fun exporter(): (String) -> Unit = { println(it) }
                fun rememberLater(): (String) -> Unit = { println(it) }
                @Composable
                fun rememberedCount(): Int = 1
                """,
            ).indented(),
        ).run().expectClean()
    }
}
