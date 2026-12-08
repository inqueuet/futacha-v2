package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.StoredCookie
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Phase 10 design 10-3 step 1: how a `Set-Cookie` header received by today's Ktor client (HttpCookies plugin and
 * [PersistentCookieStorage]) ends up as a [StoredCookie]. This is the baseline the OkHttp parser
 * must reproduce value for value. 10-4: runs on both stacks; the OkHttp hop interceptor hands the raw headers to
 * `CookieStore.save`, which parses them with the same rules.
 */
class SetCookieParsePinTest {
    private val stack = HttpStack.OkHttp

    private data class Pinned(
        val name: String,
        val value: String,
        val domain: String,
        val path: String,
        val hostOnly: Boolean,
        val secure: Boolean,
        val httpOnly: Boolean,
        val extensions: Map<String, String>,
        /** expiresAtMillis - createdAtMillis, or null for a session cookie. */
        val lifetimeMillis: Long?,
    )

    private fun StoredCookie.pinned() = Pinned(
        name, value, domain, path, hostOnly, secure, httpOnly, extensions,
        expiresAtMillis?.let { it - createdAtMillis },
    )

    private fun receive(url: String, setCookie: String): List<Pinned> = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem())
        // 10-4: the hop interceptor stores what the OkHttp stack received; the values must be the same.
        val fake = FakeHttp(stack, okHttp = { addInterceptor(FutabaHopInterceptor(storage)) }) {
            respond("ok", headers = mapOf("Set-Cookie" to setCookie))
        }
        fake.use { it.http.execute(HttpRequestSpec(HttpMethodName.GET, url)) { } }
        storage.listCookies().map { it.pinned() }
    }

    private fun session(
        name: String, value: String, domain: String = "may.2chan.net", path: String = "/", hostOnly: Boolean = true,
        secure: Boolean = false, httpOnly: Boolean = false, extensions: Map<String, String> = emptyMap(),
        lifetimeMillis: Long? = null,
    ) = Pinned(name, value, domain, path, hostOnly, secure, httpOnly, extensions, lifetimeMillis)

    private val url = "https://may.2chan.net/b/res/123.htm"

    @Test fun plainCookie() =
        assertEquals(listOf(session("cxyl", "abc")), receive(url, "cxyl=abc"))

    @Test fun maxAgeGivesTheLifetime() =
        assertEquals(listOf(session("a", "1", lifetimeMillis = 3_600_000L)), receive(url, "a=1; Max-Age=3600"))

    @Test fun maxAgeWinsOverExpires() =
        assertEquals(
            listOf(session("a", "1", lifetimeMillis = 60_000L)),
            receive(url, "a=1; Expires=Wed, 01 Jan 2120 00:00:00 GMT; Max-Age=60"),
        )

    @Test fun maxAgeZeroDeletes() = assertEquals(emptyList(), receive(url, "a=1; Max-Age=0"))

    @Test fun expiresInThePastDeletes() =
        assertEquals(emptyList(), receive(url, "a=1; Expires=Thu, 01 Jan 1970 00:00:01 GMT"))

    @Test fun leadingDotOfDomainIsDropped() =
        assertEquals(listOf(session("a", "1", domain = "2chan.net", hostOnly = false)), receive(url, "a=1; Domain=.2chan.net"))

    @Test fun domainOfAnotherSiteIsRejected() = assertEquals(emptyList(), receive(url, "a=1; Domain=example.com"))

    @Test fun explicitPathIsKept() =
        assertEquals(listOf(session("a", "1", path = "/b")), receive(url, "a=1; Path=/b"))

    @Test fun relativePathGetsALeadingSlash() =
        assertEquals(listOf(session("a", "1", path = "/b")), receive(url, "a=1; Path=b"))

    @Test fun secureAndHttpOnlyFlags() =
        assertEquals(
            listOf(session("a", "1", secure = true, httpOnly = true)),
            receive(url, "a=1; Secure; HttpOnly"),
        )

    @Test fun sameSiteIsKeptAsAnExtension() =
        assertEquals(
            listOf(session("a", "1", extensions = mapOf("SameSite" to "Lax"))),
            receive(url, "a=1; SameSite=Lax"),
        )

    @Test fun brokenExpiresDate() =
        assertEquals(listOf(session("a", "1")), receive(url, "a=1; Expires=not a date"))

    @Test fun quotesAroundTheValueAreRemoved() =
        assertEquals(listOf(session("a", "x y")), receive(url, "a=\"x y\""))
}
