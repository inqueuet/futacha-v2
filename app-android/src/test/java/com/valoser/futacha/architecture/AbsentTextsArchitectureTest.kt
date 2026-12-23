package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * "This is not on the screen" is checked about something that could be there. Tests went on asking that a tag or a text
 * be absent long after the app had renamed or removed it (a badge, a button's old words): the check held whatever was
 * shown. So every tag or text a Compose test wants absent stands in the app's code (a number in it may be filled in
 * there), or in the test's own data.
 */
class AbsentTextsArchitectureTest {
    private val absence = Regex("""assertDoesNotExist|assertIsNotDisplayed|assertCountEquals\(0\)|\.isEmpty\(\)|\.size == 0\b""")
    private val looked = Regex("""(?:on(?:All)?Nodes?With(?:Tag|Text|ContentDescription)|has(?:TestTag|Text|ContentDescription))\(\s*"((?:[^"\\${'$'}]|\\.)*)"""")

    /** Without the lines that are only a comment: an old name often stays in the story told there. */
    private fun withoutCommentLines(text: String): String = text.lineSequence()
        .filterNot { line -> line.trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") } }.joinToString("\n")

    private fun canStandIn(text: String, code: String, names: String = code): Boolean {
        if (text in code) return true
        // A number the code fills in: 「成功0件」 of 「成功${'$'}{saved}件」.
        val numbers = Regex("""\d+""")
        if (numbers.containsMatchIn(text)) {
            val pieces = text.split(numbers)
            val filled = pieces.joinToString("""(?:\d+|\${'$'}\{[^}\n]*\}|\${'$'}\w+)""") { Regex.escape(it) }
            if (pieces.any { it.length > 1 } && Regex(filled).containsMatchIn(code)) return true
        }
        // The rest filled in at its end or its start: "compat-setting-" + a key, a count + 「件のレス」. What stands in the code is
        // at least half of it: 「スレッド」 before any number would do for every sentence that begins with that word.
        // A tag whose rest is a name the code or the test's data holds: "compat-setting-" + "controlCommonNgApply".
        if ((4..text.length - 6).any { text.substring(0, it) + "${'$'}" in code && Regex("\\b" + Regex.escape(text.substring(it)) + "\\b").containsMatchIn(names) }) return true
        val half = (text.length + 1) / 2
        return (text.length - 1 downTo maxOf(4, half)).any { text.substring(0, it) + "${'$'}" in code } ||
            (1..text.length - maxOf(3, half)).any { "}" + text.substring(it) in code }
    }

    private fun aboutNothing(app: String, tests: Map<String, String>): List<String> = tests.flatMap { (path, text) ->
        val lines = withoutCommentLines(text).lines()
        val asked = lines.filter { absence.containsMatchIn(it) }
        val ownData by lazy { lines.filterNot { absence.containsMatchIn(it) }.joinToString("\n") }
        asked.flatMap { line -> looked.findAll(line).map { it.groupValues[1] }.toList() }.distinct()
            .filterNot { canStandIn(it, app, names = ownData) || canStandIn(it, app) || canStandIn(it, ownData) }
            .map { "${path.substringAfterLast('/')}: $it" }
    }.sorted()

    @Test fun whatATestWantsAbsentCouldBeThere() {
        val texts = ProductionCode.modules.flatMap { module ->
            File(TestCode.root, "$module/src/main/res").walk().filter { it.extension == "xml" }.map { it.readText() }.toList()
        }
        val app = (ProductionCode.files.map { withoutCommentLines(it.text) } + texts).joinToString("\n")
        val tests = TestCode.files.filterValues { "androidx.compose.ui.test" in it }
        assertTrue("no Compose tests read", tests.size > 100)
        assertEquals("wanted absent, but nowhere in the app or in the test's data", emptyList<String>(), aboutNothing(app, tests))
    }

    @Test fun theRuleFindsAnOldName() {
        val app = "Text(\"保存しました${'$'}n\")\nText(\"保存しました 成功${'$'}{n}件\")\n// Text(\"続きの操作\")\nModifier.testTag(\"setting-${'$'}key\")"
        val tests = mapOf("ATest.kt" to """
            rule.onNodeWithText("続きの操作").assertDoesNotExist()
            rule.onNodeWithText("保存しましたかどうかは分かりません").assertDoesNotExist()
            rule.onAllNodesWithText("成功0件", substring = true).assertCountEquals(0)
            rule.onNodeWithTag("setting-font").assertDoesNotExist()
            rule.onNodeWithTag("old-badge").assertDoesNotExist()
            val post = "fixture body"
            assertTrue(rule.onAllNodesWithText("fixture body").fetchSemanticsNodes().isEmpty())
        """.trimIndent())
        assertEquals(listOf("ATest.kt: old-badge", "ATest.kt: 保存しましたかどうかは分かりません", "ATest.kt: 続きの操作").sorted(), aboutNothing(withoutCommentLines(app), tests))
    }
}
