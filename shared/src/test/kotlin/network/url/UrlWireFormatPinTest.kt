package com.valoser.futacha.shared.network.url

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Phase 14 stage 1, design 3-8 (plan 0-3-3): the URL strings the copied Ktor code makes today, pinned before 11-D1b/c
 * moves URL building and encoding to OkHttp's HttpUrl (android.net.Uri for other schemes). What is kept is that the URL
 * actually sent does not change by one character. Cases: duplicate keys, empty values, `+` and `%2B`, already escaped
 * values, Japanese, ports (given, default, none), a trailing `?`, lower- and upper-case `%xx`, other schemes, relative
 * references. The Shift_JIS form body is pinned in NetworkPostingRegressionTest. Values were taken from this code on
 * 2026-12-09 (909df3ac's network/web); a difference here is a change in what the app sends.
 *
 * 11-D1b/c: the copy is gone and these run against the own code in network/url (UrlCodec, WebUrl), which keeps the
 * copy's parser and builder because HttpUrl would change stored keys (host case, IDN, `..`, raw query; see
 * docs/v2-phase14-result.md). Every expected string is the one recorded on 2026-12-09, unchanged. `full=` was Ktor's
 * `Url.fullPath`, no longer part of the app; [fullPath] below writes it by Ktor's rule so the pinned text stays whole.
 */
class UrlWireFormatPinTest {
    /** Ktor's `Url.fullPath`: the encoded path (a `/` put in front when missing), then `?` and the query if any. */
    private val Url.fullPath: String
        get() = buildString {
            if (encodedPath.isNotBlank() && !encodedPath.startsWith("/")) append('/')
            append(encodedPath)
            if (encodedQuery.isNotEmpty() || trailingQuery) append('?')
            append(encodedQuery)
        }

    private fun describe(url: Url) =
        "str=$url | proto=${url.protocol.name} | host=${url.host} | port=${url.port} | path=${url.encodedPath} | " +
            "full=${url.fullPath} | query=${url.encodedQuery} | params=${url.parameters.entries().map { it.key to it.value }}"

    @Test fun parsedUrlsKeepTheirTextAndParts() {
        val cases = listOf(
            "https://may.2chan.net/b/futaba.php?mode=cat&sort=1&sort=2" to
                "str=https://may.2chan.net/b/futaba.php?mode=cat&sort=1&sort=2 | proto=https | host=may.2chan.net | port=443 | path=/b/futaba.php | full=/b/futaba.php?mode=cat&sort=1&sort=2 | query=mode=cat&sort=1&sort=2 | params=[(mode, [cat]), (sort, [1, 2])]",
            "https://may.2chan.net/b/futaba.php?mode=&res" to
                "str=https://may.2chan.net/b/futaba.php?mode=&res | proto=https | host=may.2chan.net | port=443 | path=/b/futaba.php | full=/b/futaba.php?mode=&res | query=mode=&res | params=[(mode, []), (res, [])]",
            "https://may.2chan.net/b/futaba.php?q=a+b&r=a%2Bb" to
                "str=https://may.2chan.net/b/futaba.php?q=a+b&r=a%2Bb | proto=https | host=may.2chan.net | port=443 | path=/b/futaba.php | full=/b/futaba.php?q=a+b&r=a%2Bb | query=q=a+b&r=a%2Bb | params=[(q, [a b]), (r, [a+b])]",
            "https://may.2chan.net/b/futaba.php?q=%E3%81%82" to
                "str=https://may.2chan.net/b/futaba.php?q=%E3%81%82 | proto=https | host=may.2chan.net | port=443 | path=/b/futaba.php | full=/b/futaba.php?q=%E3%81%82 | query=q=%E3%81%82 | params=[(q, [あ])]",
            "https://may.2chan.net/b/futaba.php?q=%e3%81%82" to
                "str=https://may.2chan.net/b/futaba.php?q=%e3%81%82 | proto=https | host=may.2chan.net | port=443 | path=/b/futaba.php | full=/b/futaba.php?q=%e3%81%82 | query=q=%e3%81%82 | params=[(q, [あ])]",
            "https://may.2chan.net/b/futaba.php?q=あ い" to
                "str=https://may.2chan.net/b/futaba.php?q=あ い | proto=https | host=may.2chan.net | port=443 | path=/b/futaba.php | full=/b/futaba.php?q=あ い | query=q=あ い | params=[(q, [あ い])]",
            "https://may.2chan.net:8080/b/res/1.htm" to
                "str=https://may.2chan.net:8080/b/res/1.htm | proto=https | host=may.2chan.net | port=8080 | path=/b/res/1.htm | full=/b/res/1.htm | query= | params=[]",
            "https://may.2chan.net:443/b/res/1.htm" to
                "str=https://may.2chan.net/b/res/1.htm | proto=https | host=may.2chan.net | port=443 | path=/b/res/1.htm | full=/b/res/1.htm | query= | params=[]",
            "http://may.2chan.net:80/b/" to
                "str=http://may.2chan.net/b/ | proto=http | host=may.2chan.net | port=80 | path=/b/ | full=/b/ | query= | params=[]",
            "https://may.2chan.net/b/futaba.php?" to
                "str=https://may.2chan.net/b/futaba.php? | proto=https | host=may.2chan.net | port=443 | path=/b/futaba.php | full=/b/futaba.php? | query= | params=[]",
            "https://may.2chan.net/b/res/1.htm#r2" to
                "str=https://may.2chan.net/b/res/1.htm#r2 | proto=https | host=may.2chan.net | port=443 | path=/b/res/1.htm | full=/b/res/1.htm | query= | params=[]",
            "https://may.2chan.net/b/%E3%81%82/x%2Fy" to
                "str=https://may.2chan.net/b/%E3%81%82/x%2Fy | proto=https | host=may.2chan.net | port=443 | path=/b/%E3%81%82/x%2Fy | full=/b/%E3%81%82/x%2Fy | query= | params=[]",
            "futacha://shortcut/thread?u=1" to
                "str=futacha://shortcut/thread?u=1 | proto=futacha | host=shortcut | port=0 | path=/thread | full=/thread?u=1 | query=u=1 | params=[(u, [1])]",
            "intent://x#Intent;scheme=https;end" to
                "str=intent://x#Intent;scheme=https;end | proto=intent | host=x | port=0 | path= | full= | query= | params=[]",
            "mailto:a@example.com?subject=%E3%81%82" to
                "str=mailto:a@example.com?subject=%E3%81%82 | proto=mailto | host=example.com?subject=%E3%81%82 | port=0 | path= | full=?subject=%E3%81%82 | query=subject=%E3%81%82 | params=[]",
            "//may.2chan.net/b/" to
                "str=http://may.2chan.net/b/ | proto=http | host=may.2chan.net | port=80 | path=/b/ | full=/b/ | query= | params=[]",
            "/b/res/1.htm" to
                "str=http://localhost/b/res/1.htm | proto=http | host=localhost | port=80 | path=/b/res/1.htm | full=/b/res/1.htm | query= | params=[]",
        )
        for ((input, expected) in cases) assertEquals(expected, describe(Url(input)), input)
    }

