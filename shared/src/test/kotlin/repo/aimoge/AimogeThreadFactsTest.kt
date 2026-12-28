package com.valoser.futacha.shared.repo.aimoge

import com.valoser.futacha.shared.classic.classicInlineLinks
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.network.aimoge.AIMOGE_POLL_LINK_PREFIX
import com.valoser.futacha.shared.network.aimoge.AimogePollCountDto
import com.valoser.futacha.shared.network.aimoge.AimogePollDto
import com.valoser.futacha.shared.network.aimoge.AimogePollOptionDto
import com.valoser.futacha.shared.network.aimoge.AimogePollResultsDto
import com.valoser.futacha.shared.network.aimoge.AimogePollStateDto
import com.valoser.futacha.shared.network.aimoge.AimogePostDto
import com.valoser.futacha.shared.network.aimoge.AimogeThreadRelayDto
import com.valoser.futacha.shared.network.aimoge.aimogePollHtml
import com.valoser.futacha.shared.network.aimoge.aimogePollOptionLinks
import com.valoser.futacha.shared.network.aimoge.aimogePosts
import com.valoser.futacha.shared.network.aimoge.timestampWithoutAimogeCount
import com.valoser.futacha.shared.network.aimoge.toPost
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.parser.messageHtmlToPlainText
import com.valoser.futacha.shared.parser.resolveThreadTitle
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.ui.ftutter.ftutterThreadTitle
import com.valoser.futacha.shared.ui.ftutter.ftutterTimestampWithoutIdentity
import com.valoser.futacha.shared.ui.futaber.futaberPostHeaderParts
import com.valoser.futacha.shared.ui.futaber.mht.everyMhtPostIsIn
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val FACTS_BOARD = "https://nijiurachan.net/b/ai2/"
private const val FACTS_THREAD = "01a1ab6e-57e8-755b-a01c-66792ff13aef"
private const val EARLIER = "01a1ab6e-0000-7000-8000-0000000000aa"
private const val LATER = "01a1ab6e-0000-7000-8000-0000000000bb"

/**
 * What あいもげ tells of a thread beside its posts: a quiz and its right answers, the threads before and after, the
 * poster's own replies, and the スーパーそうだね. Each comes by three ways (the thread, an automatic read, the archive).
 */
class AimogeThreadFactsTest {
    private val now = Instant.parse("2026-12-26T00:00:00Z")
    private val options = listOf(AimogePollOptionDto("a", "犬"), AimogePollOptionDto("b", "猫"))

    @BeforeTest fun on() { AimogeAvailability.sitesEnabled = true }
    @AfterTest fun off() { AimogeAvailability.sitesEnabled = false }

    // ---- A quiz. ----

    @Test fun aQuizTakesAnswersUntilItsThreadEndsWhateverItsDeadlineSays() {
        for (away in listOf(-30.days, (-1).days, 1.days)) for (quiz in listOf(true, false)) for (ended in listOf(true, false)) for (closed in listOf(null, false, true)) {
            val html = aimogePollHtml(AimogePollDto((now + away).toString(), options, isQuiz = quiz), postId = "p",
                state = closed?.let { AimogePollStateDto(isClosed = it) }, now = now, threadEnded = ended)
            val label = "away=$away quiz=$quiz ended=$ended closed=$closed: $html"
            // A poll ends at its deadline; a quiz with its thread. The server's word ends either.
            val over = closed == true || (if (quiz) ended else away.isNegative())
            assertEquals(!over, AIMOGE_POLL_LINK_PREFIX in html, label)
            assertEquals(over, "回答受付は終了しました" in html, label)
            assertEquals(quiz, "アンケート（クイズ）" in html, label)
            assertEquals(!quiz, "締切" in html, label)
            val text = messageHtmlToPlainText("本文$html")
            assertEquals(if (over) emptyList() else listOf("犬", "猫"), aimogePollOptionLinks(html, text).map { (range, _) -> text.substring(range) }, label)
        }
    }

