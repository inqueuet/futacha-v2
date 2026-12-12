package com.valoser.futacha.shared.network.cookie

import com.valoser.futacha.shared.network.KtorGoldens
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 11-D1c: the moved Set-Cookie and date reading against the Ktor 3.6.2 goldens that pinned the copy. Passed over (the
 * functions are gone with the copy; the app never called them): renderSetCookieHeader, parseClientCookiesHeader,
 * encodeCookieValue / decodeCookieValue on their own, GMTDate's calendar fields and toHttpDate. For an HTTP date the
 * recorded timestamp (the first value of the line) is compared, which is all the app reads.
 */
class SetCookieKtorGoldensTest {
    private fun describe(c: Cookie) = listOf(c.name, c.value, c.encoding.name, c.maxAge, c.expires?.timestamp, c.domain, c.path, c.secure, c.httpOnly, c.extensions)

    @Test fun cookies_match() {
        val g = KtorGoldens("cookies_match")
        val headers = listOf(
            "posttime=1700000000; expires=Sun, 01-Jan-2040 00:00:00 GMT; path=/",
            "cxyl=15x10x5x0x2; Expires=Wed, 21 Oct 2037 07:28:00 GMT; Domain=.2chan.net; Path=/b/; Secure; HttpOnly; SameSite=Lax",
            "pwdc=\"quoted value\"; Max-Age=3600",
            "a=b%20c+d; max-age=0",
            "a=; Max-Age=-1",
            "name=ふたば; Path=/",
            "x=y; Expires=Thu, 01 Jan 1970 00:00:00 GMT",
            "x=y; Expires=Sunday, 06-Nov-94 08:49:37 GMT",
            "x=y; Expires=Sun Nov  6 08:49:37 1994",
            "x=y; Expires=garbage",
            "x=y; Max-Age=abc",
            "x=y; SameSite=None; Secure; Partitioned",
            "x=y;path=/;domain=example.com;HTTPONLY",
            "x=y=z; Path=/",
            "novalue",
            "",
            "  spaced  =  value  ; path = / ",
            "x=\"a,b;c\"",
        )
        for (h in headers) {
            g.same(h) { describe(parseServerSetCookieHeader(h)) }
            g.skip("render $h")
            g.skip("client $h")
        }
        for (enc in CookieEncoding.entries) {
            for (v in listOf("plain", "a b", "ふたば", "a;b", "\"q\"", "")) {
                g.skip("$enc $v")
                g.skip("$enc decode $v")
                g.skip("$enc render $v")
            }
        }
        g.assertAllRead()
    }

    @Test fun dates_match() {
        val g = KtorGoldens("dates_match")
        val dates = listOf(
            "Sun, 06 Nov 1994 08:49:37 GMT", "Wed, 21 Oct 2037 07:28:00 GMT", "Thu, 01 Jan 1970 00:00:00 GMT",
            "  Mon, 29 Feb 2016 23:59:59 GMT  ", "Sunday, 06-Nov-94 08:49:37 GMT", "Sun Nov  6 08:49:37 1994",
            "Sun, 06-Nov-1994 08:49:37 GMT", "garbage", "", "Sun, 06 Nov 1994 08:49:37",
        )
        for (d in dates) {
            val recorded = g.next(d)
            val ours = runCatching { d.fromHttpToGmtDate().timestamp }.fold({ it.toString() }, { "throws ${it::class.simpleName}" })
            assertEquals(if (recorded.startsWith("throws")) recorded else recorded.removePrefix("[").substringBefore(','), ours, d)
            g.same("cookie $d") { d.fromCookieToGmtDate().timestamp }
        }
        for (ts in listOf(0L, 1L, 784111777000L, 1_700_000_000_123L, 2_200_000_000_000L, -86_400_000L, 253402300799999L)) g.skip(ts)
        g.skip("components")
        g.assertAllRead()
    }
}
