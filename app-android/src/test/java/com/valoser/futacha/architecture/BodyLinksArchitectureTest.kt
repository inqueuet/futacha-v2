package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The links of a post's body are made, found and run by one part (`ui/board/BodyLinks.kt`) in every mode:
 * - every body (each file that shows one: they decorate it with [withAimogeDecorations]) makes its links there, so each
 *   link is its own for a finger, a keyboard and TalkBack, and a press runs the latest callbacks;
 * - the character under a touch is found only there (one rule for the blank space beside a line and a line's end);
 * - links are built only there;
 * - no code finds an overlap by scanning every earlier range (n links cost n²): the part's sorted index does it.
 */
class BodyLinksArchitectureTest {
    private val part = "/ui/board/BodyLinks.kt"
    private val decorations = "/ui/board/AimogeBodyDecorations.kt"

    @Test
    fun everyBodyMakesItsLinksInThePart() {
        val bodies = ProductionCode.files.filter { it.text.contains(".withAimogeDecorations(") && !it.path.endsWith(decorations) }
        assertEquals(4, bodies.size)
        bodies.forEach { assertTrue("${it.path} shows a body without the shared links", it.text.contains("rememberBodyLinks(")) }
        // Compose widens a link's touch target to 48dp unless the text is inside BodyLinkTouches.
        bodies.forEach { assertTrue("${it.path} shows links whose touches reach past their characters", it.text.contains("BodyLinkTouches {")) }
    }

    @Test
    fun onlyThePartFindsTheCharacterUnderATouch() {
        val places = ProductionCode.files.filter { it.text.contains("getOffsetForPosition(") }.map { it.path }
        assertEquals(listOf(true), places.map { it.endsWith(part) })
    }

    @Test
    fun onlyThePartMakesLinks() {
        val made = Regex("""LinkAnnotation\.(Clickable|Url)\(""")
        val places = ProductionCode.files.filter { made.containsMatchIn(it.text) }.map { it.path }
        assertTrue(places.toString(), places.all { it.endsWith(part) })
    }

    @Test
    fun noOverlapIsFoundByScanningEveryEarlierRange() {
        val scan = Regex("""\.(any|none) \{[^}]*(first|start)[^}]*<=?[^}]*&&[^}]*(last|end)""")
        val places = ProductionCode.files.filter { scan.containsMatchIn(it.text) }.map { it.path }
        assertEquals(emptyList<String>(), places)
    }
}