    @Test fun theRightAnswersAreMarkedOnlyOnAQuizThatWasToldThem() {
        val results = AimogePollResultsDto(3, listOf(AimogePollCountDto("a", 1), AimogePollCountDto("b", 2)))
        fun shown(quiz: Boolean, mine: String?, correct: List<String>?) = messageHtmlToPlainText(
            aimogePollHtml(AimogePollDto(null, options, isQuiz = quiz), "p", AimogePollStateDto(false, mine, results, correct), now)
        )
        assertTrue("犬（正解）　1件 / 33%" in shown(true, "b", listOf("a")) && "猫（あなたの回答）　2件 / 67%" in shown(true, "b", listOf("a")))
        assertTrue("犬（正解・あなたの回答）　1件" in shown(true, "a", listOf("a")))
        assertFalse("正解" in shown(true, "a", null))
        assertFalse("正解" in shown(false, "a", listOf("a")))
        assertFalse("正解" in shown(true, null, null), "nothing is told before the answer")
    }

    // ---- The three ways a thread is read. ----

    private var clock = now.toEpochMilliseconds()
    private var threadJson = ""
    private var threadStatus = 200
    private var stateJson = """{"newPosts":[],"postStates":[]}"""
    private var snapshotJson = ""
    private val asked = mutableListOf<String>()

    private fun repo() = AimogeBoardRepository(FakeHttp(HttpStack.OkHttp) { request ->
        val path = request.encodedPath
        asked += path
        when {
            path.startsWith("/threads/") -> respond(stateJson, 200)
            path.startsWith("/thread/") -> respond(threadJson, threadStatus)
            path.endsWith("/snapshot.json") -> respond(snapshotJson, 200)
            else -> respond("{}", 404)
        }
    }.http, nowMillis = { clock })

    private fun uuid(seq: Int) = "01a1ab6e-0000-7000-8000-${seq.toString().padStart(12, '0')}"
    private fun post(seq: Int, more: String = "", body: String = "本文$seq") =
        """{"id":"${uuid(seq)}","seq":$seq,"postSequenceNo":${1000 + seq},"status":"public","body":"$body","createdAt":"2026-12-25T10:00:00.000Z"$more}"""
    private fun thread(posts: List<String>, more: String = "") =
        """{"id":"$FACTS_THREAD","expiresAt":"2026-12-27T00:00:00.000Z","posts":[${posts.joinToString(",")}]$more}"""
    /** 「AIによる要約」 stands under the first post from the read that first tells of one, and says where to read it. */
    @Test fun aSummaryOfTheThreadIsALineOfTheFirstPost() = runTest {
        val summary = ""","aiSummary":{"text":"要約","updatedAt":"2026-12-26T00:00:00Z","sourcePostSeqs":[0]}"""
        val link = "https://nijiurachan.net/#futacha-page/ai/ai2/$FACTS_THREAD"
        threadJson = thread(listOf(post(0), post(1)), ""","aiSummary":null""")
        val r = repo()
        assertFalse(link in r.getThread(FACTS_BOARD, FACTS_THREAD).posts[0].messageHtml)
        stateJson = """{"newPosts":[],"postStates":[]$summary}"""
        val page = assertNotNull(r.getThreadDelta(FACTS_BOARD, FACTS_THREAD))
        assertEquals(listOf(true, false), page.posts.map { link in it.messageHtml })
        assertEquals(resolveThreadTitle(page.posts[0].copy(messageHtml = "本文0")), resolveThreadTitle(page.posts[0]), "the title is the body's")
        stateJson = """{"newPosts":[],"postStates":[]}"""
        assertTrue(link in assertNotNull(r.getThreadDelta(FACTS_BOARD, FACTS_THREAD)).posts[0].messageHtml, "a read that says nothing of it takes nothing away")
        threadJson = thread(listOf(post(0)), summary)
        assertTrue(link in repo().getThread(FACTS_BOARD, FACTS_THREAD).posts[0].messageHtml)
    }

    private fun relay(before: String?, after: String?) = ""","threadRelay":{"seriesId":"$EARLIER","enabled":true,"state":"CREATED",""" +
        """"previousThreadId":${before?.let { "\"$it\"" }},"nextThreadId":${after?.let { "\"$it\"" }},"stopReason":null}"""
    private fun address(id: String) = "https://nijiurachan.net/b/ai2/thread/$id"

