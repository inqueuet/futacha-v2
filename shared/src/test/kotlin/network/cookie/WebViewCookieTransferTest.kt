package com.valoser.futacha.shared.network.cookie

import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.StoredCookie
import com.valoser.futacha.shared.network.url.Url
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A cookie that crosses into a WebView and back keeps the safety it had: no wider scope (domain, path), no longer
 * lifetime, no protective attribute (HttpOnly, Secure) lost, and the safe side when the WebView does not tell (its
 * header has no attributes). Every combination of the attributes is tried.
 */
class WebViewCookieTransferTest {
    private val now = 1_800_000_000_000L

    private data class Shape(val hostOnly: Boolean, val path: String, val secure: Boolean, val httpOnly: Boolean, val expiresIn: Long?)

    private val shapes = buildList {
        for (hostOnly in listOf(true, false)) for (path in listOf("/", "/search")) for (secure in listOf(true, false))
            for (httpOnly in listOf(true, false)) for (expiresIn in listOf(null, 1_500L, 90_000_000L, 0L, -1L))
                add(Shape(hostOnly, path, secure, httpOnly, expiresIn))
    }

    private fun stored(shape: Shape, name: String = "sid", value: String = "v1") = StoredCookie(
        name = name,
        value = value,
        domain = "lens.example.com",
        path = shape.path,
        hostOnly = shape.hostOnly,
        expiresAtMillis = shape.expiresIn?.let { now + it },
        secure = shape.secure,
        httpOnly = shape.httpOnly,
        extensions = mapOf("SameSite" to "Lax"),
        createdAtMillis = now - 10,
    )

    @Test fun intoAWebViewEveryAttributeIsKeptAndNoLifetimeGrows() {
        var accepted = 0
        shapes.forEach { shape ->
            val out = webViewSetCookies(listOf(stored(shape)), now).single()
            val over = shape.expiresIn != null && shape.expiresIn < 1_000L
            if (over) {
                assertEquals(WebViewCookieOut.Refused("sid", WebViewCookieRefusal.EXPIRED), out, "$shape")
                return@forEach
            }
            accepted++
            val header = (out as WebViewCookieOut.Accepted).cookie.header
            val read = parseServerSetCookieHeader(header)
            assertEquals("sid" to "v1", read.name to read.value, "$shape $header")
            assertEquals(shape.httpOnly, read.httpOnly, "HttpOnly: $shape $header")
            assertEquals(shape.secure, read.secure, "Secure: $shape $header")
            assertEquals(shape.path, read.path, "Path: $shape $header")
            assertEquals(if (shape.hostOnly) null else "lens.example.com", read.domain, "Domain: $shape $header")
            assertEquals("Lax", read.extensions["SameSite"], "SameSite: $shape $header")
            if (shape.expiresIn == null) {
                assertEquals(null, read.maxAge, "a session cookie stays one: $shape $header")
            } else {
                val maxAge = checkNotNull(read.maxAge) { "a cookie with an expiry keeps one: $shape $header" }
                assertTrue(maxAge * 1000L <= shape.expiresIn && maxAge >= 1, "lifetime $maxAge s for ${shape.expiresIn} ms: $header")
            }
        }
        assertEquals(shapes.count { it.expiresIn == null || it.expiresIn >= 1_000L }, accepted)
    }

    @Test fun aNameOrValueThatWouldAddAnAttributeIsNeverSent() {
        val shape = shapes.first()
        listOf("v; Domain=example.com", "v,x", "v\nSet-Cookie: x=1").forEach { value ->
            assertEquals(
                WebViewCookieOut.Refused("sid", WebViewCookieRefusal.UNSAFE_TEXT),
                webViewSetCookies(listOf(stored(shape, value = value)), now).single(),
                value,
            )
        }
    }

    /**
     * Every text of a stored cookie that the WebView line carries (name, value, path, domain on a domain cookie, SameSite),
     * with each text that could add an attribute of its own: the cookie is refused, or the line read back has no attribute
     * the jar's cookie did not have. A quoted Path `/x;Domain=…;Max-Age=…` once made a host-only session cookie a lasting
     * domain cookie.
     */
    @Test fun noTextOfAStoredCookieAddsAnAttribute() {
        val texts: Map<String, (StoredCookie, String) -> StoredCookie> = mapOf(
            "name" to { c, t -> c.copy(name = "sid$t") },
            "value" to { c, t -> c.copy(value = "v$t") },
            "path" to { c, t -> c.copy(path = "/x$t") },
            "domain" to { c, t -> c.copy(domain = "lens.example.com$t") },
            "SameSite" to { c, t -> c.copy(extensions = mapOf("SameSite" to "Lax$t")) },
        )
        val injected = listOf(";Domain=example.com;Max-Age=99999999", "; Domain=example.com", ",x=1", "\nSet-Cookie: x=1", "\u0000")
        var tried = 0
        for ((field, put) in texts) for (text in injected) for (shape in shapes.filter { it.expiresIn == null }) {
            val cookie = put(stored(shape), text)
            tried++
            when (val out = webViewSetCookies(listOf(cookie), now).single()) {
                is WebViewCookieOut.Refused -> assertEquals(WebViewCookieRefusal.UNSAFE_TEXT, out.reason, "$field $text $shape")
                is WebViewCookieOut.Accepted -> {
                    val read = parseServerSetCookieHeader(out.cookie.header)
                    assertEquals(null, read.maxAge, "a session cookie stays one: $field $text ${out.cookie.header}")
                    assertEquals(if (shape.hostOnly) null else "lens.example.com", read.domain, "$field $text ${out.cookie.header}")
                    assertEquals(shape.path, read.path, "$field $text ${out.cookie.header}")
                }
            }
        }
        assertEquals(texts.size * injected.size * shapes.count { it.expiresIn == null }, tried)
    }

