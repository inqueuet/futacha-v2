package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.LinkAnnotation
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.aimoge.AIMOGE_API_VERSION
import com.valoser.futacha.shared.network.aimoge.AimogeApi
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.ui.InAppThreadLinks
import com.valoser.futacha.shared.ui.WithTestLastingWork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** あいもげの告知: what is asked, how the site's Markdown becomes plain text, and the screen every mode shows. */
@RunWith(RobolectricTestRunner::class)
class AimogeAnnouncementsTest {
    @get:Rule val compose = createComposeRule()

    @BeforeTest fun on() { AimogeAvailability.sitesEnabled = true }
    @AfterTest fun off() { AimogeAvailability.sitesEnabled = false; InAppThreadLinks.pending.value?.let(InAppThreadLinks::consume) }

    // ---- The request. ----

    @Test fun onlyThisRequestSpeaksTheVersionThatHasIt() = runTest {
        val requests = mutableListOf<FakeRequest>()
        val api = AimogeApi(FakeHttp(HttpStack.OkHttp) { requests += it; respond("{}", 200) }.http)
        api.announcements(limit = 30, offset = 60)
        api.announcements(limit = 0, offset = -1)
        api.boards()
        assertEquals(listOf("GET", "GET", "GET"), requests.map { it.method })
        assertEquals(listOf("https://api.nijiurachan.net/announcements?limit=30&offset=60", "https://api.nijiurachan.net/announcements?limit=1&offset=0"),
            requests.take(2).map { it.url })
        assertEquals(listOf("2026-11-18", "2026-11-18", AIMOGE_API_VERSION), requests.map { it.header("X-Api-Version") })
        assertTrue(requests.all { it.header("X-Board-Key") == null && it.header("x-aimg-token") == null })
    }

    // ---- The text. ----

    private fun links(markdown: String): Map<String, String> =
        aimogeAnnouncementText(markdown).let { shown -> shown.links.associate { (range, url) -> shown.text.substring(range) to url } }

    @Test fun theSitesMarkdownBecomesPlainText() {
        val cases = listOf(
            "一行目\n二行目  \n三行目\n\n" to "一行目\n二行目\n三行目",
            "一\r\n二\r三" to "一\n二\n三",
            "## 変更内容" to "変更内容",
            "#chess と入力" to "#chess と入力",
            "- R18の板\n  - 中\n* 二\n+ 三" to "・R18の板\n  ・中\n・二\n・三",
            "**12月中旬**を予定\\*です" to "12月中旬を予定*です",
            "~~なんで？~~ `sage`、`~~x~~`" to "なんで？ sage、~~x~~",
            "半分の**だけ ~~と `と [と ](" to "半分の**だけ ~~と `と [と ](",
            "| API | 内容 |\n| --- | :---: |\n| `GET /a` | 一覧 |" to "API　内容\nGET /a　一覧",
            "```js\n**x** <b>y</b>\n```\n次" to "**x** <b>y</b>\n次",
            "引用\n>旧方式" to "引用\n>旧方式",
            "&lt;b&gt; &amp;amp; A&B; &とても長い名前です;" to "<b> &amp; A&B; &とても長い名前です;",
            "" to "",
        )
        for ((markdown, plain) in cases) assertEquals(plain, aimogeAnnouncementText(markdown).text, markdown)
    }

