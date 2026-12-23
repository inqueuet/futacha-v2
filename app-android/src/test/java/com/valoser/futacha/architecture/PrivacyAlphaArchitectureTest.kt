package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * How dim privacy mode shows a picture has no default: a place that did not pass it showed the pictures plainly while
 * privacy mode was on, and nothing said so.
 */
class PrivacyAlphaArchitectureTest {
    private val withDefault = Regex("""\bprivacyAlpha\s*:\s*Float\s*=""")

    @Test fun noPictureTakesTheDimmingByDefault() {
        val found = ProductionCode.files.filter { it.extension == "kt" && withDefault.containsMatchIn(it.text) }.map { it.path }
        assertEquals("privacyAlpha with a default value", emptyList<String>(), found)
    }

    @Test fun theRuleSeesTheForm() = assertEquals(true, withDefault.containsMatchIn("privacyAlpha: Float = 1f,"))
}
