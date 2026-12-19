package com.valoser.futacha.shared.network.url

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A reference resolved against a base carries the query and fragment RFC 3986 gives it: its own, or none; only a
 * fragment alone (or nothing) keeps the base's query. Every base against every form of reference.
 */
class UrlReferenceResolutionTest {
    private val bases = listOf(
        "https://may.2chan.net/b/res/123.htm",
        "https://may.2chan.net/b/futaba.htm?mode=cat#x",
        "https://example.com/a?x=1&y=2",
        "http://user:pw@example.com:8080/dir/?q",
    )
    private val references = listOf(
        "456.htm", "../src/1.jpg", "/b/res/9.htm", "//other.example.net/x", "?mode=cat&sort=1", "#frag",
        "https://another.example.com/abs", "", "/next?z=3", "next#f", "https://h.example/p?k=v#g",
    )

    @Test fun theQueryAndFragmentAreTheReferencesOwn() {
        var tried = 0
        for (base in bases) for (reference in references) {
            val resolved = resolveUrlReference(base, reference).build()
            val keepsBaseQuery = reference.isEmpty() || reference.startsWith("#")
            val expectedQuery = if (keepsBaseQuery) Url(base).encodedQuery else reference.substringBefore('#').substringAfter('?', "")
            assertEquals(expectedQuery, resolved.encodedQuery, "$base + '$reference'")
            assertEquals(reference.substringAfter('#', ""), resolved.encodedFragment, "$base + '$reference' fragment")
            tried++
        }
        assertEquals(bases.size * references.size, tried)
    }

    @Test fun theEarlierRedirectKeptTheAnsweringHopsQuery() {
        assertEquals("https://example.com/a?x=1&y=2&z=3".let { "https://example.com/next?x=1&y=2&z=3" },
            URLBuilder("https://example.com/a?x=1&y=2").takeFrom("/next?z=3").buildString())
        assertEquals("https://example.com/next?z=3", resolveUrlReference("https://example.com/a?x=1&y=2", "/next?z=3").buildString())
        assertEquals("https://example.com/next", resolveUrlReference("https://example.com/a?x=1", "/next").buildString())
        assertEquals("https://example.com/a?x=1#top", resolveUrlReference("https://example.com/a?x=1", "#top").buildString())
    }
}
