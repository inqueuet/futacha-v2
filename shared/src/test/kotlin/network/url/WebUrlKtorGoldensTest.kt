package com.valoser.futacha.shared.network.url

import com.valoser.futacha.shared.network.KtorGoldens
import kotlin.test.Test

/**
 * 11-D1b/c: the own URL code (WebUrl, UrlCodec) against the Ktor 3.6.2 goldens that pinned the copy it replaces. The
 * checks run in the recorded order with the recorded inputs. A few of Ktor's derived properties that the app no longer
 * has (Url.authority, fullPath, protocolWithAuthority, …; the builder's decoded setters; appendPathSegments) are written
 * below by Ktor's own rule, so each recorded line is still compared whole.
 */
class WebUrlKtorGoldensTest {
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

    // Ktor's derived properties, by its rules (URLUtils.kt, Url.kt of 3.6.2).
    private val Url.encodedUserAndPassword: String
        get() = if (encodedUser == null) "" else buildString {
            append(encodedUser)
            if (encodedPassword != null) append(':').append(encodedPassword)
            append('@')
        }
    private val Url.hostWithPort: String get() = "$host:$port"
    private val Url.hostWithPortIfSpecified: String
        get() = if (specifiedPort == DEFAULT_PORT || specifiedPort == protocol.defaultPort) host else hostWithPort
    private val Url.authority: String get() = encodedUserAndPassword + hostWithPortIfSpecified
    private val Url.isSecure: Boolean get() = protocol.name == "https" || protocol.name == "wss"
    private val Url.encodedPathAndQuery: String
        get() {
            val s = toString()
            val pathStart = s.indexOf('/', protocol.name.length + 3)
            if (pathStart == -1) return ""
            val queryEnd = s.indexOf('#', pathStart)
            return if (queryEnd == -1) s.substring(pathStart) else s.substring(pathStart, queryEnd)
        }
    private val Url.fullPath: String
        get() = buildString {
            if (encodedPath.isNotBlank() && !encodedPath.startsWith("/")) append('/')
            append(encodedPath)
            if (encodedQuery.isNotEmpty() || trailingQuery) append('?')
            append(encodedQuery)
        }
    private val Url.protocolWithAuthority: String get() = "${protocol.name}://$encodedUserAndPassword$hostWithPortIfSpecified"

    private fun parseUrl(urlString: String): Url? = try {
        URLBuilder(urlString).takeIf { it.host.isNotEmpty() }?.build()
    } catch (_: Exception) {
        null
    }

    private fun describe(u: Url) = listOf(
        u.toString(), u.protocol.name, u.protocol.defaultPort, u.host, u.port, u.specifiedPort, u.encodedPath,
        u.encodedQuery, u.encodedFragment, u.fragment, u.user, u.password, u.encodedUser, u.encodedPassword,
        u.segments, u.rawSegments, u.parameters.entries().map { it.key to it.value }, u.trailingQuery,
        u.authority, u.isSecure, u.encodedPathAndQuery,
        u.fullPath, u.hostWithPort, u.protocolWithAuthority,
    )