    /** The site says its source may hold raw HTML: none of it is shown as a tag, opened or loaded. */
    @Test fun rawHtmlIsDroppedAndOnlyWebAddressesAreLinks() {
        val html = aimogeAnnouncementText("""a<script src="https://x.example/s.js">b</script><br>c<!-- d --><img src=x onerror=y>e 1 < 2 > 0 <3""")
        assertEquals("ab\nce 1 < 2 > 0 <3", html.text)
        assertEquals(emptyList(), html.links)
        assertEquals(
            mapOf("前の告知" to "https://nijiurachan.net/mix/announcements/211", "［画像］" to "https://s.example/a.png", "［画像：図］" to "https://s.example/b.png"),
            links("[前の告知](https://nijiurachan.net/mix/announcements/211)と![画像](https://s.example/a.png)と![図](https://s.example/b.png \"題\")")
        )
        for (scheme in listOf("javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/x", "content://x/y", "//x.example", "")) {
            val shown = aimogeAnnouncementText("[押す]($scheme)")
            assertEquals("押す", shown.text, scheme)
            assertEquals(emptyList(), shown.links, scheme)
        }
        assertEquals(
            listOf("https://a.example/x?y=1", "https://b.example/%E3%81%82", "https://c.example/d"),
            aimogeAnnouncementText("見て https://a.example/x?y=1。次はhttps://b.example/%E3%81%82です(https://c.example/d).").links.map { it.second }
        )
        assertEquals(mapOf("項" to "https://a.example/x_(y)"), links("([項](https://a.example/x_(y)))"))
        // The address shown and the address opened are the same when the text itself looks like one.
        assertEquals(mapOf("https://a.example/" to "https://a.example/"), links("<https://a.example/>"))
        val bold = aimogeAnnouncementText("# 見出しだ\nこの**太字**だけ")
        assertEquals(listOf("見出しだ", "太字"), bold.bold.map { bold.text.substring(it) })
    }

    /** Marks without their other half cost one look each: a body of them is read in the time of its length. */
    @Test fun aBodyOfHalfMarksIsReadAtOnce() {
        for (mark in listOf("[", "![", "**", "~~", "`", "<", "<a ", "&", "[](", "https://", "\\", "|")) {
            val body = mark.repeat(200_000 / mark.length) + "](x)**~~`>;"
            val began = System.nanoTime()
            aimogeAnnouncementText(body)
            assertTrue(System.nanoTime() - began < 3_000_000_000, "$mark took ${(System.nanoTime() - began) / 1_000_000}ms")
        }
    }

    // ---- The list. ----

    private fun row(id: Int, title: String = "題$id", level: String = "normal", pinned: Boolean = false, body: String = "本文$id") =
        """{"id":$id,"title":"$title","bodyMarkdown":${JsonPrimitive(body)},"level":"$level","isPinned":$pinned,"authorSignature":"管理人@あいもげ",""" +
            """"publishedAt":"2026-12-24T09:47:15Z","updatedAt":"2026-12-24T09:47:15Z"}"""
    private fun answer(vararg rows: String) = """{"announcements":[${rows.joinToString(",")}],"limit":30,"offset":0}"""

    @Test fun whatAnAnswerLacksOrThisVersionDoesNotKnowIsAnOrdinaryRow() {
        val page = parseAimogeAnnouncements("""{"announcements":[{"id":1,"title":" ","level":"new-level","authorSignature":null,"publishedAt":null},{"id":1,"title":"同じ番号"}]}""")
        assertEquals(2, page.received)
        val only = page.items.single()
        assertEquals("(無題)", only.title)
        assertEquals(AimogeAnnouncementLevel.NORMAL, only.level)
        assertNull(only.author)
        assertNull(only.publishedAt)
        assertEquals("", only.marks)
        assertEquals(AimogeAnnouncementPage(emptyList(), 0), parseAimogeAnnouncements("{}"))
    }

    @Test fun theFixedOnesStandFirstAndTheRestKeepTheSitesOrder() {
        val items = parseAimogeAnnouncements(answer(row(9), row(8, pinned = true, level = "important"), row(7, level = "emergency"), row(6, pinned = true))).items
        assertEquals(listOf(8L, 6L, 9L, 7L), aimogeAnnouncementsInOrder(items).map { it.id })
        assertEquals(listOf("重要・固定", "固定", "", "緊急"), aimogeAnnouncementsInOrder(items).map { it.marks })
    }

    // ---- The screen. ----

