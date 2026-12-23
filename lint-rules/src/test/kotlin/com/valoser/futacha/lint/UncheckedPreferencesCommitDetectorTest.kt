package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class UncheckedPreferencesCommitDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = UncheckedPreferencesCommitDetector()
    override fun getIssues(): List<Issue> = listOf(UncheckedPreferencesCommitDetector.ISSUE)

    private val preferences: TestFile = java(
        """
        package android.content;
        public interface SharedPreferences {
            interface Editor {
                Editor putInt(String key, int value);
                boolean commit();
                void apply();
            }
            Editor edit();
            int getInt(String key, int fallback);
        }
        """,
    ).indented()

    private val ktx: TestFile = kotlin(
        """
        @file:JvmName("SharedPreferencesKt")
        package androidx.core.content
        import android.content.SharedPreferences
        inline fun SharedPreferences.edit(commit: Boolean = false, action: SharedPreferences.Editor.() -> Unit): Unit = TODO()
        """,
    ).indented()

    /** The code as it was: the id's commit inside edit(commit = true), a dropped commit, and one in a block. */
    fun testEveryCommitWhoseAnswerIsDroppedIsFound() {
        lint().allowMissingSdk().files(
            preferences, ktx,
            kotlin(
                """
                package app
                import android.content.SharedPreferences
                import androidx.core.content.edit
                fun keep(prefs: SharedPreferences, id: Int, now: Boolean) {
                    prefs.edit(commit = true) { putInt("id", id) }
                    prefs.edit(commit = now) { putInt("id", id) }
                    prefs.edit(now) { putInt("id", id) }
                    prefs.edit().putInt("id", id).commit()
                    if (id > 0) { (prefs.edit().putInt("id", id)).commit() }
                    if (id > 1) prefs.edit().putInt("id", id).commit() else prefs.edit().commit()
                    when (id) { 2 -> prefs.edit().commit(); else -> {} }
                }
                fun later(prefs: SharedPreferences, go: (() -> Unit) -> Unit, id: Int) {
                    go { prefs.edit().putInt("id", id).commit() }
                    prefs.edit().apply { putInt("id", id); commit() }
                    run { prefs.edit().commit() }
                }
                """,
            ).indented(),
        ).run().expectErrorCount(11)
    }

    fun testACommitWhoseAnswerIsReadIsFine() {
        lint().allowMissingSdk().files(
            preferences, ktx,
            kotlin(
                """
                package app
                import android.content.SharedPreferences
                import androidx.core.content.edit
                fun keep(prefs: SharedPreferences, id: Int): Boolean {
                    check(prefs.edit().putInt("id", id).commit()) { "not kept" }
                    val kept = prefs.edit().putInt("id", id).commit()
                    val _ = prefs.edit().putInt("seen", id).commit() // a hint only: the next start works it out again
                    prefs.edit { putInt("id", id) }
                    prefs.edit(commit = false) { putInt("id", id) }
                    val answer = runCatching { prefs.edit().putInt("id", id).commit() }
                    val either = if (id > 0) prefs.edit().commit() else false
                    val chosen = when (id) { 1 -> { prefs.edit().commit() } else -> true }
                    check(either && chosen)
                    return kept && answer.getOrDefault(false) && prefs.edit().putInt("id", id).commit()
                }
                fun asked(prefs: SharedPreferences, read: (() -> Boolean) -> Boolean): Boolean =
                    read { prefs.edit().commit() } && run { prefs.edit().commit() }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
