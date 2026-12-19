package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Another app's settings are taken only as values this app allows, or refused and told: never made into another value.
 * The old toshiaki app's setting.cfg picked the digits out of a value (12.5 became 125, 10.0% became 100%), moved an
 * unknown sort into range (99 became the last sort), read an unknown choice as a default, and stored the thread cache
 * limit under a key the size control did not read.
 *
 * The rule, over every reader of another app's settings: no digits picked out (`filter(Char::isDigit)`), no value moved
 * into a range (`coerceIn`), and no storage key written by hand (`"compat.`): keys come from `classicPreferenceStorageKey`.
 */
class OutsideSettingsImportArchitectureTest {
    /** Every reader of another app's settings. A new one goes here. */
    private val importers = listOf("ClassicLegacyBackup.kt", "FtutterBackupImport.kt")

    private val forbidden = mapOf(
        "picks digits out" to Regex("""filter\s*\(\s*Char::isDigit\s*\)|filter\s*\{\s*it\.isDigit\(\)\s*\}"""),
        "moves a value into a range" to Regex("""\.coerceIn\s*\("""),
        "writes a storage key by hand" to Regex(""""compat\."""),
    )

    private fun found(name: String, raw: String): List<String> {
        // Keys are string literals: looked for in the text with comments blanked, strings kept.
        val code = blankComments(raw)
        return forbidden.filter { (_, pattern) -> pattern.containsMatchIn(code) }.keys.map { "$name: $it" }
    }

    /** Comments out, string literals kept (the keys are literals): block comments, and `//` after a space or a line start. */
    private fun blankComments(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("""(?m)(^|\s)//[^\n]*"""), "$1")

    @Test
    fun anotherAppsSettingsAreNeverMadeIntoAnotherValue() {
        val files = ProductionCode.files.filter { it.nameWithExtension in importers }
        assertEquals("every importer is seen", importers.toSet(), files.map { it.nameWithExtension }.toSet())
        assertEquals(emptyList<String>(), files.flatMap { found(it.nameWithExtension, it.text) })
    }

    @Test
    fun theRuleFindsTheEarlierForms() {
        assertEquals(listOf("X.kt: picks digits out"), found("X.kt", """
            root.string(old)?.filter(Char::isDigit)?.takeIf(String::isNotBlank)?.let { put(key, it) }
        """))
        assertEquals(listOf("X.kt: moves a value into a range"), found("X.kt", """
            catalogSort = root.string("catalogSort")?.toIntOrNull()?.coerceIn(0, 4)
        """))
        assertEquals(listOf("X.kt: writes a storage key by hand"), found("X.kt", """
            private fun key(path: String, key: String) = "compat.${'$'}path.${'$'}key"
        """))
        assertEquals(emptyList<String>(), found("X.kt", """
            // a comment may say "compat." and filter(Char::isDigit)
            val n = (a + b).coerceAtMost(Int.MAX_VALUE.toLong())
        """))
    }
}