    @Test fun theThreadsBeforeAndAfterStandUnderTheFirstPostAndOpenInEveryMode() = runTest {
        threadJson = thread(listOf(post(0), post(1)), relay(EARLIER, null))
        val r = repo()
        val first = r.getThread(FACTS_BOARD, FACTS_THREAD)
        assertEquals("本文0\n\n前のスレ：${address(EARLIER)}", messageHtmlToPlainText(first.posts[0].messageHtml))
        assertEquals("本文1", messageHtmlToPlainText(first.posts[1].messageHtml), "only the first post names them")
        // The next thread is made while this one is open: an automatic read brings it.
        stateJson = """{"newPosts":[],"postStates":[]${relay(EARLIER, LATER)}}"""
        clock += 20_000
        val grown = withAimogeAutomaticFetch { r.getThread(FACTS_BOARD, FACTS_THREAD) }
        assertEquals(listOf("/thread/$FACTS_THREAD", "/threads/$FACTS_THREAD/state"), asked)
        val html = grown.posts[0].messageHtml
        assertEquals("本文0\n\n前のスレ：${address(EARLIER)}\n次のスレ：${address(LATER)}", messageHtmlToPlainText(html))
        assertEquals(listOf(address(EARLIER), address(LATER)), classicInlineLinks(html).map { it.url })
        // A read that says nothing of them keeps them.
        stateJson = """{"newPosts":[],"postStates":[]}"""
        clock += 20_000
        assertEquals(html, withAimogeAutomaticFetch { r.getThread(FACTS_BOARD, FACTS_THREAD) }.posts[0].messageHtml)
    }

    @Test fun whatIsNoThreadIdIsNoAddressAndNoReplyStandsInForTheFirstPost() {
        val op = AimogePostDto(id = "x", seq = 0, body = "本文")
        for (bad in listOf("", "abc", "../../x", "$EARLIER/../y", "<b>")) {
            assertEquals("本文", aimogePosts(listOf(op), "ai2", relay = AimogeThreadRelayDto(bad, bad)).single().messageHtml, bad)
        }
        val replies = aimogePosts(listOf(op.copy(id = "y", seq = 3)), "ai2", relay = AimogeThreadRelayDto(EARLIER, LATER))
        assertEquals("本文", replies.single().messageHtml)
    }

    @Test fun theArchivesCopyShowsAPollsResultsTheRightAnswersAndTheNextThread() = runTest {
        val poll = ""","poll":{"closesAt":"2027-01-01T00:00:00Z","isQuiz":true,"isClosed":%s,"totalVotes":%s,"options":[""" +
            """{"id":"a","label":"犬","voteCount":%s,"isCorrect":false},{"id":"b","label":"猫","voteCount":%s,"isCorrect":true}]}"""
        snapshotJson = """{"thread":${thread(emptyList(), relay(null, LATER))},"posts":[${post(0, poll.format("true", "4", "1", "3"))}]}"""
        val page = assertNotNull(repo().getArchivedThreadContent(FACTS_BOARD, FACTS_THREAD)).page
        assertTrue(page.archived)
        assertEquals(
            "本文0\n\nアンケート（クイズ）\n回答受付は終了しました\n最終結果\n・犬　1件 / 25%\n・猫（正解）　3件 / 75%\n合計 4件\n\n次のスレ：${address(LATER)}",
            messageHtmlToPlainText(page.posts.single().messageHtml)
        )
        // A copy without the votes: a fallen thread's quiz takes no answer whatever the copy says.
        snapshotJson = """{"thread":${thread(emptyList())},"posts":[${post(0, poll.format("false", "null", "null", "null"))}]}"""
        val untold = assertNotNull(repo().getArchivedThreadContent(FACTS_BOARD, FACTS_THREAD)).page.posts.single().messageHtml
        assertTrue("回答受付は終了しました" in untold && AIMOGE_POLL_LINK_PREFIX !in untold && "正解" !in untold, untold)
    }

