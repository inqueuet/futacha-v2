package com.valoser.futacha.shared.network.url

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every part of a URL stays in its own field when the URL is read and written again. The sweep crosses paths, queries
 * (none, empty, one or more, with `?` and `/` inside) and fragments (none, plain, with `?`, `#` and `/` inside), and for
 * each checks the parsed parts, the read-back parts of [Url], and the text after a rebuild from the parsed URL, from the
 * builder, and after a second round. Before, a `?` inside a fragment was read back as a query (`/b/#s?q=1` became
 * `/b/?q=1#s?q=1`), and an empty query before a fragment lost its `?` (`/b/?#t` became `/b/#t`).
 */
class UrlPartsRoundTripTest {
    private val origins = listOf("https://may.2chan.net", "http://img.2chan.net:8080", "https://user:pw@example.com")
    private val paths = listOf("", "/", "/b/", "/b/futaba.php", "/b/res/123.htm", "/a%20b/c")
    private val queries = listOf(null, "", "q=1", "mode=cat&sort=1", "a=&b", "x=?y", "p=/q/r", "q=%23")
    private val fragments = listOf(null, "section", "section?q=1", "s?", "a/b?c=d", "x#y", "?", "%3F")

    @Test fun everyPartStaysInItsFieldThroughParseAndRebuild() {
        var cases = 0
        for (origin in origins) for (path in paths) for (query in queries) for (fragment in fragments) {
            if (path.isEmpty() && (query != null || fragment != null)) continue
            val text = buildString {
                append(origin).append(path)
                if (query != null) append('?').append(query)
                if (fragment != null) append('#').append(fragment)
            }
            val url = Url(text)
            val what = "for $text"
            assertEquals(text, url.toString(), what)
            assertEquals(query.orEmpty(), url.encodedQuery, what)
            assertEquals(query == "", url.trailingQuery, what)
            assertEquals(fragment.orEmpty(), url.encodedFragment, what)
            assertEquals(path, url.encodedPath, what)
            assertEquals(text, URLBuilder(url).buildString(), "rebuilt from the parsed URL $what")
            assertEquals(text, URLBuilder(text).buildString(), "rebuilt from the text $what")
            assertEquals(text, URLBuilder(URLBuilder(url).build()).buildString(), "a second round $what")
            cases++
        }
        assertEquals(origins.size * (1 + (paths.size - 1) * queries.size * fragments.size), cases)
    }

    @Test fun theTwoCasesFromBefore() {
        assertEquals("https://may.2chan.net/b/#section?q=1", URLBuilder(Url("https://may.2chan.net/b/#section?q=1")).buildString())
        assertEquals("https://may.2chan.net/b/?#test", URLBuilder(Url("https://may.2chan.net/b/?#test")).buildString())
        assertEquals("", Url("https://may.2chan.net/b/#section?q=1").encodedQuery)
    }
}