    @Test fun url_parsing_matches() {
        val g = KtorGoldens("url_parsing_matches")
        for (s in urls) {
            g.same(s) { describe(Url(s)) }
            g.same(s) { parseUrl(s)?.let(::describe) }
        }
        g.assertAllRead()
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

    // The builder's decoded setters and appendPathSegments, by Ktor's rules (URLBuilder.kt of 3.6.2).
    private fun URLBuilder.setFragment(value: String) { encodedFragment = value.encodeURLQueryComponent() }
    private fun URLBuilder.setUser(value: String) { encodedUser = value.encodeURLParameter() }
    private fun URLBuilder.setPassword(value: String) { encodedPassword = value.encodeURLParameter() }
    private fun URLBuilder.appendPathSegments(vararg components: String): URLBuilder {
        val segments = components.toList().flatMap { it.split('/') }.map { it.encodeURLPathPart() }
        val endsWithSlash = encodedPathSegments.size > 1 && encodedPathSegments.last().isEmpty() && segments.isNotEmpty()
        val startWithSlash = segments.size > 1 && segments.first().isEmpty() && encodedPathSegments.isNotEmpty()
        encodedPathSegments = when {
            endsWithSlash && startWithSlash -> encodedPathSegments.dropLast(1) + segments.drop(1)
            endsWithSlash -> encodedPathSegments.dropLast(1) + segments
            startWithSlash -> encodedPathSegments + segments.drop(1)
            else -> encodedPathSegments + segments
        }
        return this
    }

    @Test fun takeFrom_and_builder_match() {
        val g = KtorGoldens("takeFrom_and_builder_match")
        for (base in bases) for (rel in relatives) {
            g.same("$base + $rel") { URLBuilder(base).takeFrom(rel).buildString() }
            g.same("$base + $rel (build)") { describe(URLBuilder(base).takeFrom(rel).build()) }
        }
        for (base in bases + urls) {
            g.same("builder edits $base") {
                URLBuilder(base).apply {
                    protocol = URLProtocol.HTTPS
                    host = "img.2chan.net"
                    port = 0
                    encodedPath = "/b/src/a b%20c.png"
                    parameters.append("ふた", "ば ちゃん+&=")
                    parameters.append("k", "v")
                    setFragment("frag ment")
                    setUser("u ser")
                    setPassword("p@ss")
                }.let { listOf(it.buildString(), it.authority, it.encodedPathSegments, it.encodedParameters.entries().map { e -> e.key to e.value }) }
            }
            g.same("appendPathSegments $base") { URLBuilder(base).appendPathSegments("a/b", "c d", "ふ").buildString() }
        }
        g.same("URLProtocol") { listOf("http", "HTTPS", "ws", "wss", "socks", "file", "unknown").map { URLProtocol.createOrDefault(it) } }
        g.assertAllRead()
    }

    private val texts = listOf(
        "", "abc", "a b", "a+b", "a%b", "%41", "100%", "ふたば☆ちゃんねる", "ｆｕｌｌ－ｗｉｄｔｈ　space", "😀 emoji",
        "a/b?c=d&e=f#g", "~-._!*'();:@&=+$,/?#[]", "\\back\\", "tab\tnewline\n", "日本語 テキスト+記号%",
    )

    @Test fun codecs_match() {
        val g = KtorGoldens("codecs_match")
        for (t in texts) {
            g.same(t) { t.encodeURLParameter() }
            g.same(t) { t.encodeURLParameter(spaceToPlus = true) }
            g.same(t) { t.encodeURLPathPart() }
            g.same(t) { t.encodeURLPath() }
            g.same(t) { t.encodeURLPath(encodeSlash = true, encodeEncoded = false) }
            g.same(t) { t.encodeURLQueryComponent() }
            g.same(t) { t.encodeURLQueryComponent(encodeFull = true, spaceToPlus = true) }
            val enc = t.encodeURLParameter()
            for (d in listOf(t, enc, "$enc+%2B", "%E3%81%B5%E3%81%9F+%20", "%zz", "%4", "a+b%20c")) {
                g.same(d) { d.decodeURLPart() }
                g.same(d) { d.decodeURLQueryComponent() }
                g.same(d) { d.decodeURLQueryComponent(plusIsSpace = true) }
            }
        }
        g.assertAllRead()
    }

    @Test fun query_and_form_match() {
        val g = KtorGoldens("query_and_form_match")
        val queries = listOf(
            "", "a=1", "a=1&a=2&b=", "a&b&c=", "=v", "a==b", "ふ=た+ば%20ちゃん", "a=%zz", "a=1;b=2", "&&a=1&&",
            "q=a+b&r=c%2Bd",
        )
        for (q in queries) {
            g.same(q) { parseQueryString(q).entries().map { it.key to it.value } }
            g.same(q) { parseQueryString(q, decode = false).entries().map { it.key to it.value } }
        }
        val pairs = listOf("mode" to "regist", "com" to "ふたば ちゃん+&=%", "empty" to "", "nul" to null, "a b" to "c d")
        g.same(pairs) { pairs.formUrlEncode() }
        g.same(pairs) { Parameters.build { append("a", "1 2"); append("a", "ふ"); appendAll("b", listOf("x", "y")) }.formUrlEncode() }
        g.same("parameters{}") {
            Parameters.build { append("x", "1"); set("y", "2") }.let { listOf(it["x"], it.getAll("y"), it.names(), it.isEmpty(), it.contains("X")) }
        }
        g.assertAllRead()
    }
}
