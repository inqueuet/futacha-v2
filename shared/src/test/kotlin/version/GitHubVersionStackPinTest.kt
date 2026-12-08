package com.valoser.futacha.shared.version

import com.valoser.futacha.shared.network.FutabaBrowserIdentity
import com.valoser.futacha.shared.network.PostingBrowser
import com.valoser.futacha.shared.network.futabaFake
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * Phase 10 design 10-6 step 4: the GitHub update check runs on the app's board client (OkHttp since 10-4), through
 * the port since 10-7. Pins the
 * request it sends and the size cap on both stacks, and that the Google Play side does not use Ktor.
 */
class GitHubVersionStackPinTest {
    private val stack = HttpStack.OkHttp

    private class FakeBrowser : PostingBrowser {
        override suspend fun userAgent() = "TestWebView/1.0"
        override suspend fun evaluate(pageUrl: String, html: String, script: String) = ""
    }
    @BeforeTest fun setUp() = FutabaBrowserIdentity.resetForTest(FakeBrowser())
    @AfterTest fun tearDown() = FutabaBrowserIdentity.resetForTest(null)

    @Test fun getsTheLatestReleaseOnce() {
        val fake = futabaFake(stack) { respond("""{"tag_name":"v9.9.9","name":"x","body":"","html_url":"https://github.com/inqueuet/futacha/releases/tag/v9.9.9"}""") }
        val release = runBlocking { fetchLatestVersionFromGitHub(fake.http, "inqueuet", "futacha") }
        assertEquals("v9.9.9", release?.tag_name)
        val r = fake.requests.single()
        assertEquals("GET", r.method)
        assertEquals("https://api.github.com/repos/inqueuet/futacha/releases/latest", r.url)
        assertNull(r.header("Cookie"))
        assertEquals(EXPECTED_UA, r.header("User-Agent"))
        fake.close()
    }

    @Test fun anOversizedReplyGivesNoRelease() {
        val fake = futabaFake(stack) { respond(ByteArray(MAX_GITHUB_RELEASE_RESPONSE_BYTES + 10) { ' '.code.toByte() }) }
        assertNull(runBlocking { fetchLatestVersionFromGitHub(fake.http, "inqueuet", "futacha") })
        fake.close()
    }

    @Test fun thePlayUpdateSideDoesNotUseKtor() {
        val file = listOf(File("../app-android"), File("app-android")).first { it.isDirectory }
            .resolve("src/main/java/com/valoser/futacha/AndroidInAppUpdateController.kt")
        assertFalse("io.ktor" in file.readText())
    }

    private companion object {
        // GitHub needs a User-Agent: the OkHttp port sends `ktor-client` (what Ktor's engine added on the wire).
        // Not the WebView one (api.github.com is not Futaba).
        const val EXPECTED_UA = "ktor-client"
    }
}
