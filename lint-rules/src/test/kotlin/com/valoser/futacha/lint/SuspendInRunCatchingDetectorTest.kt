package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class SuspendInRunCatchingDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = SuspendInRunCatchingDetector()
    override fun getIssues(): List<Issue> = listOf(SuspendInRunCatchingDetector.ISSUE)

    private val store: TestFile = kotlin(
        """
        package app
        interface Store { suspend fun savePreference(key: String, value: String) }
        class Features(val store: Store)
        fun launchLater(block: suspend () -> Unit) {}
        suspend fun runSuspendCatchingPreservingCancellation(block: suspend () -> Unit): Result<Unit> = Result.success(block())
        """,
    ).indented()

    /** The settings code as it was: a save through a chain of properties, in runCatching inside a launch. */
    fun testASaveThroughAChainIsFound() {
        lint().allowMissingSdk().files(
            store,
            kotlin(
                """
                package app
                suspend fun save(features: Features, value: String) {
                    runCatching { features.store.savePreference("k", value) }.onFailure { println(it) }
                    runCatching { value.let { features.store.savePreference("k", it) } }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(2)
    }

    /** A journal's set-aside deleted inside mapCatching, and a rethrow inside recoverCatching: both catch the cancel. */
    fun testMapCatchingAndRecoverCatchingAreCatchesToo() {
        lint().allowMissingSdk().files(
            store,
            kotlin(
                """
                package app
                suspend fun save(features: Features, value: String) {
                    Result.success(value).mapCatching { features.store.savePreference("k", it) }
                    Result.failure<Unit>(IllegalStateException()).recoverCatching { features.store.savePreference("k", value) }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(2)
    }

    fun testWhatIsNotInTheCatchIsLeft() {
        lint().allowMissingSdk().files(
            store,
            kotlin(
                """
                package app
                suspend fun save(features: Features, value: String) {
                    runSuspendCatchingPreservingCancellation { features.store.savePreference("k", value) }
                    runCatching { value.toInt() }
                    runCatching { launchLater { features.store.savePreference("k", value) } }
                }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
