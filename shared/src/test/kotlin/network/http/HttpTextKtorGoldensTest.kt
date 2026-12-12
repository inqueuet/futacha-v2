package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.KtorGoldens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 11-D1c: header names, status texts, media types and response headers against the Ktor 3.6.2 goldens. Passed over
 * (gone with the copy): HttpMethod (methods are plain strings now), HttpStatusCode equality, ContentType parameters,
 * charset and withCharset, the header names the app never uses, Headers' toString and builder.
 */
class HttpTextKtorGoldensTest {
    @Test fun headers_match() {
        val g = KtorGoldens("headers_match")
        val sample = headersOf(HttpHeaders.ContentType to listOf("text/html"), "x-A" to listOf("1", "2"))
        assertTrue(g.next("headersOf").startsWith("[${sample["content-type"]}, ${sample.getAll("X-a")}, "))
        assertTrue(g.next("headersOf single").startsWith("[${headersOf("Set-Cookie", "a=b")["set-cookie"]}, "))
        g.skip("headers{}")
        val names = g.next("HttpHeaders names").removeSurrounding("[", "]").split(", ")
        val ours = with(HttpHeaders) {
            listOf(Accept, AcceptEncoding, AcceptLanguage, AcceptRanges, Authorization, CacheControl, ContentDisposition, ContentEncoding,
                ContentLength, ContentRange, ContentType, ETag, IfModifiedSince, IfNoneMatch, LastModified, Location, Origin, Pragma, Range,
                Referrer, RetryAfter, UserAgent)
        }
        for (name in ours) assertTrue(name in names, name)
        g.assertAllRead()
    }

    @Test fun status_method_content_type_match() {
        val g = KtorGoldens("status_method_content_type_match")
        for (code in listOf(100, 200, 204, 206, 299, 300, 301, 304, 400, 403, 404, 410, 429, 499, 500, 503, 599, 999)) {
            val recorded = g.next(code)
            assertTrue(recorded.startsWith("[${httpStatusText(code)}, $code, "), "$code: $recorded")
            assertEquals(recorded.removeSuffix("]").substringAfterLast(", ").toBoolean(), code in 200..299, "$code")
        }
        g.skip("status eq")
        for (m in listOf("GET", "POST", "HEAD", "PUT", "DELETE", "PATCH", "OPTIONS", "get", "PROPFIND")) g.skip(m)
        val cts = listOf(
            "text/html", "text/html; charset=Shift_JIS", "TEXT/HTML;CHARSET=\"utf-8\"", "application/json",
            "multipart/form-data; boundary=----abc", "image/*", "*/*", "bogus", "", "text/html; a=\"q;uo\"; b=c",
            "application/x-www-form-urlencoded",
        )
        for (c in cts) {
            val recorded = g.next(c)
            if (recorded.startsWith("throws")) {
                val e = assertFailsWith<BadContentTypeFormatException>(c) { MimeType.parse(c) }
                assertEquals(recorded, "throws ${e::class.simpleName}")
                continue
            }
            val parts = recorded.removePrefix("[").split(", ")
            val parsed = MimeType.parse(c)
            assertEquals(parts[1], parsed.type, c)
            assertEquals(parts[2], parsed.subtype, c)
            if (';' !in c) assertEquals(parts[0], parsed.toString(), c)
        }
        val constants = g.next("constants").removeSurrounding("[", "]").split(", ")
        assertEquals(listOf(constants[0], constants[4], constants[6], constants[7], constants[8], constants[9]),
            listOf(MimeType.Html, MimeType.OctetStream, MimeType.Jpeg, MimeType.Png, MimeType.Gif, MimeType.Mp4).map { it.toString() })
        g.assertAllRead()
    }
}
