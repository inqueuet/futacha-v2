package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An `equals` that ignores case folds with Unicode's rules (`ımage` equals `IMAGE`) while a hash made with `lowercase()`
 * folds otherwise, so two equal values could hash apart (MimeType did). An overridden `equals` compares one key that its
 * `hashCode` uses too, never `ignoreCase`.
 */
class EqualsAndHashArchitectureTest {
    @Test fun noEqualsIgnoresCase() {
        val found = ProductionCode.files.flatMap { file -> breaches(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("equals overrides that ignore case", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierMimeType() {
        val earlier = """
            override fun equals(other: kotlin.Any?): Boolean =
                other is MimeType && type.equals(other.type, ignoreCase = true) && subtype.equals(other.subtype, ignoreCase = true)

            override fun hashCode(): Int = 31 * type.lowercase().hashCode() + subtype.lowercase().hashCode()
        """.trimIndent()
        assertEquals(1, breaches(earlier).size)
        val now = """
            override fun equals(other: kotlin.Any?): Boolean =
                other is MimeType && typeKey == other.typeKey && subtypeKey == other.subtypeKey

            override fun hashCode(): Int = 31 * typeKey.hashCode() + subtypeKey.hashCode()

            fun matches(pattern: MimeType): Boolean = pattern.type.equals(type, ignoreCase = true)
        """.trimIndent()
        assertEquals(emptyList<String>(), breaches(now))
    }

    /** Each `override fun equals` body: up to the next declaration at the same or an outer level, or a blank line. */
    private fun breaches(text: String): List<String> =
        Regex("""override fun equals\(""").findAll(text).mapNotNull { start ->
            val rest = text.substring(start.range.first)
            val end = Regex("""\n\s*\n|\n\s*(override |fun |private |internal |val |var |}\s*\n)""").find(rest, 1)?.range?.first ?: rest.length
            rest.take(end).takeIf { "ignoreCase" in it }?.lineSequence()?.first()?.trim()
        }.toList()
}
