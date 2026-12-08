package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.network.http.testing.BothStacksTest
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Phase 10 design 10-6 step 1: pins what the OpenAI client sends and how it treats a redirect and an oversized reply,
 * on both stacks. Nothing reaches OpenAI: the fake answers in-process and the key is a test value.
 */
class OpenAiStackPinTest(stack: HttpStack) : BothStacksTest(stack) {
    private fun post() = Post(id = "1", author = "a", subject = null, timestamp = "", messageHtml = "本文",
        imageUrl = null, thumbnailUrl = null, mail = null)

    private fun withService(handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse, block: suspend (OpenAiService, FakeHttp) -> Unit) {
        val fake = openAiFake(stack, handler)
        runBlocking {
            val store = AiConnectionStore(MemoryAiStorage(), run {
                var now = 0L
                OpenAiRequestQueue({ now }, { now += it }, { 0L })
            }).also {
                it.load()
                it.save(AiProvider.DEVICE, AiProvider.OPENAI, "gpt-4.1-mini", "test-only-key")
            }
            val service = OpenAiService(store, store.state.value, fake.http)
            try { block(service, fake) } finally { service.close() }
        }
        fake.close()
    }

    private val moderation = buildJsonObject {
        putJsonArray("results") {
            add(buildJsonObject {
                put("flagged", JsonPrimitive(false))
                putJsonObject("categories") {
                    OPENAI_MODERATION_CATEGORIES.keys.forEach { put(it, JsonPrimitive(false)) }
                    listOf("harassment", "harassment/threatening", "hate", "hate/threatening", "sexual").forEach { put(it, JsonPrimitive(false)) }
                }
                putJsonObject("category_scores") {
                    OPENAI_MODERATION_CATEGORIES.keys.forEach { put(it, JsonPrimitive(0.01)) }
                    listOf("harassment", "harassment/threatening", "hate", "hate/threatening", "sexual").forEach { put(it, JsonPrimitive(0.01)) }
                }
            })
        }
    }.toString()

    @Test fun postsJsonWithTheBearerKeyAndNoCookies() = withService({ respond(moderation, headers = mapOf("Content-Type" to "application/json")) }) { service, fake ->
        service.classifyPosts(PostModerationInput("t", listOf(post()))).getOrThrow()
        val r = fake.requests.single()
        assertEquals("POST", r.method)
        assertEquals("https://api.openai.com/v1/moderations", r.url)
        assertEquals("Bearer test-only-key", r.header("Authorization"))
        assertTrue(r.header("Content-Type")!!.startsWith("application/json"), r.header("Content-Type"))
        assertNull(r.header("Cookie"))
        assertEquals(listOf("本文"), Json.parseToJsonElement(r.bodyText).jsonObject["input"]!!.jsonArray.map { it.toString().trim('"') })
    }

    @Test fun aRedirectIsNotFollowedAndFails() = withService({ respondHeaders("", 302, listOf("Location" to "https://evil.test/")) }) { service, fake ->
        assertTrue(service.classifyPosts(PostModerationInput("t", listOf(post()))).isFailure)
        assertEquals(listOf("https://api.openai.com/v1/moderations"), fake.requests.map { it.url })
    }

    @Test fun anOversizedReplyIsRefused() = withService({ respond(ByteArray(OPENAI_MAX_RESPONSE_BYTES.toInt() + 10) { ' '.code.toByte() }) }) { service, _ ->
        val result = service.classifyPosts(PostModerationInput("t", listOf(post())))
        assertTrue(result.isFailure)
    }
}

/** The OpenAI client of [stack] on a fake server. */
internal fun openAiFake(stack: HttpStack, handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse): FakeHttp =
    FakeHttp(stack, okHttp = { openAiUse() }, handler = handler)

class OpenAiOkHttpUseTest {
    @kotlin.test.Test fun theOkHttpUseKeepsTodaysValues() {
        val c = com.valoser.futacha.shared.network.http.rootOkHttpBuilder().openAiUse().build()
        assertEquals(15_000, c.connectTimeoutMillis); assertEquals(120_000, c.readTimeoutMillis); assertEquals(120_000, c.writeTimeoutMillis)
        kotlin.test.assertFalse(c.followRedirects); kotlin.test.assertFalse(c.followSslRedirects); kotlin.test.assertFalse(c.retryOnConnectionFailure)
        assertEquals(okhttp3.CookieJar.NO_COOKIES, c.cookieJar)
        assertTrue(c.interceptors.any { it === com.valoser.futacha.shared.network.MainThreadSafeResponseCloseInterceptor })
    }
}
