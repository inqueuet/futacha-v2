package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.network.aimoge.AimogeAuth
import com.valoser.futacha.shared.network.aimoge.AimogeAuthApi
import com.valoser.futacha.shared.network.aimoge.AimogeAuthRegistry
import com.valoser.futacha.shared.network.aimoge.AimogeNotices
import com.valoser.futacha.shared.network.aimoge.AimogeSecretStorage
import com.valoser.futacha.shared.network.aimoge.AimogeSharedClient
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 「興味あり」 of the event calendar: it shows what the site has, a tap sends the other, and only a planned time offers it. */
@RunWith(RobolectricTestRunner::class)
class AimogeEventInterestTest {
    @get:Rule val compose = createComposeRule()

    private val heldThread = "01a1ec77-e5c3-77af-aa69-5c17dac1aad4"
    private val resultsAsked = CopyOnWriteArrayList<Pair<Boolean, Boolean>>()
    private val sent = CopyOnWriteArrayList<String>()
    private val events = """{"events":[
        {"id":"e1","slug":"aimg","content":{"title":"予定の回"},"occurrences":[{"startsAt":"2027-01-05T12:00:00Z","state":"SCHEDULED"}]},
        {"id":"e2","slug":"aimg","content":{"title":"済んだ回"},"occurrences":[{"startsAt":"2026-12-26T12:00:00Z","state":"CREATED"}]}]}"""

    @BeforeTest fun on() {
        AimogeAvailability.sitesEnabled = true
        AimogeNotices.closeAll()
        AimogeSharedClient.resetForTest {
            FakeHttp(HttpStack.OkHttp) { request ->
                if (request.encodedPath == "/events/results") {
                    resultsAsked += (request.header("x-aimg-token") == "t") to (request.header("x-aimg-delete-key") == "testkey12")
                    respond("""{"interested":[
                        {"eventId":"e2","slug":"aimg","startsAt":"2026-12-26T12:00:00Z","judgedAt":"2026-12-26T12:00:00Z","threadId":"$heldThread","reason":null},
                        {"eventId":"gone","slug":"cat","startsAt":null,"judgedAt":"2026-12-27T12:00:00Z","threadId":null,"reason":"INSUFFICIENT_INTEREST"},
                        {"eventId":"broken","slug":"../x","judgedAt":"2026-12-27T12:00:00Z"}],"organized":[]}""", 200)
                } else if (request.method == "PUT") { sent += request.bodyText; respond("", 204) }
                else respond("""{"series":false,"occurrences":[{"startsAt":"2027-01-05T12:00:00Z","interested":true}]}""", 200)
            }.http
        }
        val secrets = object : AimogeSecretStorage {
            override fun read() = """{"credential":{"credential":"t","credentialId":"c1","expiresAtMillis":${Long.MAX_VALUE},"boardSlug":"aimg"},"deleteKey":"testkey12","deleteKeyConsentAtMillis":1}"""
            override fun write(value: String) = Unit
        }
        AimogeAuthRegistry.auth = AimogeAuth(secrets, AimogeAuthApi(AimogeSharedClient.http()), persistPending = true)
    }

    @AfterTest fun off() {
        AimogeAvailability.sitesEnabled = false; AimogeSharedClient.resetForTest(); AimogeAuthRegistry.auth = null; AimogeNotices.closeAll()
    }

    private fun waitFor(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun theResultsAreReadAtThePressAndAHeldOneOpensItsThread() {
        val loader = ScreenFixtures.imageLoader()
        var closed = 0
        compose.setContent { WithTestLastingWork { MaterialTheme {
            androidx.compose.runtime.CompositionLocalProvider(LocalFutachaImageLoader provides loader) {
                AimogeEventCalendarDialog(onOpenThread = {}, onDismiss = { closed++ }, loader = { events })
            }
        } } }
        waitFor("済んだ回")
        assertEquals(emptyList(), resultsAsked.toList(), "the delete key goes only at the press")
        compose.onNodeWithTag("aimoge-event-results-open").performClick()
        waitFor("中止（興味ありが足りません）")
        assertEquals(listOf(true to true), resultsAsked.toList())
        compose.onAllNodesWithTag("aimoge-event-result-2").assertCountEquals(0)
        compose.onNodeWithTag("aimoge-event-result-1").performClick()
        assertEquals("https://nijiurachan.net/b/aimg/thread/$heldThread", com.valoser.futacha.shared.ui.InAppThreadLinks.pending.value)
        assertEquals(1, closed)
        com.valoser.futacha.shared.ui.InAppThreadLinks.pending.value?.let(com.valoser.futacha.shared.ui.InAppThreadLinks::consume)
    }

    @Test fun aTapSendsTheOtherOfWhatTheSiteHas() {
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { WithTestLastingWork { MaterialTheme {
            androidx.compose.runtime.CompositionLocalProvider(LocalFutachaImageLoader provides loader) {
                AimogeEventCalendarDialog(onOpenThread = {}, onDismiss = {}, loader = { events })
            }
        } } }
        waitFor("済んだ回")
        compose.onNodeWithTag("aimoge-event-row-e2").performClick()
        waitFor("Webで見る")
        compose.onAllNodesWithTag("aimoge-event-interest").assertCountEquals(0)
        compose.onAllNodes(hasText("閉じる")).fetchSemanticsNodes().size.let { assertEquals(2, it) }
        compose.onAllNodes(hasText("閉じる"))[1].performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("aimoge-event-row-e1").performClick()
        waitFor("興味ありを取り消す")
        assertEquals(emptyList(), sent.toList(), "looking sends nothing")
        compose.onNodeWithTag("aimoge-event-interest").performClick()
        waitFor("興味ありにする")
        compose.onNodeWithText("興味ありにする").performClick()
        waitFor("興味ありを取り消す")
        assertEquals(listOf(false, true).map { """{"kind":"occurrence","occurrenceAt":"2027-01-05T12:00:00Z","enabled":$it}""" }, sent.toList())
        assertEquals(listOf("興味ありを取り消しました", "興味ありにしました"), AimogeNotices.queue.value.map { it.text })
    }
}
