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

    /** Making a client sets up TLS (which may read the system's certificates): no caller waits for it on a lock. */
    @Test fun aClientIsMadeWithNoLockHeld() {
        var heldWhileMaking: Boolean? = null
        var heldWhileMakingUpload: Boolean? = null
        AimogeSharedClient.resetForTest(
            makeUpload = { heldWhileMakingUpload = Thread.holdsLock(AimogeSharedClient); FakeHttp { respond("{}", 200) }.also { fakes += it }.http },
            make = { heldWhileMaking = Thread.holdsLock(AimogeSharedClient); FakeHttp { respond("{}", 200) }.also { fakes += it }.http },
        )
        AimogeSharedClient.http()
        AimogeSharedClient.uploadHttp()
        assertEquals(false, heldWhileMaking)
        assertEquals(false, heldWhileMakingUpload)
    }

    /** First uses at once may each make one; every caller gets the same, the first kept. */
    @Test fun firstUsesAtOnceAllGetTheOneKept() {
        val made = java.util.concurrent.atomic.AtomicInteger()
        val gate = java.util.concurrent.CountDownLatch(1)
        AimogeSharedClient.resetForTest {
            made.incrementAndGet()
            synchronized(fakes) { FakeHttp { respond("{}", 200) }.also { fakes += it }.http }
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val got = (1..8).map { pool.submit<com.valoser.futacha.shared.network.http.FutachaHttp> { gate.await(); AimogeSharedClient.http() } }
            gate.countDown()
            val clients = got.map { it.get() }.toSet()
            assertEquals(1, clients.size)
            assertSame(clients.single(), AimogeSharedClient.http())
            assertEquals(true, made.get() in 1..8)
        } finally {
            pool.shutdownNow()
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
