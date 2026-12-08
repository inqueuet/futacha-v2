package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repo.aimoge.AimogeBoardRepository
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class AimogeSharedClientTest {
    private var made = 0
    private val fakes = mutableListOf<FakeHttp>()
    private fun install(stack: HttpStack = HttpStack.OkHttp) = AimogeSharedClient.resetForTest {
        made++; FakeHttp(stack) { respond("{}", 200) }.also { fakes += it }.http
    }

    @AfterTest fun tearDown() { AimogeSharedClient.resetForTest(); fakes.forEach { it.close() } }

    private suspend fun statusOf(http: com.valoser.futacha.shared.network.http.FutachaHttp) =
        http.execute(HttpRequestSpec(HttpMethodName.GET, "https://nijiurachan.net/x")) { it.status }

    @Test fun theSameClientIsReturnedAndMadeOnce() {
        for (stack in HttpStack.implemented) {
            made = 0
            install(stack)
            val a = AimogeSharedClient.http()
            assertSame(a, AimogeSharedClient.http())
            assertEquals(1, made)
        }
    }

    @Test fun closingASharedClientRepositoryLeavesTheClientOpen() = runBlocking {
        for (stack in HttpStack.implemented) {
            install(stack)
            val client = AimogeSharedClient.http()
            AimogeBoardRepository.sharedClient().close()
            assertEquals(200, statusOf(client))
        }
    }

    @Test fun theDefaultSearchHelperDoesNotCloseTheSharedClient() = runBlocking {
        install()
        val client = AimogeSharedClient.http()
        runCatching { searchAimogePostRowsWithOwnClient("b", "q") }
        assertEquals(200, statusOf(client))
        assertEquals(1, made)
    }
}
