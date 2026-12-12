package com.valoser.futacha.shared.network.cookie

import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * SEC-04: a character above U+00FF in a cookie date is neither a delimiter nor a non-delimiter, so the parser's loop
 * never advanced and one OkHttp thread spun for ever. Each parse runs on a daemon thread with a time limit, so a
 * regression fails the test instead of hanging the run.
 */
class CookieDateParserLoopTest {
    private fun <T> within(seconds: Long = 5, block: () -> T): T {
        var result: Result<T>? = null
        val thread = Thread { result = runCatching(block) }.apply { isDaemon = true; start() }
        thread.join(TimeUnit.SECONDS.toMillis(seconds))
        assertTrue(!thread.isAlive, "the parse did not finish within $seconds s")
        return result!!.getOrThrow()
    }

    @Test fun aCookieDateWithACharacterAboveLatin1Ends() {
        within { runCatching { "Wed, 21 Oct 2026 07:28:00 GMT日".fromCookieToGmtDate() } }
        within { runCatching { "日".fromCookieToGmtDate() } }
    }

    @Test fun aSetCookieWithSuchAnExpiresIsStillParsed() {
        val cookie = within { parseServerSetCookieHeader("a=1; Expires=日本; Path=/") }
        assertEquals("a", cookie.name)
        assertEquals("1", cookie.value)
        assertNull(cookie.expires)
        // The date itself is still read when the extra character only stands beside it.
        assertNotNull(within { parseServerSetCookieHeader("a=1; Expires=Wed, 21 Oct 2026 07:28:00 GMT 日") }.expires)
    }
}