    @Test fun encodersGiveTheSameText() {
        val cases = listOf<Triple<String, String, (String) -> String>>(
            Triple("a b", "a%20b") { it.encodeURLParameter() },
            Triple("a b", "a+b") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("a b", "a%20b") { it.encodeURLQueryComponent() },
            Triple("a b", "a%20b") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("a b", "a%20b") { it.encodeURLPathPart() },
            Triple("a+b", "a%2Bb") { it.encodeURLParameter() },
            Triple("a+b", "a%2Bb") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("a+b", "a+b") { it.encodeURLQueryComponent() },
            Triple("a+b", "a%2Bb") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("a+b", "a+b") { it.encodeURLPathPart() },
            Triple("a%2Bb", "a%252Bb") { it.encodeURLParameter() },
            Triple("a%2Bb", "a%252Bb") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("a%2Bb", "a%252Bb") { it.encodeURLQueryComponent() },
            Triple("a%2Bb", "a%252Bb") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("a%2Bb", "a%252Bb") { it.encodeURLPathPart() },
            Triple("%E3%81%82", "%25E3%2581%2582") { it.encodeURLParameter() },
            Triple("%E3%81%82", "%25E3%2581%2582") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("%E3%81%82", "%25E3%2581%2582") { it.encodeURLQueryComponent() },
            Triple("%E3%81%82", "%25E3%2581%2582") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("%E3%81%82", "%25E3%2581%2582") { it.encodeURLPathPart() },
            Triple("あ", "%E3%81%82") { it.encodeURLParameter() },
            Triple("あ", "%E3%81%82") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("あ", "%E3%81%82") { it.encodeURLQueryComponent() },
            Triple("あ", "%E3%81%82") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("あ", "%E3%81%82") { it.encodeURLPathPart() },
            Triple("a/b", "a%2Fb") { it.encodeURLParameter() },
            Triple("a/b", "a%2Fb") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("a/b", "a/b") { it.encodeURLQueryComponent() },
            Triple("a/b", "a%2Fb") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("a/b", "a%2Fb") { it.encodeURLPathPart() },
            Triple("a~b*c'd(e)!", "a~b%2Ac%27d%28e%29%21") { it.encodeURLParameter() },
            Triple("a~b*c'd(e)!", "a~b%2Ac%27d%28e%29%21") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("a~b*c'd(e)!", "a~b*c'd(e)!") { it.encodeURLQueryComponent() },
            Triple("a~b*c'd(e)!", "a%7Eb%2Ac%27d%28e%29%21") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("a~b*c'd(e)!", "a~b*c'd(e)!") { it.encodeURLPathPart() },
            Triple("x=y&z", "x%3Dy%26z") { it.encodeURLParameter() },
            Triple("x=y&z", "x%3Dy%26z") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("x=y&z", "x=y&z") { it.encodeURLQueryComponent() },
            Triple("x=y&z", "x%3Dy%26z") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("x=y&z", "x=y&z") { it.encodeURLPathPart() },
            Triple("", "") { it.encodeURLParameter() },
            Triple("", "") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("", "") { it.encodeURLQueryComponent() },
            Triple("", "") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("", "") { it.encodeURLPathPart() },
            Triple("A-Z_.", "A-Z_.") { it.encodeURLParameter() },
            Triple("A-Z_.", "A-Z_.") { it.encodeURLParameter(spaceToPlus = true) },
            Triple("A-Z_.", "A-Z_.") { it.encodeURLQueryComponent() },
            Triple("A-Z_.", "A%2DZ%5F%2E") { it.encodeURLQueryComponent(encodeFull = true) },
            Triple("A-Z_.", "A-Z_.") { it.encodeURLPathPart() },
        )
        for ((input, expected, encode) in cases) assertEquals(expected, encode(input), input)
    }

