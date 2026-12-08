package com.valoser.futacha.shared.network.web

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins `com.valoser.futacha.shared.network.web` (our copy of the ktor-http subset) to what io.ktor 3.6.2 gave.
 * 10-9: Ktor is off the classpath, so its outputs are fixed values in resources/network/web/ktor-3.6.2-goldens
 * (one line per check, in order: input TAB value), recorded by this test while it still compared against Ktor.
 */
class KtorParityTest {

    private val goldens = mutableMapOf<String, ArrayDeque<Pair<String, String>>>()

    /** Compares [ours] with the next value Ktor 3.6.2 gave for this test method (recorded before Ktor was removed). */
    private inline fun same(input: Any?, ours: () -> Any?) {
        val o = runCatching(ours).fold({ it.toString() }, { "throws ${it::class.simpleName}" })
        val method = Thread.currentThread().stackTrace.map { it.methodName }.first { Regex("_match(es)?$").containsMatchIn(it) }
        val queue = goldens.getOrPut(method) {
            val text = requireNotNull(javaClass.getResourceAsStream("/network/web/ktor-3.6.2-goldens/$method.txt")) { method }
                .bufferedReader().readText()
            ArrayDeque(text.lineSequence().filter { it.isNotEmpty() }.map { line ->
                val (i, v) = line.split('\t', limit = 2); unesc(i) to unesc(v)
            }.toList())
        }
        val (expectedInput, expected) = queue.removeFirst()
        assertEquals(expectedInput, input.toString(), "golden order")
        assertEquals(expected, o, "input: $input")
    }

