package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A URL is resolved against another (a redirect's Location, a link) only through resolveUrlReference: the builder's
 * takeFrom keeps Ktor's query rules, under which a redirect from `/a?x=1` to `/next` went to `/next?x=1`. Only the URL
 * code itself (WebUrl.kt) calls takeFrom.
 */
class UrlReferenceArchitectureTest {
    private val call = Regex("""(?<![\w])takeFrom\s*\(""")

    @Test fun onlyTheUrlCodeCallsTakeFrom() {
        val outside = ProductionCode.files.filter { it.nameWithExtension != "WebUrl.kt" }
            .filter { call.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }.sorted()
        assertEquals("resolve with resolveUrlReference", emptyList<String>(), outside)
    }

    @Test fun theRuleFindsTheEarlierResolutions() {
        val earlier = """
            val next = URLBuilder(next).takeFrom(location).build()
            val hop = URLBuilder(from).apply { parameters.clear(); takeFrom(location) }
        """.trimIndent()
        assertEquals(2, call.findAll(earlier).count())
    }
}
