package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class PreferencesCommitOutsideItsPartTest : LintDetectorTest() {
    override fun getDetector(): Detector = UncheckedPreferencesCommitDetector()
    override fun getIssues(): List<Issue> = listOf(UncheckedPreferencesCommitDetector.OUTSIDE_ITS_PART)

    private val preferences: TestFile = java(
        """
        package android.content;
        public interface SharedPreferences {
            interface Editor {
                Editor putInt(String key, int value);
                boolean commit();
            }
            Editor edit();
        }
        """,
    ).indented()

    /** The code as it was: the watch and the mode switch committed themselves and read back after a false answer. */
    fun testACommitOutsideThePartIsFoundHoweverItsAnswerIsRead() {
        lint().allowMissingSdk().files(
            preferences,
            kotlin(
                """
                package app
                import android.content.SharedPreferences
                fun keep(prefs: SharedPreferences, id: Int): Boolean {
                    check(prefs.edit().putInt("id", id).commit()) { "not kept" }
                    return prefs.edit().putInt("id", id).commit() || prefs.edit().commit()
                }
                """,
            ).indented(),
        ).run().expectErrorCount(3)
    }

    fun testThePartItselfMayCommit() {
        lint().allowMissingSdk().files(
            preferences,
            kotlin(
                "src/com/valoser/futacha/shared/util/PreferencesCommit.kt",
                """
                package com.valoser.futacha.shared.util
                import android.content.SharedPreferences
                fun SharedPreferences.commitEdits(edits: SharedPreferences.Editor.() -> Unit): Boolean {
                    val editor = edit()
                    editor.edits()
                    return editor.commit()
                }
                """,
            ).indented(),
        ).run().expectClean()
    }

    /** A file of the part's name in another package is not the part. */
    fun testAFileOfTheSameNameElsewhereIsNotThePart() {
        lint().allowMissingSdk().files(
            preferences,
            kotlin(
                "src/app/PreferencesCommit.kt",
                """
                package app
                import android.content.SharedPreferences
                fun SharedPreferences.save(id: Int): Boolean = edit().putInt("id", id).commit()
                """,
            ).indented(),
        ).run().expectErrorCount(1)
    }
}
