package com.valoser.futacha.shared.repo.aimoge

import androidx.compose.ui.graphics.Color
import com.valoser.futacha.shared.classic.classicInlineLinks
import com.valoser.futacha.shared.network.aimoge.AIMOGE_POLL_LINK_PREFIX
import com.valoser.futacha.shared.network.aimoge.AimogePollDto
import com.valoser.futacha.shared.network.aimoge.AimogePollOptionDto
import com.valoser.futacha.shared.network.aimoge.AimogePollResults
import com.valoser.futacha.shared.network.aimoge.AimogePollResultsDto
import com.valoser.futacha.shared.network.aimoge.AimogePollCountDto
import com.valoser.futacha.shared.network.aimoge.AimogePollStateDto
import com.valoser.futacha.shared.network.aimoge.aimogeMergePollState
import com.valoser.futacha.shared.network.aimoge.aimogePollHtml
import com.valoser.futacha.shared.network.aimoge.aimogePollOptionLinks
import com.valoser.futacha.shared.network.aimoge.aimogePollRemaining
import com.valoser.futacha.shared.network.aimoge.parseAimogePollState
import com.valoser.futacha.shared.network.aimoge.toDto
import com.valoser.futacha.shared.parser.messageHtmlToPlainText
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.ui.board.thread.URL_ANNOTATION_TAG
import com.valoser.futacha.shared.ui.board.thread.buildAnnotatedMessageBase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * あいもげ's poll: each option's link is on its own line in every mode, one deadline decides closed, the time left and
 * the links, and counts are whole numbers that add up, read the same from a fetched state and a vote's answer.
 */
class AimogePollSoundnessTest {
    private val now = Instant.parse("2026-12-18T00:00:00Z")
    private val open = "2026-12-18T01:00:00Z"

    private fun body(options: List<AimogePollOptionDto>): String =
        "本文の行<br>abc と a の話" + aimogePollHtml(AimogePollDto(closesAt = open, options = options), postId = "p", now = now)

    /** The link each option line gets, by the option line's text, as each mode finds them. */
    private fun linksByLine(html: String): Map<String, List<Map<String, String>>> {
        val futachaText = messageHtmlToPlainText(html)
        val direct = aimogePollOptionLinks(html, futachaText).associate { (range, url) -> futachaText.substring(range.first, range.last + 1) to url }
        val built = buildAnnotatedMessageBase(html, emptyList(), Color.Green, Color.Blue)
        val futacha = built.getStringAnnotations(URL_ANNOTATION_TAG, 0, built.length)
            .filter { it.item.startsWith(AIMOGE_POLL_LINK_PREFIX) }.associate { built.text.substring(it.start, it.end) to it.item }
        val compatText = html.toCompatPlainText()
        val compat = classicInlineLinks(html).filter { it.url.startsWith(AIMOGE_POLL_LINK_PREFIX) }
            .associate { compatText.substring(it.start, it.endExclusive) to it.url }
        return mapOf("direct" to listOf(direct), "futacha" to listOf(futacha), "toshiaki" to listOf(compat))
    }

    private fun assertEveryModeLinks(html: String, expected: Map<String, String>, label: String) {
        linksByLine(html).forEach { (mode, found) -> assertEquals(expected, found.single(), "$label in $mode") }
    }

    @Test fun eachOptionLinkIsOnItsOwnLineInEveryMode() {
        val url = { id: String -> "${AIMOGE_POLL_LINK_PREFIX}p/$id" }
        // An option without an id named as a longer form of the next one's label.
        assertEveryModeLinks(body(listOf(AimogePollOptionDto("", "abc"), AimogePollOptionDto("a", "a"))), mapOf("a" to url("a")), "a prefix")
        // The same name twice: the one without an id gets no link, the one with one does.
        val same = body(listOf(AimogePollOptionDto("", "同じ"), AimogePollOptionDto("y", "同じ")))
        val sameText = messageHtmlToPlainText(same)
        val links = aimogePollOptionLinks(same, sameText)
        assertEquals(1, links.size)
        assertEquals(sameText.lastIndexOf("・同じ") + 1, links.single().first.first)
        assertEquals(url("y"), links.single().second)
        // A label that looks like an address: pressing it answers the poll in every mode.
        assertEveryModeLinks(body(listOf(AimogePollOptionDto("u", "https://example.com/x"), AimogePollOptionDto("v", "v"))),
            mapOf("https://example.com/x" to url("u"), "v" to url("v")), "an address-like label")
        // Every option with an id, in order.
        assertEveryModeLinks(body(listOf(AimogePollOptionDto("1", "犬"), AimogePollOptionDto("2", "猫"), AimogePollOptionDto("3", "鳥"))),
            mapOf("犬" to url("1"), "猫" to url("2"), "鳥" to url("3")), "plain")
    }