    /** The jar after an import: every cookie, by its key, with all its fields but the time it was made. */
    private suspend fun PersistentCookieStorage.contents() =
        listCookies().map { it.copy(createdAtMillis = 0) }.associateBy { Triple(it.domain, it.path, it.name) }

    @Test fun outOfAWebViewOnlyTheValueOfACookieTheJarHoldsChangesAndNothingWidens() = runBlocking {
        var stored = 0
        shapes.filter { it.expiresIn == null || it.expiresIn > 60_000L }.forEach { shape ->
            val storage = PersistentCookieStorage(InMemoryFileSystem(), "private/cookies/transfer-test.json")
            val pageUrl = if (shape.secure) "https://lens.example.com/search/by-image" else "http://lens.example.com/search/by-image"
            val cookie = stored(shape).copy(expiresAtMillis = shape.expiresIn?.let { System.currentTimeMillis() + it })
            storage.addCookie(
                Url("${if (shape.secure) "https" else "http"}://lens.example.com${shape.path}"),
                Cookie(
                    name = cookie.name, value = cookie.value, encoding = CookieEncoding.RAW,
                    expires = cookie.expiresAtMillis?.let(::GMTDate), domain = if (shape.hostOnly) null else cookie.domain,
                    path = cookie.path, secure = cookie.secure, httpOnly = cookie.httpOnly, extensions = cookie.extensions,
                ),
            )
            val before = storage.contents()
            assertEquals(1, before.size, "$shape")
            val count = CookieRepository(storage, com.valoser.futacha.shared.repository.NoWebViewCookies).importWebViewCookies(pageUrl, "sid=v2; seen=1; other=x")
            val after = storage.contents()
            assertEquals(1, count, "only the known cookie is stored: $shape")
            assertEquals(before.keys, after.keys, "no cookie is added and none moves: $shape")
            assertEquals(before.values.single().copy(value = "v2"), after.values.single(), "only the value changes: $shape")
            stored++
        }
        assertTrue(stored > 20, "the sweep stored $stored")
    }

    @Test fun aNameTheJarDoesNotHoldOrThatIsTwiceIsNotStored() = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), "private/cookies/transfer-test.json")
        storage.addCookie(Url("https://lens.example.com/"), Cookie(name = "a", value = "1", path = "/", secure = true))
        storage.addCookie(Url("https://lens.example.com/search"), Cookie(name = "b", value = "1", path = "/search", secure = true))
        storage.addCookie(Url("https://lens.example.com/"), Cookie(name = "b", value = "2", path = "/", secure = true))
        val before = storage.contents()
        val decisions = webViewCookiesToStore("https://lens.example.com/search", "a=1; a=2; b=3; c=4", storage.listCookies())
        assertEquals(
            listOf(
                WebViewCookieImport.Refused("a", WebViewCookieRefusal.AMBIGUOUS),
                WebViewCookieImport.Refused("b", WebViewCookieRefusal.AMBIGUOUS),
                WebViewCookieImport.Refused("c", WebViewCookieRefusal.UNKNOWN_SCOPE),
            ),
            decisions,
        )
        assertEquals(0, CookieRepository(storage, com.valoser.futacha.shared.repository.NoWebViewCookies).importWebViewCookies("https://lens.example.com/search", "a=1; a=2; b=3; c=4"))
        assertEquals(before, storage.contents())
    }

    /**
     * Every field of a stored cookie is decided by the transfer: a field added later fails here until the transfer
     * says what it does with it into a WebView and back.
     */
    @Test fun everyFieldOfAStoredCookieIsDecided() {
        val decided = setOf(
            "name", "value", "domain", "path", "hostOnly", "expiresAtMillis", "secure", "httpOnly", "extensions",
            // Not a cookie's own: when the jar made it, and whether it came from a backup with no scope (the jar keeps it).
            "createdAtMillis", "importedWithoutScope",
        )
        assertEquals(decided, fieldsOf(StoredCookie::class.java))
        assertEquals(setOf("held", "value"), fieldsOf(WebViewCookieImport.Store::class.java), "an import changes a value only")
    }

    private fun fieldsOf(type: Class<*>): Set<String> =
        type.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
}
