package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every tab strip of every mode is drawn at its TabStripScale (TabStripScale.kt: ScaledTabCell, or its sizes by scale.dp),
 * so the タブの大きさ setting reaches it:
 * a strip added later, or one that draws a tab of its own size, fails here until it takes the scale. TabStripScaleTest
 * measures the strips at every step.
 */
class TabStripScaleArchitectureTest {
    /** Drawn at the scale: the whole strip through ScaledTabCell, or its outer sizes by the scale (its cells through ScaledTabCell). */
    private val scaled = Regex("""\bScaledTabCell\(|\bscale\.dp\(""")
    private val stripFunction = Regex("""@Composable\s+(?:internal\s+|private\s+)?fun\s+(\w*(?:TabStrip|TabSelector))\s*\(""")

    /** The strip functions of [code] whose body does not draw through ScaledTabCell. */
    private fun unscaledStrips(code: String): List<String> = stripFunction.findAll(code).mapNotNull { match ->
        val open = code.indexOf('{', code.indexOf(')', match.range.last).let { close -> paramsEnd(code, match.range.last) })
        if (open < 0) return@mapNotNull null
        var depth = 0
        var end = open
        while (end < code.length) {
            when (code[end]) { '{' -> depth++; '}' -> { depth--; if (depth == 0) break } }
            end++
        }
        match.groupValues[1].takeUnless { scaled.containsMatchIn(code.substring(open, end)) }
    }.toList()

    /** The index just past the parameter list that starts at [openParen]. */
    private fun paramsEnd(code: String, openParen: Int): Int {
        var depth = 0
        var i = openParen
        while (i < code.length) {
            when (code[i]) { '(' -> depth++; ')' -> { depth--; if (depth == 0) return i + 1 } }
            i++
        }
        return code.length
    }

    @Test fun everyTabStripTakesTheScale() {
        val strips = ProductionCode.files.flatMap { file -> stripFunction.findAll(file.text).map { it.groupValues[1] }.toList() }
        assertTrue("found the strips of every mode: $strips",
            strips.containsAll(listOf("ToshiakiTabSelector", "FtutterTabStrip", "FutaberTabStrip")))
        val unscaled = ProductionCode.files.flatMap { file ->
            unscaledStrips(AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals("tab strips drawn at a size of their own", emptyList<String>(), unscaled)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            @Composable
            internal fun FutaberTabStrip(tabs: List<FutaberTabView>, current: FutaberTabKey?, onOpen: (FutaberTabView) -> Unit) {
                if (tabs.isEmpty()) return
                Column(Modifier.fillMaxWidth()) { BoxWithConstraints(Modifier.heightIn(min = 44.dp)) { } }
            }
            @Composable
            internal fun FtutterTabStrip(settings: FtutterTabSettings, onMove: ((from: Int, to: Int) -> Unit)? = null) {
                ScaledTabCell(settings.tabScale, systemFontScale = true) { LazyRow(Modifier.height(settings.tabHeight.dp)) { } }
            }
        """
        assertEquals(listOf("FutaberTabStrip"), unscaledStrips(earlier))
        val earlierSelector = """
            @Composable
            internal fun ToshiakiTabSelector(tabs: List<ClassicTab>, onClose: (ClassicTab) -> Unit) {
                LazyRow(Modifier.fillMaxWidth().height(40.dp)) { items(tabs) { Box(Modifier.width(60.dp).height(40.dp)) { } } }
            }
        """
        assertEquals(listOf("ToshiakiTabSelector"), unscaledStrips(earlierSelector))
    }
}
