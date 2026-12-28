package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A value put into a URL's query (`?name=${value}` or `&name=$value` in a string) is escaped as one parameter
 * (`encodeURLParameter`), or is listed in [KEPT] with why it needs nothing (a number, a constant). The query-component
 * encoder keeps `&`, `#`, `=`, `+` and `?` as they are, so a search word or a time holding one became another parameter,
 * cut the URL or turned into a space (あいもげ's search, catalog, events and calendar); it is used nowhere outside its
 * own file.
 */
class QueryValueArchitectureTest {
    @Test fun everyQueryValueIsEscapedAsAParameter() {
        val found = ProductionCode.files.flatMap { file ->
            queryValues(file.text).map { (line, value) -> Triple(file.nameWithExtension, line, value) }
        }
        assertTrue("query values found: ${found.size}", found.size > 10)
        val unescaped = found.filterNot { (_, _, value) -> escaped(value) || value in KEPT }.map { (file, line, value) -> "$file:$line $value" }
        assertEquals("query values not escaped as a parameter", emptyList<String>(), unescaped)
        val values = found.map { it.third }.toSet()
        assertEquals("names listed that are no longer in a query", emptySet<String>(), KEPT.keys - values)
    }

    @Test fun theQueryComponentEncoderIsUsedOnlyInItsOwnFile() {
        val users = ProductionCode.files.filter { it.nameWithExtension != "UrlCodec.kt" && "encodeURLQueryComponent(" in it.text }
            .map { it.nameWithExtension }
        assertEquals(emptyList<String>(), users)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """val body = api.get("/search?q=${'$'}{q.encodeURLQueryComponent()}&scope=all", boardKey = slug)"""
        val values = queryValues(earlier).map { it.second }
        assertEquals(listOf("{q.encodeURLQueryComponent()}"), values)
        assertEquals(false, escaped(values.single()))
        assertEquals(true, escaped(queryValues(earlier.replace("encodeURLQueryComponent", "encodeURLParameter")).single().second))
        assertEquals(listOf("q"), queryValues("\"https://x/?q=${'$'}q\"").map { it.second })
    }

    private companion object {
        /** Values that need no escaping, and why. */
        val KEPT = mapOf(
            "encoded" to "encodeURLParameter just above (the image search engines' links)",
            "page" to "a number",
            "after" to "a number",
            "it" to "a number (the catalog's seed)",
            "nowEpochMillis" to "a number",
            "WATCHER_PACKAGE" to "a constant package name",
            "{limit.coerceIn(1, AIMOGE_ARCHIVE_SEARCH_MAX_LIMIT)}" to "a number",
            "{limit.coerceIn(1, 300)}" to "a number",
            "{limit.coerceIn(1, 100)}" to "a number",
            "{offset.coerceAtLeast(0)}" to "a number",
            "{page.coerceAtLeast(1)}" to "a number",
        )

        private val QUERY_VALUE = Regex("""[?&][A-Za-z_]+=\$(\{[^}]*\}|[A-Za-z_][A-Za-z0-9_.]*)""")

        /** The line and the interpolated value of every query value written in a string of [source]. */
        fun queryValues(source: String): List<Pair<Int, String>> = source.lines().flatMapIndexed { index, line ->
            QUERY_VALUE.findAll(line).map { index + 1 to it.groupValues[1] }.toList()
        }

        fun escaped(value: String) = value.startsWith("{") && "encodeURLParameter(" in value
    }
}
