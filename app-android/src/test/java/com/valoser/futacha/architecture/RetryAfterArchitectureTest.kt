package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The `Retry-After` header is read only by `retryAfterMillis`/`retryAfterSeconds` (network/http/RetryAfter.kt), which
 * take both of its forms: seconds and an HTTP date. The image and original-media retries read it as seconds only, so a
 * server that said when to come back by a date was retried within a second or two.
 */
class RetryAfterArchitectureTest {
    @Test fun everyReadOfTheHeaderGoesThroughTheSharedReader() {
        val breaking = ProductionCode.files.filterNot { it.name in OWNERS }.flatMap { file ->
            breaches(file.text).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("Retry-After read outside RetryAfter.kt", emptyList<String>(), breaking)
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val earlier = """
            val serverDelay = (failure as? HttpException)?.response?.headers?.get("Retry-After")
                ?.toLongOrNull()?.coerceIn(0, 90)?.times(1000)
            val serverDelay = (failure as? HttpException)?.response?.headers?.get(HttpHeaders.RetryAfter)
                ?.toLongOrNull()
            return AimogeWriteAnswer(response.status, text, parseRetryAfterSeconds(response.headers[HttpHeaders.RetryAfter]))
        """
        assertEquals(3, breaches(earlier).size)
        val now = """
            val serverDelay = retryAfterMillis(
                (failure as? HttpException)?.response?.headers?.get("Retry-After"),
                now, capMillis = 90_000,
            )
            val retry = retryAfterMillis(headers["Retry-After"], time, OPENAI_RETRY_AFTER_CAP_MILLIS)
            // A comment may name "Retry-After".
            add("APIの待機指定（Retry-After）")
        """
        assertEquals(emptyList<String>(), breaches(now))
    }

    /**
     * The cookies' lenient date reading rolls a day past its month over (11月36日 is 12月6日); a wait read that way
     * looked like a date the server sent. It stays inside the cookie code, and the wait uses the strict reader.
     */
    @Test fun theLenientCookieDateIsReadOnlyByTheCookies() {
        val found = ProductionCode.files.filter { it.nameWithExtension != "SetCookie.kt" && LENIENT.containsMatchIn(it.text) }
            .map { it.nameWithExtension }
        assertEquals("lenient date readers outside the cookie code", emptyList<String>(), found)
        val earlier = "val at = runCatching { text.fromHttpToGmtDate().timestamp }.getOrNull() ?: return null"
        assertEquals(true, LENIENT.containsMatchIn(earlier))
        assertEquals(true, ProductionCode.files.single { it.nameWithExtension == "RetryAfter.kt" }.text.contains("httpDateMillis("))
    }

    private fun breaches(code: String): List<String> {
        val lines = code.lines()
        return lines.indices.filter { at ->
            val line = lines[at].substringBefore("//")
            READ.containsMatchIn(line) &&
                !READER.containsMatchIn(line.substringBefore("Retry")) &&
                (at == 0 || !lines[at - 1].trimEnd().let { READER.containsMatchIn(it) && it.endsWith("(") })
        }.map { lines[it].trim() }
    }

    private companion object {
        val OWNERS = setOf("RetryAfter", "HttpHeaders")
        val READ = Regex("""HttpHeaders\.RetryAfter\b|"Retry-After"""")
        val READER = Regex("""\bretryAfter(Millis|Seconds)\(""")
        val LENIENT = Regex("""\bfrom(Http|Cookie)ToGmtDate\(""")
    }
}