    @Test fun aQuizInAClosedOrFallenThreadTakesNoAnswer() = runTest {
        val quiz = post(0, ""","poll":{"closesAt":"2026-12-01T00:00:00Z","isQuiz":true,"options":[{"id":"a","label":"犬"}]}""")
        for ((more, takes) in listOf("" to true, ""","closedAt":"2026-12-25T12:00:00Z"""" to false)) {
            threadJson = thread(listOf(quiz), more)
            assertEquals(takes, AIMOGE_POLL_LINK_PREFIX in repo().getThread(FACTS_BOARD, FACTS_THREAD).posts[0].messageHtml, more)
        }
        threadJson = thread(listOf(quiz))
        val r = repo()
        r.getThread(FACTS_BOARD, FACTS_THREAD)
        stateJson = """{"archivedAt":"2026-12-26T00:00:01Z","newPosts":[],"postStates":[]}"""
        clock += 20_000
        val fallen = withAimogeAutomaticFetch { r.getThread(FACTS_BOARD, FACTS_THREAD) }
        assertTrue(fallen.archived)
        assertFalse(AIMOGE_POLL_LINK_PREFIX in fallen.posts[0].messageHtml)
    }

    // ---- The poster's own replies and the スーパーそうだね. ----

    @Test fun thePostersRepliesAndTheSuperCountAreShownInTheHeaderOfEveryMode() = runTest {
        threadJson = thread(listOf(post(0), post(1, ""","showThreadOwner":true,"superSoudaneCount":2,"sodaneCount":5,"displayId":"abCD"""")))
        val r = repo()
        val reply = r.getThread(FACTS_BOARD, FACTS_THREAD).posts[1]
        assertEquals("スレ主", reply.author)
        assertEquals("そうだねx5", reply.saidaneLabel, "the ordinary count is read by its digits: nothing is added to it")
        assertTrue(reply.timestamp.endsWith(" スーパーそうだねx2 ID:abCD"), reply.timestamp)
        // ふたばー風 cuts the time at the ID, ふたったー風 and としあき(仮) take the ID out of it.
        val parts = futaberPostHeaderParts(1, reply, null, null, 0).map { it.text }
        assertTrue("スレ主" in parts && parts.any { it.endsWith("スーパーそうだねx2") }, "$parts")
        assertTrue(ftutterTimestampWithoutIdentity(reply).trim().endsWith("スーパーそうだねx2"), ftutterTimestampWithoutIdentity(reply))
        stateJson = """{"newPosts":[],"postStates":[{"seq":1,"status":"public","reactions":{"up":6,"super":3},"poll":null}]}"""
        clock += 20_000
        val grown = withAimogeAutomaticFetch { r.getThread(FACTS_BOARD, FACTS_THREAD) }.posts[1]
        assertTrue("スーパーそうだねx3 ID:abCD" in grown.timestamp, grown.timestamp)
        assertEquals("そうだねx6", grown.saidaneLabel)
        // The count grows on a living post: a saved copy of it is still a copy of this post.
        assertTrue(everyMhtPostIsIn(listOf(grown), listOf(reply)))
        assertFalse(everyMhtPostIsIn(listOf(grown.copy(timestamp = "26/12/24(木)10:00:00")), listOf(reply)))
        assertEquals(timestampWithoutAimogeCount(reply.timestamp), timestampWithoutAimogeCount(grown.timestamp))
    }

    @Test fun nothingIsAddedToAPostWithNeither() {
        val plain = AimogePostDto(id = "x", seq = 1, body = "本文", createdAt = "2026-12-25T10:00:00.000Z").toPost(1, "ai2")
        assertNull(plain.author)
        assertFalse("スーパー" in plain.timestamp)
        assertEquals("本文", plain.messageHtml)
        assertNull(AimogePostDto(id = "x", seq = 1, status = "unavailable", showThreadOwner = true).toPost(1).author)
    }

    // ---- The thread's name. ----

    @Test fun aThreadIsNamedByItsPostersWordsOnly() {
        fun op(body: String): Post = aimogePosts(
            listOf(AimogePostDto(id = "x", seq = 0, body = body, poll = AimogePollDto(null, options))), "ai2", relay = AimogeThreadRelayDto(EARLIER, LATER)
        ).single()
        assertEquals("題名", resolveThreadTitle(op("題名\n二行目")))
        assertEquals("題名二行目", ftutterThreadTitle(null, op("題名\n二行目")))
        // A first post with a picture and no text.
        assertEquals("無題", resolveThreadTitle(op("")))
        assertEquals("無題", ftutterThreadTitle(null, op("")))
    }
}
