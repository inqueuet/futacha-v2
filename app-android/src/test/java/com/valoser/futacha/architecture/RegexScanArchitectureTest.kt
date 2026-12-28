package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A regular expression is run over a text many times only through `text/RegexScan.kt`. Kotlin's own `findAll`,
 * `replace(text) { }`, `next()` and `find(text, start)` make a new matcher for each match, and Android's copies the whole
 * text into it: a thread page took 4 times as long for twice the replies. No test on the JVM is slow for it, so the
 * writing itself is refused here, and `ThreadPageReadTimeInstrumentedTest` measures the time on a device.
 */
class RegexScanArchitectureTest {
    /** One search from a place, after one first search, and never in a loop over the text: file to how many. */
    private val searchedOnceFromAPlace = mapOf(
        "ThreadHtmlParserCore.kt" to 2,
        // At the start of a window of a few hundred characters, made for the one try.
        "DamagedPreferencesRecovery.kt" to 1,
    )

    @Test fun noTextIsCopiedForEachMatchFoundInIt() {
        val files = ProductionCode.files.filterNot { it.nameWithExtension == "RegexScan.kt" }
        val repeated = files.flatMap { file -> repeats(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("write eachMatch / replaceEach (text/RegexScan.kt)", emptyList<String>(), repeated)
        val fromAPlace = files.map { it.nameWithExtension to searchesFromAPlace(it.text).size }.sumByName().filterValues { it > 0 }
        assertEquals("write ForwardRegexSearch, or list one search made once", searchedOnceFromAPlace, fromAPlace)
        assertTrue("the shared part is used", files.count { "eachMatch(" in it.text || "replaceEach(" in it.text } > 20)
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val earlier = """
            for (match in tagRegex.findAll(html)) use(match)
            updated = SRC_REGEX.replace(updated) { match -> match.value }
            text.replace(urlPattern) { "x" }
            var m = regex.find(page); while (m != null) { m = m.next() }
            val s = generateSequence(regex.find(page)) { it.next() }
        """
        assertEquals(listOf(".findAll(", ".replace(updated) {", ".replace(urlPattern) {", "m.next()", "it.next()"), repeats(earlier).sortedBy(earlier::indexOf))
        val cutting = "val start = config.tableRegex.find(repliesHtml, searchStart)\nval end = config.tableEndRegex.find(html, start.range.last)"
        assertEquals(2, searchesFromAPlace(cutting).size)
        val fine = "val a = regex.find(text); val b = text.replace(regex, \"x\"); val c = list.find { it.a }; val d = queue.iterator().next()"
        assertEquals(emptyList<String>(), repeats(fine) + searchesFromAPlace(fine))
    }

    private val repeatForms = Regex("""\.findAll\(|\.replace\([^(){},"]*(?:\([^(){}]*\)[^(){},"]*)*\)\s*\{|(?<![\w.])(?:it|m|match|matchResult|found)\.next\(\)""")
    private fun repeats(source: String): List<String> = repeatForms.findAll(blankCommentsAndStrings(source)).map { it.value }.toList()

    private val fromAPlaceForm = Regex("""(?i)\w*(?:regex|pattern)\w*\.(?:find|matchAt|matchesAt)\([^(){},]+,[^(){}]+\)""")
    private fun searchesFromAPlace(source: String): List<String> = fromAPlaceForm.findAll(blankCommentsAndStrings(source)).map { it.value }.toList()
}
