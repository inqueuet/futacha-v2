package com.valoser.futacha.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest
import com.android.tools.lint.detector.api.Detector
import com.android.tools.lint.detector.api.Issue

class CutFieldEditDetectorTest : LintDetectorTest() {
    override fun getDetector(): Detector = CutFieldEditDetector()
    override fun getIssues(): List<Issue> = listOf(CutFieldEditDetector.ISSUE)

    private val parts = kotlin(
        """
        package app
        fun CharSequence.cutText(max: Int): String = toString()
        fun String.futaberTakeChars(max: Int): String = cutText(max)
        fun normalizeKey(raw: String): String = raw.filter { it.isLetterOrDigit() }.cutText(8)
        fun twoDeep(raw: String): String = normalizeKey(raw.trim())
        fun fieldEdit(previous: String, edited: String, max: Int): String = edited
        fun searchWordEdit(edited: String, max: Int): String = edited.cutText(max)
        fun keepOnlyLetters(raw: String): String = raw.filter { it.isLetter() }
        fun TextField(value: String, onValueChange: (String) -> Unit, label: String = "") {}
        fun rememberInput(text: String, onTextChange: (String) -> Unit) {}
        fun NgRow(input: String, onInput: (String) -> Unit) {}
        fun Search(query: String, onQueryChanged: (String) -> Unit) {}
        fun forEachWord(words: List<String>, action: (String) -> Unit) {}
        """,
    ).indented()

    /** Named, by place, behind an if, through another function (one or two calls deep) and handed on to another handler. */
    fun testACutInAHandlerIsFound() {
        lint().allowMissingSdk().files(
            parts,
            kotlin(
                """
                package app
                var key = ""
                var url = ""
                var editable = true
                fun a() { TextField(key, onValueChange = { key = it.cutText(1024) }) }
                fun b() { TextField(key, { key = it.cutText(1024) }) }
                fun c() { rememberInput(url) { if (editable) url = it.cutText(300) } }
                fun d() { TextField(key, { key = it.futaberTakeChars(20) }) }
                fun e(onKeyChange: (String) -> Unit) { TextField(key, { onKeyChange(it.cutText(8)) }) }
                fun later(block: () -> Unit) = block()
                fun f() { TextField(key, onValueChange = { text -> later { key = text.cutText(256) } }) }
                fun g() { TextField(key, { text -> text.let { key = it.cutText(256) } }) }
                fun h() { TextField(key, { key = normalizeKey(it) }) }
                fun i() { TextField(key, { key = twoDeep(it) }) }
                fun j() { NgRow(key, { key = it.cutText(32) }) }
                fun k() { Search(key) { key = it.cutText(32) } }
                """,
            ).indented(),
        ).run().expectErrorCount(11)
    }

    fun testARefusedEditASearchWordAndOtherLambdasAreNotFound() {
        lint().allowMissingSdk().files(
            parts,
            kotlin(
                """
                package app
                var key = ""
                var query = ""
                fun a() { TextField(key, { key = fieldEdit(key, it, 1024) }) }
                fun b() { TextField(query, { query = searchWordEdit(it, 200) }) }
                fun c(words: List<String>) { forEachWord(words) { println(it.cutText(10)) } }
                fun d() { println(key.cutText(10)) }
                fun e() { TextField(key, { key = fieldEdit(key, keepOnlyLetters(it), 8) }) }
                """,
            ).indented(),
        ).run().expectClean()
    }
}
