package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class AimogeControlResponseLimitTest {
    private val get = HttpRequestSpec(HttpMethodName.GET, "https://example.invalid/")

    @Test fun responseLargerThanOneMiBIsRejectedBeforeJsonParsing() = runTest {
        for (stack in HttpStack.implemented) FakeHttp(stack) { respond(ByteArray(1024 * 1024 + 1)) }.use { fake ->
            assertFailsWith<Exception> { fake.http.execute(get) { readAimogeControlBody(it) } }
        }
    }

    @Test fun multibyteUtf8WithinTheLimitSurvives() = runTest {
        val expected = "本文".repeat(100)
        for (stack in HttpStack.implemented) FakeHttp(stack) { respond(expected) }.use { fake ->
            assertEquals(expected, fake.http.execute(get) { readAimogeControlBody(it) })
        }
    }
}
