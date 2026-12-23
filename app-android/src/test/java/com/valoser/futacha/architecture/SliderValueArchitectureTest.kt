package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A slider's step is a Float that can lie just under the whole number it stands for (57.999996 for 58): `toInt()` cuts it
 * to one less, so some values could not be chosen at all. A slider's value becomes a whole number by `roundToInt()` only.
 */
class SliderValueArchitectureTest {
    private fun sliders(text: String): List<String> = Regex("""\b\w*Slider\s*\(""").findAll(text).map { call ->
        var depth = 0
        var end = call.range.last
        while (end < text.length) {
            if (text[end] in "({[") depth++ else if (text[end] in ")}]") depth--
            end++
            if (depth == 0) break
        }
        text.substring(call.range.first, end)
    }.toList()

    @Test fun noSliderCutsItsValue() {
        val calls = ProductionCode.files.flatMap { file -> sliders(blankCommentsAndStrings(file.text)).map { file.nameWithExtension to it } }
        assertTrue("the sliders are found", calls.size >= 30)
        assertEquals(emptyList<String>(), calls.filter { (_, call) -> ".toInt()" in call }.map { it.first })
    }

    /** `(value * 100).toInt()`: the product lies just under the number it stands for, and one less was shown. */
    private fun cutDecimals(text: String): Int =
        Regex("""\*\s*\(?10*(?:\.0)?f?\)*\s*\.to(?:Int|Long)\(\)""").findAll(text).count { "10" in it.value && !rounded(text, it) }

    /** `round(value * 100).toLong()`: the bracket that closes last is the rounding's. */
    private fun rounded(text: String, cut: MatchResult): Boolean {
        var depth = 0
        for (i in cut.range.first + cut.value.lastIndexOf(")", cut.value.indexOf(".to")) downTo 0) {
            if (text[i] == ')') depth++ else if (text[i] == '(' && --depth == 0) return text.substring(0, i).endsWith("round")
        }
        return false
    }

    @Test fun noScaledDecimalIsCutToAWholeNumber() {
        val found = ProductionCode.files.byName { cutDecimals(blankCommentsAndStrings(it)) }.filterValues { it > 0 }
        assertEquals("use roundToInt(), or wholePercent() for a share", emptyMap<String, Int>(), found)
        assertEquals(1, cutDecimals("(value * 100).toInt()"))
        assertEquals(1, cutDecimals("((done.toDouble() / total) * 100.0).toInt()"))
        assertEquals(1, cutDecimals("(this * 10.0).toLong()"))
        assertEquals(0, cutDecimals("(value * 100).roundToInt()"))
        assertEquals(0, cutDecimals("round(n.toDouble() / total * 100.0).toLong()"))
        assertEquals(1, cutDecimals("round(a) + (n * 100.0).toLong()"))
        assertEquals("a size, not a decimal", 0, cutDecimals("(count * 2).toInt()"))
    }

    @Test fun theRuleFindsTheEarlierForm() {
        assertTrue(".toInt()" in sliders("Slider(value = ratio, onValueChangeFinished = { save(ratio.toInt().toString()) })").single())
    }
}
