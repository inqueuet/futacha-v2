package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class RawTextCutDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = RawTextCutDetector()
    override fun getIssues(): List<Issue> = listOf(RawTextCutDetector.ISSUE)

    /** The code as it was: a title, a body's end and an id cut raw (the watch alert's thread id and board URL). */
    fun testRawCutsOfATextAreFound() {
        lint().allowMissingSdk().files(
            kotlin(
                """
                package app
                fun title(text: String) = text.take(24)
                fun tail(text: String?) = text?.takeLast(3)
                fun id(id: String, url: String) = id.trim().take(64) + url.substring(0, 2048)
                fun chars(text: CharSequence) = text.take(5)
                """,
            ).indented(),
        ).run().expectErrorCount(5)
    }

    fun testListsAndCutsAtAFoundPositionAreNotCuts() {
        lint().allowMissingSdk().files(
            kotlin(
                """
                package app
                fun items(list: List<Int>) = list.take(3) + list.takeLast(1) + list.asSequence().take(2).toList()
                fun before(text: String) = text.substring(0, text.indexOf(':'))
                fun beforeLast(text: String): String {
                    val at = text.lastIndexOf('/')
                    return text.substring(0, at)
                }
                fun middle(text: String) = text.substring(2, 5)
                fun afterSeparator(text: String): String {
                    val separator = text.lastIndexOf('/')
                    return if (separator >= 0) text.substring(0, separator + 1) else text
                }
                fun window(text: String): String {
                    var start = 0
                    val parts = mutableListOf<String>()
                    while (start < text.length) { parts += text.substring(start, minOf(text.length, start + 4)); start += 4 }
                    return parts.joinToString()
                }
                """,
            ).indented(),
        ).run().expectClean()
    }

    fun testTheSharedCutItselfMayCut() {
        lint().allowMissingSdk().files(
            kotlin(
                "src/com/valoser/futacha/shared/util/TextCut.kt",
                """
                package com.valoser.futacha.shared.util
                fun cutText(text: String, maxUnits: Int): String = text.substring(0, maxUnits)
                """,
            ).indented(),
        ).run().expectClean()
    }
}