    @Test fun oneDeadlineDecidesClosedTheTimeLeftAndTheLinks() {
        val options = listOf(AimogePollOptionDto("a", "犬"), AimogePollOptionDto("b", "猫"))
        val cases = listOf(999.milliseconds to true, 1.milliseconds to true, Duration.ZERO to false, (-1).milliseconds to false)
        cases.forEach { (left, takesAnswers) ->
            val html = aimogePollHtml(AimogePollDto(closesAt = (now + left).toString(), options = options), postId = "p", now = now)
            val text = messageHtmlToPlainText(html)
            assertEquals(takesAnswers, AIMOGE_POLL_LINK_PREFIX in html, "$left: links")
            assertEquals(!takesAnswers, "回答受付は終了しました" in text, "$left: closed")
            assertEquals(takesAnswers, "残り1秒" in text, "$left: $text")
            assertFalse("終了" in text && takesAnswers, "$left: $text")
        }
        assertEquals("残り1秒", aimogePollRemaining(999.milliseconds))
        assertEquals("終了", aimogePollRemaining(Duration.ZERO))
        listOf(Duration.INFINITE, Long.MAX_VALUE.milliseconds, (Long.MAX_VALUE / 2).milliseconds).forEach {
            assertFalse("-" in aimogePollRemaining(it), aimogePollRemaining(it))
        }
        val far = aimogePollHtml(AimogePollDto(closesAt = "9999-12-31T23:59:59Z", options = options), postId = "p", now = now)
        assertFalse("-" in messageHtmlToPlainText(far).substringAfter("アンケート").substringBefore("締切"), far)
    }

    private fun answer(json: String): JsonElement = Json.parseToJsonElement(json)

    @Test fun countsAreWholeNumbersThatAddUpFromEitherSource() {
        val big = 2_147_483_648L
        val voted = assertNotNull(parseAimogePollState(answer(
            """{"isClosed":false,"selectedOptionId":"a","results":{"totalVotes":$big,"options":[{"optionId":"a","voteCount":$big},{"optionId":"b","voteCount":0}]}}"""
        )))
        assertEquals(AimogePollResults.of(big, listOf("a" to big, "b" to 0L)), voted.results)
        val shown = messageHtmlToPlainText(aimogePollHtml(
            AimogePollDto(closesAt = open, options = listOf(AimogePollOptionDto("a", "犬"), AimogePollOptionDto("b", "猫"))),
            postId = "p", state = aimogeMergePollState(AimogePollStateDto(), voted.toDto()), now = now))
        assertTrue("犬（あなたの回答）　${big}件 / 100%" in shown, shown)
        assertTrue("合計 ${big}件" in shown, shown)
        // Every unsound answer is refused whole: no results are shown from it.
        val unsound = listOf(
            """{"totalVotes":-1,"options":[]}""",
            """{"totalVotes":3,"options":[{"optionId":"a","voteCount":-1}]}""",
            """{"totalVotes":3,"options":[{"optionId":"a","voteCount":4}]}""",
            """{"totalVotes":3,"options":[{"optionId":"a","voteCount":2},{"optionId":"b","voteCount":2}]}""",
            """{"totalVotes":3,"options":[{"optionId":"a","voteCount":1},{"optionId":"a","voteCount":1}]}""",
            """{"totalVotes":3,"options":[{"optionId":"a"}]}""",
            """{"totalVotes":3,"options":[{"voteCount":1}]}""",
            """{"totalVotes":"3","options":[]}""",
            """{"totalVotes":3,"options":[{"optionId":"a","voteCount":"1"}]}""",
            """{"totalVotes":3}""",
            """{"totalVotes":3,"options":[{"optionId":"a","voteCount":1.5}]}""",
        )
        unsound.forEach { results ->
            assertNull(parseAimogePollState(answer("""{"isClosed":true,"results":$results}"""))?.results, results)
        }
        // The fetched state is read through the same rule: unsound results are not shown, and the answer's stay.
        val fetched = AimogePollStateDto(isClosed = true, results = AimogePollResultsDto(3, listOf(AimogePollCountDto("a", 2), AimogePollCountDto("a", 1))))
        val closed = messageHtmlToPlainText(aimogePollHtml(AimogePollDto(closesAt = open, options = listOf(AimogePollOptionDto("a", "犬"))),
            postId = "p", state = fetched, now = now))
        assertFalse("最終結果" in closed, closed)
        val mine = AimogePollStateDto(selectedOptionId = "a", results = AimogePollResultsDto(1, listOf(AimogePollCountDto("a", 1))))
        assertEquals(mine.results, aimogeMergePollState(fetched, mine).results)
    }
}
