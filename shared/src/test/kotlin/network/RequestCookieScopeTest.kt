package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.cookie.Cookie
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.futabaUse
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.url.Url
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A cookie a request carries for itself never reaches further than it was given for: the same host only (no other
 * host of the site, which the jar's site-wide cookies reach), the path or one under it, on every hop of a redirect;
 * it takes the jar's cookie of the same name only on those hops, and it is never stored.
 */
class RequestCookieScopeTest {
    @Test fun itAppliesToItsHostAndPathOnly() {
        val cookie = RequestCookie("cxyl", "5x60x16x0x1", "may.2chan.net", "/b")
        val cases = listOf(
            ("may.2chan.net" to "/b") to true, ("may.2chan.net" to "/b/") to true, ("may.2chan.net" to "/b/futaba.php") to true,
            ("MAY.2chan.net" to "/b/futaba.php") to true, ("may.2chan.net" to "/bb/futaba.php") to false,
            ("may.2chan.net" to "/") to false, ("may.2chan.net" to "/c/futaba.php") to false,
            ("dec.2chan.net" to "/b/futaba.php") to false, ("evil.example" to "/b/futaba.php") to false,
            ("may.2chan.net.evil.example" to "/b/") to false,
        )
        for ((hop, expected) in cases) assertEquals(expected, cookie.appliesTo(hop.first, hop.second), hop.toString())
        val root = RequestCookie("a", "1", "may.2chan.net", "/")
        assertEquals(true, root.appliesTo("may.2chan.net", "/anything"))
    }

    @Test fun everyHopOfARedirectGetsItOnlyWithinItsScope() = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), "cookies.json")
        storage.addCookie(Url("https://may.2chan.net/b/"), Cookie(name = "cxyl", value = "jar", domain = ".2chan.net", path = "/"))
        storage.addCookie(Url("https://may.2chan.net/b/"), Cookie(name = "posttime", value = "1", domain = ".2chan.net", path = "/"))
        val sent = mutableListOf<Pair<String, String?>>()
        val client = FakeHttp(HttpStack.OkHttp, okHttp = { futabaUse(storage) }) { request ->
            sent += "${request.host}${request.encodedPath}" to request.header("Cookie")
            when ("${request.host}${request.encodedPath}") {
                "may.2chan.net/b/futaba.php" -> respond("", 302, mapOf("Location" to "https://may.2chan.net/c/futaba.php"))
                "may.2chan.net/c/futaba.php" -> respond("", 302, mapOf("Location" to "https://dec.2chan.net/b/futaba.php"))
                else -> respond("ok")
            }
        }
        try {
            withRequestCookie(RequestCookie("cxyl", "own", "may.2chan.net", "/b")) {
                client.http.execute(HttpRequestSpec(HttpMethodName.GET, "https://may.2chan.net/b/futaba.php")) { }
            }
        } finally {
            client.close()
        }
        assertEquals(
            listOf(
                "may.2chan.net/b/futaba.php" to "posttime=1; cxyl=own",
                "may.2chan.net/c/futaba.php" to "cxyl=jar; posttime=1",
                "dec.2chan.net/b/futaba.php" to "cxyl=jar; posttime=1",
            ).map { (where, cookies) -> where to cookies.split("; ").sorted() },
            sent.map { (where, cookies) -> where to cookies.orEmpty().split("; ").sorted() },
        )
        assertEquals("jar", storage.listCookies().single { it.name == "cxyl" }.value)
    }
}