    private fun unesc(v: String) = buildString {
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                append(when (v[i + 1]) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; else -> v[i + 1] }); i += 2
            } else { append(c); i++ }
        }
    }

    private val urls = listOf(
        "https://may.2chan.net/b/res/123456789.htm",
        "http://img.2chan.net:80/b/src/1700000000000.jpg?x=1&y=2#frag",
        "https://user:p%40ss@example.com:8443/a/b/../c/./d?q=a+b&q=c%20d&empty=&novalue#f",
        "HTTPS://Example.COM/Path%2Fwith%2fslash",
        "https://例え.jp/パス/ファイル.htm?検索=ふたば ちゃん",
        "https://example．com/full-width-dot",
        "https://example.com\\back\\slash?a=\\",
        "https://example.com/100%/bad%zzescape?p=%",
        "https://example.com:0/zero-port",
        "https://example.com:65535/",
        "http://example.com:443/",
        "ws://example.com/socket",
        "wss://example.com:443/socket",
        "//protocol-relative.example.com/x",
        "/absolute/path?q=1",
        "relative/path?q=1",
        "?only=query",
        "#only-fragment",
        "",
        "mailto:someone@example.com?subject=hi%20there&body=a+b",
        "file:///tmp/a%20b.txt",
        "https://[::1]:8080/ipv6",
        "https://192.168.0.1/ip",
        "https://example.com/?a=1&a=2&b&=c&d==e",
        "https://example.com/trailing/",
        "https://example.com?",
        "https://example.com/#",
        "https://example.com/a b/c?d e=f g",
        "https://example.com/%E3%81%B5%E3%81%9F?x=%E3%81%B5",
        "https://user@example.com/",
        "https://:pw@example.com/",
        "https://example.com/a;b=c/d",
        "  https://example.com/spaces-around  ",
        "https://example.com/a?b=c?d/e",
        "not a url at all",
        "https://exa mple.com/",
        "https://example.com:99999/",
        "https://example.com:-1/",
    )

    private fun describe(u: Url) = listOf(
        u.toString(), u.protocol.name, u.protocol.defaultPort, u.host, u.port, u.specifiedPort, u.encodedPath,
        u.encodedQuery, u.encodedFragment, u.fragment, u.user, u.password, u.encodedUser, u.encodedPassword,
        u.segments, u.rawSegments, u.parameters.entries().map { it.key to it.value }, u.trailingQuery,
        u.authority, u.protocol.isSecure(), u.encodedPathAndQuery,
        u.fullPath, u.hostWithPort, u.protocolWithAuthority,
    )

    @Test
    fun url_parsing_matches() {
        for (s in urls) {
            same(s, { describe(Url(s)) })
            same(s, { parseUrl(s)?.let(::describe) })
        }
    }

    private val bases = listOf(
        "https://may.2chan.net/b/res/123.htm",
        "https://may.2chan.net/b/futaba.htm?mode=cat#x",
        "http://user:pw@example.com:8080/dir/",
        "https://example.com",
    )

    private val relatives = listOf(
        "456.htm", "../src/1.jpg", "/b/res/9.htm", "//other.example.net/x", "?mode=cat&sort=1", "#frag",
        "https://another.example.com/abs", "", ".", "./a/./b/../c", "a b/ふたば.htm?q=ふ た", "\\back\\slash",
        "http:relative", "mailto:x@y",
    )

    @Test
    fun takeFrom_and_builder_match() {
        for (base in bases) for (rel in relatives) {
            same("$base + $rel", {
                URLBuilder(base).takeFrom(rel).buildString()
            })
            same("$base + $rel (build)", {
                describe(URLBuilder(base).takeFrom(rel).build())
            })
        }
        for (base in bases + urls) {
            same("builder edits $base", {
                URLBuilder(base).apply {
                    protocol = URLProtocol.HTTPS
                    host = "img.2chan.net"
                    port = 0
                    encodedPath = "/b/src/a b%20c.png"
                    parameters.append("ふた", "ば ちゃん+&=")
                    parameters.append("k", "v")
                    fragment = "frag ment"
                    user = "u ser"
                    password = "p@ss"
                }.let { listOf(it.buildString(), it.authority, it.encodedPathSegments, it.encodedParameters.entries().map { e -> e.key to e.value }) }
            })
            same("appendPathSegments $base", {
                URLBuilder(base).appendPathSegments("a/b", "c d", "ふ").buildString()
            })
        }
        same("URLProtocol", {
            listOf("http", "HTTPS", "ws", "wss", "socks", "file", "unknown").map { URLProtocol.createOrDefault(it) }
        })
    }

    private val texts = listOf(
        "", "abc", "a b", "a+b", "a%b", "%41", "100%", "ふたば☆ちゃんねる", "ｆｕｌｌ－ｗｉｄｔｈ　space", "😀 emoji",
        "a/b?c=d&e=f#g", "~-._!*'();:@&=+$,/?#[]", "\\back\\", "tab\tnewline\n", "日本語 テキスト+記号%",
    )

    @Test
    fun codecs_match() {
        for (t in texts) {
            same(t, { t.encodeURLParameter() })
            same(t, { t.encodeURLParameter(spaceToPlus = true) })
            same(t, { t.encodeURLPathPart() })
            same(t, { t.encodeURLPath() })
            same(t, { t.encodeURLPath(encodeSlash = true, encodeEncoded = false) })
            same(t, { t.encodeURLQueryComponent() })
            same(t, { t.encodeURLQueryComponent(encodeFull = true, spaceToPlus = true) })
            val enc = t.encodeURLParameter()
            for (d in listOf(t, enc, "$enc+%2B", "%E3%81%B5%E3%81%9F+%20", "%zz", "%4", "a+b%20c")) {
                same(d, { d.decodeURLPart() })
                same(d, { d.decodeURLQueryComponent() })
                same(d, { d.decodeURLQueryComponent(plusIsSpace = true) })
            }
        }
    }

    @Test
    fun query_and_form_match() {
        val queries = listOf(
            "", "a=1", "a=1&a=2&b=", "a&b&c=", "=v", "a==b", "ふ=た+ば%20ちゃん", "a=%zz", "a=1;b=2", "&&a=1&&",
            "q=a+b&r=c%2Bd",
        )
        for (q in queries) {
            same(q, { parseQueryString(q).entries().map { it.key to it.value } })
            same(q, { parseQueryString(q, decode = false).entries().map { it.key to it.value } })
        }
        val pairs = listOf("mode" to "regist", "com" to "ふたば ちゃん+&=%", "empty" to "", "nul" to null, "a b" to "c d")
        same(pairs, { pairs.formUrlEncode() })
        same(pairs, {
            Parameters.build { append("a", "1 2"); append("a", "ふ"); appendAll("b", listOf("x", "y")) }.formUrlEncode()
        })
        same("parameters{}", {
            parameters { append("x", "1"); set("y", "2") }.let { listOf(it["x"], it.getAll("y"), it.names(), it.isEmpty(), it.contains("X")) }
        })
    }

    @Test
    fun headers_match() {
        same("headersOf", {
            headersOf(HttpHeaders.ContentType to listOf("text/html"), "x-A" to listOf("1", "2")).let {
                listOf(it["content-type"], it.getAll("X-a"), it.names(), it.entries().map { e -> e.key to e.value }, it.toString())
            }
        })
        same("headersOf single", { headersOf("Set-Cookie", "a=b").let { listOf(it["set-cookie"], it.toString()) } })
        same("headers{}", {
            Headers.build { append("A", "1"); append("a", "2"); set("B", "3") }.let { listOf(it.getAll("A"), it["b"], it.toString()) }
        })
        same("HttpHeaders names", {
            with(HttpHeaders) { listOf(Accept, AcceptEncoding, AcceptLanguage, AcceptRanges, Authorization, CacheControl, Connection, ContentDisposition, ContentEncoding, ContentLength, ContentRange, ContentType, Cookie, ETag, Expires, Host, IfModifiedSince, IfNoneMatch, LastModified, Location, Origin, Pragma, Range, Referrer, RetryAfter, SetCookie, TransferEncoding, UserAgent, Vary, AccessControlAllowOrigin) }
        })
    }

    @Test
    fun status_method_content_type_match() {
        for (code in listOf(100, 200, 204, 206, 299, 300, 301, 304, 400, 403, 404, 410, 429, 499, 500, 503, 599, 999)) {
            same(code, { HttpStatusCode.fromValue(code).let { listOf(it, it.value, it.description, it.isSuccess()) } })
        }
        same("status eq", { HttpStatusCode(404, "x") == HttpStatusCode.NotFound })
        for (m in listOf("GET", "POST", "HEAD", "PUT", "DELETE", "PATCH", "OPTIONS", "get", "PROPFIND")) {
            same(m, { HttpMethod.parse(m).let { listOf(it, it.value, it.supportsRequestBody) } })
        }
        val cts = listOf(
            "text/html", "text/html; charset=Shift_JIS", "TEXT/HTML;CHARSET=\"utf-8\"", "application/json",
            "multipart/form-data; boundary=----abc", "image/*", "*/*", "bogus", "", "text/html; a=\"q;uo\"; b=c",
            "application/x-www-form-urlencoded",
        )
        for (c in cts) {
            same(c, {
                ContentType.parse(c).let { listOf(it, it.contentType, it.contentSubtype, it.parameters, it.charset(), it.withoutParameters(), it.withCharset(Charsets.UTF_8), it.match(ContentType.Text.Any), it.match("text/html")) }
            })
        }
        same("constants", {
            listOf(ContentType.Text.Html, ContentType.Text.Plain, ContentType.Application.Json, ContentType.Application.FormUrlEncoded, ContentType.Application.OctetStream, ContentType.MultiPart.FormData, ContentType.Image.JPEG, ContentType.Image.PNG, ContentType.Image.GIF, ContentType.Video.MP4)
        })
    }

    private fun describe(c: Cookie) = listOf(c.name, c.value, c.encoding.name, c.maxAge, c.expires?.timestamp, c.domain, c.path, c.secure, c.httpOnly, c.extensions)

    @Test
    fun cookies_match() {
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
            same(h, { describe(parseServerSetCookieHeader(h)) })
            same("render $h", { renderSetCookieHeader(parseServerSetCookieHeader(h)) })
            same("client $h", { parseClientCookiesHeader(h) })
        }
        for (enc in CookieEncoding.entries) {
            for (v in listOf("plain", "a b", "ふたば", "a;b", "\"q\"", "")) {
                same("$enc $v", { encodeCookieValue(v, enc) })
                same("$enc decode $v", { decodeCookieValue(v, enc) })
                same("$enc render $v", {
                    renderSetCookieHeader(Cookie("n", v, enc, maxAge = 10, expires = GMTDate(1_700_000_000_000L), domain = "d.example", path = "/p", secure = true, httpOnly = true, extensions = mapOf("SameSite" to "Lax", "Flag" to null)))
                })
            }
        }
    }

    @Test
    fun dates_match() {
        val dates = listOf(
            "Sun, 06 Nov 1994 08:49:37 GMT", "Wed, 21 Oct 2037 07:28:00 GMT", "Thu, 01 Jan 1970 00:00:00 GMT",
            "  Mon, 29 Feb 2016 23:59:59 GMT  ", "Sunday, 06-Nov-94 08:49:37 GMT", "Sun Nov  6 08:49:37 1994",
            "Sun, 06-Nov-1994 08:49:37 GMT", "garbage", "", "Sun, 06 Nov 1994 08:49:37",
        )
        for (d in dates) {
            same(d, { d.fromHttpToGmtDate().let { listOf(it.timestamp, it.toHttpDate(), it) } })
            same("cookie $d", { d.fromCookieToGmtDate().timestamp })
        }
        for (ts in listOf(0L, 1L, 784111777000L, 1_700_000_000_123L, 2_200_000_000_000L, -86_400_000L, 253402300799999L)) {
            same(ts, {
                GMTDate(ts).let { listOf(it, it.toHttpDate(), it.dayOfWeek, it.dayOfYear, it.month, it.year, it.truncateToSeconds(), it < GMTDate(ts + 1)) }
            })
        }
        same("components", { GMTDate(37, 49, 8, 6, Month.NOVEMBER, 1994).timestamp })
    }
}