    @Test fun decodersGiveTheSameText() {
        val cases = listOf<Triple<String, String, (String) -> String>>(
            Triple("a+b", "a+b") { it.decodeURLPart() },
            Triple("a+b", "a+b") { it.decodeURLQueryComponent() },
            Triple("a+b", "a b") { it.decodeURLQueryComponent(plusIsSpace = true) },
            Triple("a%2Bb", "a+b") { it.decodeURLPart() },
            Triple("a%2Bb", "a+b") { it.decodeURLQueryComponent() },
            Triple("a%2Bb", "a+b") { it.decodeURLQueryComponent(plusIsSpace = true) },
            Triple("a%2bb", "a+b") { it.decodeURLPart() },
            Triple("a%2bb", "a+b") { it.decodeURLQueryComponent() },
            Triple("a%2bb", "a+b") { it.decodeURLQueryComponent(plusIsSpace = true) },
            Triple("%e3%81%82", "あ") { it.decodeURLPart() },
            Triple("%e3%81%82", "あ") { it.decodeURLQueryComponent() },
            Triple("%e3%81%82", "あ") { it.decodeURLQueryComponent(plusIsSpace = true) },
            Triple("%E3%81%82", "あ") { it.decodeURLPart() },
            Triple("%E3%81%82", "あ") { it.decodeURLQueryComponent() },
            Triple("%E3%81%82", "あ") { it.decodeURLQueryComponent(plusIsSpace = true) },
            Triple("a%20b", "a b") { it.decodeURLPart() },
            Triple("a%20b", "a b") { it.decodeURLQueryComponent() },
            Triple("a%20b", "a b") { it.decodeURLQueryComponent(plusIsSpace = true) },
        )
        for ((input, expected, decode) in cases) assertEquals(expected, decode(input), input)
    }

    @Test fun brokenEscapesFailToDecode() {
        for (input in listOf("%", "%zz")) {
            assertFailsWith<URLDecodeException>(input) { input.decodeURLPart() }
            assertFailsWith<URLDecodeException>(input) { input.decodeURLQueryComponent() }
            assertFailsWith<URLDecodeException>(input) { input.decodeURLQueryComponent(plusIsSpace = true) }
        }
    }

    @Test fun formEncodingKeepsDuplicatesEmptiesAndNulls() {
        assertEquals(
            "a=1&a=2&e=&n&j=%E3%81%82+%E3%81%84&p=%2B%25",
            listOf("a" to "1", "a" to "2", "e" to "", "n" to null, "j" to "あ い", "p" to "+%").formUrlEncode()
        )
    }

    @Test fun theBuilderAppendsParametersAndKeepsTheGivenQuery() {
        val built = URLBuilder("https://may.2chan.net/b/futaba.php").apply {
            parameters.append("mode", "cat")
            parameters.append("mode", "res")
            parameters.append("e", "")
            parameters.append("j", "あ い+%2B")
        }.buildString()
        assertEquals("https://may.2chan.net/b/futaba.php?mode=cat&mode=res&e=&j=%E3%81%82+%E3%81%84%2B%252B", built)
        val kept = URLBuilder("https://may.2chan.net/b/futaba.php?x=%e3%81%82&y=a+b").apply { parameters.append("z", "1") }.buildString()
        assertEquals("https://may.2chan.net/b/futaba.php?x=%e3%81%82&y=a+b&z=1", kept)
    }

    @Test fun relativeReferencesResolveAgainstTheThread() {
        assertEquals("https://may.2chan.net/b/src/2.jpg",
            URLBuilder("https://may.2chan.net/b/res/1.htm").takeFrom("/b/src/2.jpg").buildString())
        assertEquals("https://may.2chan.net/b/res/2.htm?x=1",
            URLBuilder("https://may.2chan.net/b/res/1.htm").takeFrom("2.htm?x=1").buildString())
    }
}