    @Test fun aRowOpensItsTextAndAThreadsAddressOpensInTheApp() {
        val shown = mutableStateOf(true)
        val thread = "https://nijiurachan.net/b/aimg/thread/01a1ab6e-57e8-755b-a01c-66792ff13aef"
        compose.setContent { WithTestLastingWork { MaterialTheme {
            if (shown.value) AimogeAnnouncementsDialog(onDismiss = { shown.value = false }) { _, _ -> answer(row(3, level = "important", body = "[この**スレ**]($thread)で"), row(2)) }
        } } }
        read()
        compose.onNodeWithText("【重要】").assertExists()
        compose.onNodeWithText("題3").performClick()
        read()
        compose.onNodeWithTag("aimoge-announcement-body").assertExists()
        val body = compose.onNodeWithTag("aimoge-announcement-body").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single()
        assertEquals("このスレで", body.text)
        val link = body.getLinkAnnotations(0, body.length).single()
        compose.runOnIdle { (link.item as LinkAnnotation.Clickable).linkInteractionListener!!.onClick(link.item) }
        read()
        assertEquals(thread, InAppThreadLinks.pending.value)
        assertFalse(shown.value, "the dialogs stand over the thread that opens")
    }

    /** Waits until the read is over: a page is parsed on another thread, which waiting for the screen alone does not see. */
    private fun read() {
        compose.waitForIdle()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("更新").fetchSemanticsNodes().none { SemanticsProperties.Disabled in it.config } }
        compose.waitForIdle()
    }

    @Test fun aPageThatFailsKeepsTheRowsAndTheNextTryGoesOnFromThere() {
        val asked = mutableListOf<Pair<Int, Int>>()
        var failing = false
        compose.setContent { WithTestLastingWork { MaterialTheme { AimogeAnnouncementsDialog(onDismiss = {}) { limit, offset ->
            asked += limit to offset
            if (failing) throw NetworkException("あいもげに接続できませんでした")
            // The second page starts with a row of the first: one was added at the top meanwhile.
            if (offset == 0) answer(*(100 downTo 71).map { row(it) }.toTypedArray()) else answer(row(71), row(70))
        } } } }
        read()
        fun end(matcher: SemanticsMatcher) = compose.onNodeWithTag("aimoge-announcement-list").performScrollToNode(matcher)
        failing = true
        end(hasTestTag("aimoge-announcements-more")); compose.onNodeWithTag("aimoge-announcements-more").performClick(); read()
        end(hasText("あいもげに接続できませんでした"))
        end(hasText("題100"))
        failing = false
        end(hasTestTag("aimoge-announcements-more")); compose.onNodeWithTag("aimoge-announcements-more").performClick(); read()
        end(hasText("題70"))
        compose.onAllNodesWithText("題71").assertCountEquals(1)
        compose.onNodeWithTag("aimoge-announcements-more").assertDoesNotExist()
        // The first page's rows stay above the second's.
        end(hasText("題100"))
        assertEquals(listOf(30 to 0, 30 to 30, 30 to 30), asked)
    }

    @Test fun aFirstReadThatFailsSaysWhyAndIsTriedAgain() {
        var failing = true
        compose.setContent { WithTestLastingWork { MaterialTheme { AimogeAnnouncementsDialog(onDismiss = {}) { _, _ ->
            if (failing) throw NetworkException("いまは読めません") else answer()
        } } } }
        read()
        compose.onNodeWithText("いまは読めません").assertExists()
        failing = false
        compose.onNodeWithText("再読み込み").performClick()
        read()
        compose.onNodeWithText("告知はありません").assertExists()
    }

    /** 「更新」 is off while a read is on its way, and a read that ends after the dialog closed changes nothing. */
    @Test fun oneReadAtATime() {
        val gate = CompletableDeferred<String>()
        var reads = 0
        val shown = mutableStateOf(true)
        compose.setContent { WithTestLastingWork { MaterialTheme { if (shown.value) AimogeAnnouncementsDialog(onDismiss = { shown.value = false }) { _, _ -> reads++; gate.await() } } } }
        compose.waitForIdle()
        compose.onNodeWithText("更新").performClick()
        compose.waitForIdle()
        assertEquals(1, reads)
        compose.onNodeWithText("閉じる").performClick()
        gate.complete(answer(row(1)))
        compose.waitForIdle()
        compose.onNodeWithTag("aimoge-announcements").assertDoesNotExist()
    }

    @Test fun anAnswerThatIsNoListIsAFailure() {
        assertFailsWith<Exception> { parseAimogeAnnouncements("[]") }
    }
}
