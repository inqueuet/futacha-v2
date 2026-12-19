package com.valoser.futacha.shared.network.cookie

import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.url.Url
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A repeated name is never hidden by a limit: the pair limit, the value length and the whole header's size are tried
 * just below, at and above each, with the repeated name first and last, and the jar's value is checked afterwards.
 */
class WebViewCookieHeaderTest {
    private val url = "https://lens.example.com/"

    /** The jar's value of "a" after importing [header] over a jar that holds a=old. */
    private fun afterImport(header: String): String = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), "private/cookies/header-test.json")
        storage.addCookie(Url(url), Cookie(name = "a", value = "old", path = "/", secure = true))
        CookieRepository(storage, com.valoser.futacha.shared.repository.NoWebViewCookies).importWebViewCookies(url, header)
        storage.listCookies().single { it.name == "a" }.value
    }

    private fun others(count: Int) = (1..count).map { "b$it=x" }

    @Test fun aRepeatedNameIsSeenAtEveryPairCountInBothOrders() {
        var cases = 0
        for (total in listOf(127, 128, 129, 130)) {
            val filler = others(total - 2)
            listOf(listOf("a=new") + filler + "a=other", listOf("a=new", "a=other") + filler, filler + "a=new" + "a=other").forEach { parts ->
                assertEquals("old", afterImport(parts.joinToString("; ")), "$total pairs: ${parts.first()} .. ${parts.last()}")
                cases++
            }
        }
        assertEquals(12, cases)
    }

    @Test fun aRepeatedNameIsSeenWhateverTheLengthOfEitherValue() {
        for (length in listOf(2_047, 2_048, 2_049)) {
            val long = "z".repeat(length)
            assertEquals("old", afterImport("a=new; a=$long"), "second value $length")
            assertEquals("old", afterImport("a=$long; a=new"), "first value $length")
        }
    }

    @Test fun withoutARepeatTheLimitsHoldAtTheirEdges() {
        assertEquals("new", afterImport((listOf("a=new") + others(127)).joinToString("; ")), "128 pairs")
        assertEquals("old", afterImport((listOf("a=new") + others(128)).joinToString("; ")), "129 pairs: none taken")
        assertEquals("z".repeat(2_048), afterImport("a=" + "z".repeat(2_048)))
        assertEquals("old", afterImport("a=" + "z".repeat(2_049)))
        val prefix = "a=new; c="
        val atLimit = prefix + "z".repeat(MAX_WEBVIEW_COOKIE_HEADER_CHARS - prefix.length)
        assertEquals(MAX_WEBVIEW_COOKIE_HEADER_CHARS, atLimit.length)
        assertEquals(WebViewCookieHeader.Refused(WebViewCookieRefusal.HEADER_TOO_LARGE), readWebViewCookieHeader(atLimit + "z"))
        assertEquals(listOf("a" to "new"), (readWebViewCookieHeader(atLimit) as WebViewCookieHeader.Read).usable)
    }

    /** The two cases the audit found. */
    @Test fun theAuditedCasesKeepTheOldValue() {
        assertEquals("old", afterImport("a=new; " + (1..127).joinToString("; ") { "b$it=x" } + "; a=other"))
        assertEquals("old", afterImport("a=new; a=" + "z".repeat(2_049)))
    }
}
