package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class FailureReadOnlyOnSuccessDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = FailureReadOnlyOnSuccessDetector()
    override fun getIssues(): List<Issue> = listOf(FailureReadOnlyOnSuccessDetector.ISSUE)

    /** Every way the settings switches (and their likes) read a save only on success. */
    fun testAFailureReadByNothingIsFound() {
        lint().allowMissingSdk().files(
            kotlin(
                """
                package app
                fun save(): Result<Unit> = Result.success(Unit)
                var shown = false
                fun a() { runCatching { save() }.onSuccess { shown = true } }
                fun b() { save().onSuccess { shown = true }; println() }
                fun c() { (save().onSuccess { shown = true }) }
                fun d() { save().onSuccess { shown = true }.onSuccess { println() } }
                fun e(go: (() -> Unit) -> Unit) { go { save().onSuccess { shown = true } } }
                fun f() { save().map { 1 }.onSuccess { println(it) } }
                fun <T> withLock(block: () -> T): T = block()
                fun <T> run(block: () -> T): T = block()
                fun g() { withLock { save().onSuccess { shown = true } } }
                fun h() { run { runCatching { save() }.onSuccess { shown = true } } }
                """,
            ).indented(),
        ).run().expectErrorCount(8)
    }

    fun testAFailureReadOrGivenUpInWordsIsNotFound() {
        lint().allowMissingSdk().files(
            kotlin(
                """
                package app
                fun save(): Result<Unit> = Result.success(Unit)
                var shown = false
                fun a() { save().onSuccess { shown = true }.onFailure { println(it) } }
                fun b() { save().onFailure { println(it) }.onSuccess { shown = true } }
                fun c() { save().onSuccess { shown = true }.getOrThrow() }
                fun d(): Result<Unit> = save().onSuccess { shown = true }
                fun e() { val kept = save().onSuccess { shown = true }; println(kept) }
                fun f() { val _ = save().onSuccess { shown = true } }
                fun g(): Boolean = save().onSuccess { shown = true }.isFailure
                fun h(): Int = save().onSuccess { shown = true }.fold({ 1 }, { 0 })
                class Callbacks { fun onSuccess(block: () -> Unit) = block() }
                fun i(c: Callbacks) { c.onSuccess { shown = true } }
                fun <T> withLock(block: () -> T): T = block()
                fun j(): Result<Unit> = withLock { save().onSuccess { shown = true } }
                fun <T, R> List<T>.mapEach(block: (T) -> R): List<R> = map(block)
                fun k(all: List<Int>) = all.mapEach { save().onSuccess { shown = true } }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
