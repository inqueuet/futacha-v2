package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.testing.letTimePass
import com.valoser.futacha.shared.network.aimoge.AimogeAuth
import com.valoser.futacha.shared.network.aimoge.AimogeAuthApi
import com.valoser.futacha.shared.network.aimoge.AimogeSecretStorage
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

/** Audit 46: a double tap on 承認する started two approvals; the second replaced the first, which then failed. */
@RunWith(RobolectricTestRunner::class)
class AimogeSettingsApproveTest {
    @get:Rule val compose = createComposeRule()

    private class MemorySecrets : AimogeSecretStorage {
        @Volatile var value: String? = null
        override fun read() = value
        override fun write(value: String) { this.value = value }
    }

    @Test
    fun aDoubleTapStartsOneApproval() {
        val starts = AtomicInteger()
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            when (request.encodedPath) {
                "/app-authorizations" -> {
                    starts.incrementAndGet()
                    Thread.sleep(300) // a slow server: the second tap lands while the first is in flight
                    respond(
                        """{"id":"0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f","expiresAt":"2027-01-15T08:10:00Z","authorizationUrl":"https://nijiurachan.net/b/aimg/app-auth?requestId=r1"}""",
                        201, mapOf("Content-Type" to "application/json")
                    )
                }
                else -> respond("", 404)
            }
        }
        try {
            val auth = AimogeAuth(MemorySecrets(), AimogeAuthApi(client.http), persistPending = true, nowMillis = { 1_800_000_000_000L })
            val opened = AtomicInteger()
            compose.setContent {
                com.valoser.futacha.shared.ui.WithTestLastingWork {
                    AimogeSettingsContent(auth, "aimg", onDismiss = {}, opener = object : AimogeApprovalOpener {
                        override suspend fun open(url: String, onReturn: (String?) -> Unit): Boolean { opened.incrementAndGet(); return true }
                    })
                }
            }
            compose.waitForIdle()
            val approve = compose.onNodeWithTag("aimoge-settings-approve", useUnmergedTree = true)
            approve.performClick()
            approve.performClick()
            compose.waitUntil(5_000) { opened.get() >= 1 }
            compose.letTimePass(1_000) // a second approval, if one was started, finishes in this time
            assertEquals(1, starts.get())
            assertEquals(1, opened.get())
        } finally {
            client.close()
        }
    }
}
