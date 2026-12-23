package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.network.ArchiveSearchAnswer
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.network.ArchiveSearchScope
import com.valoser.futacha.shared.network.ArchiveSources
import com.valoser.futacha.shared.network.aimogeArchiveSearcher
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.offersOtherArchives
import com.valoser.futacha.shared.network.searchPastThreads
import com.valoser.futacha.shared.ui.board.catalog.ArchiveSearchState
import com.valoser.futacha.shared.ui.board.catalog.catalogArchiveSearchStateOf
import com.valoser.futacha.shared.ui.board.catalog.pastSearchAllSourcesOf
import com.valoser.futacha.shared.ui.ftutter.FtutterArchiveState
import com.valoser.futacha.shared.ui.ftutter.ftutterArchiveStateOf
import com.valoser.futacha.shared.ui.futaber.FutaberArchiveSearchState
import com.valoser.futacha.shared.ui.futaber.futaberArchiveNotice
import com.valoser.futacha.shared.ui.futaber.futaberArchiveSearchStateOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A past-log search says "none found" only when every place it asked answered. Before, a search whose inqueuet found
 * nothing and whose other places all failed answered an empty list, and the futacha, futaber and ftutter sheets showed
 * 「該当なし」 (the failed places were reported to nobody). Each mode shows the answer through one table, tried here for
 * every mode from the same rows; the search itself is tried for every answer of every place, in both orders of asking.
 */
class PastThreadSearchAnswerTableTest {
    private val original = aimogeArchiveSearcher

    @AfterTest fun restore() { aimogeArchiveSearcher = original }

    private enum class Kind { Rows, NoneFound, Retry }
    private data class Seen(val kind: Kind, val note: Boolean, val message: String?)

    private val item = ArchiveSearchItem("1", "may", "b", htmlUrl = "https://may.2chan.net/b/res/1.htm")

    private fun futacha(answer: ArchiveSearchAnswer): Seen = when (val s = catalogArchiveSearchStateOf(answer)) {
        is ArchiveSearchState.Success -> Seen(if (s.items.isEmpty()) Kind.NoneFound else Kind.Rows, s.note != null, null)
        is ArchiveSearchState.Error -> Seen(Kind.Retry, false, s.message)
        ArchiveSearchState.Idle, ArchiveSearchState.Loading -> error("an answer is never $s")
    }
    private fun futaber(answer: ArchiveSearchAnswer): Seen = when (val s = futaberArchiveSearchStateOf(answer)) {
        is FutaberArchiveSearchState.Results -> Seen(Kind.Rows, s.note != null, null)
        FutaberArchiveSearchState.Empty -> Seen(Kind.NoneFound, false, null)
        is FutaberArchiveSearchState.Error -> Seen(Kind.Retry, false, s.message)
        FutaberArchiveSearchState.Loading -> error("an answer is never loading")
    }
    private fun ftutter(answer: ArchiveSearchAnswer): Seen = when (val s = ftutterArchiveStateOf(answer)) {
        is FtutterArchiveState.Results -> Seen(Kind.Rows, s.note != null, null)
        FtutterArchiveState.Empty -> Seen(Kind.NoneFound, false, null)
        is FtutterArchiveState.Error -> Seen(Kind.Retry, false, s.message)
        FtutterArchiveState.Loading -> error("an answer is never loading")
    }

    @Test fun everyModeShowsEachAnswerTheSameWay() {
        val timeout = "過去ログ検索がタイムアウトしました"
        val rows: List<Pair<ArchiveSearchAnswer, Seen>> = listOf(
            ArchiveSearchAnswer.Found(listOf(item), emptyList()) to Seen(Kind.Rows, false, null),
            ArchiveSearchAnswer.Found(listOf(item), listOf("ふたポ：検索結果を取得できませんでした")) to Seen(Kind.Rows, true, null),
            ArchiveSearchAnswer.NoneFound to Seen(Kind.NoneFound, false, null),
            ArchiveSearchAnswer.Unknown(listOf("inqueuet：x", "ふたポ：y")) to
                Seen(Kind.Retry, false, "見つかりませんでしたが、問い合わせできなかった保存先があります（inqueuet：x、ふたポ：y）"),
            ArchiveSearchAnswer.Failed(IllegalStateException("壊れた答え")) to Seen(Kind.Retry, false, "壊れた答え"),
            ArchiveSearchAnswer.Failed(CancellationException("inside")) to Seen(Kind.Retry, false, timeout),
        )
        for ((answer, expected) in rows) {
            for ((mode, show) in listOf<Pair<String, (ArchiveSearchAnswer) -> Seen>>("futacha" to ::futacha, "futaber" to ::futaber, "ftutter" to ::ftutter)) {
                assertEquals(expected, show(answer), "$mode: $answer")
            }
        }
    }

    private enum class Place(val label: String) { Inqueuet("inqueuet："), Futapo("ふたポ："), Forest("ふたばフォレスト：") }
    private enum class Reply { Empty, Failed, Found }

    /** What the search should answer, from the order it asks in: the usual search stops at the first place that found. */
    private fun expected(replies: Map<Place, Reply>, sources: ArchiveSources): Pair<Kind, Set<String>> {
        val asked = if (sources == ArchiveSources.All) Place.entries else Place.entries.let { places ->
            val firstFound = places.indexOfFirst { replies.getValue(it) == Reply.Found }
            if (firstFound < 0) places else places.take(firstFound + 1)
        }
        val failed = asked.filter { replies.getValue(it) == Reply.Failed }.map { it.label }.toSet()
        val found = asked.any { replies.getValue(it) == Reply.Found }
        return when {
            found -> Kind.Rows to failed
            failed.isEmpty() -> Kind.NoneFound to failed
            else -> Kind.Retry to failed
        }
    }

    @Test fun theSearchSaysNoneFoundOnlyWhenEveryPlaceItAskedAnswered() = runBlocking<Unit> {
        var tried = 0
        var unknownSeen = 0
        for (inqueuet in Reply.entries) for (futapo in Reply.entries) for (forest in Reply.entries) for (sources in ArchiveSources.entries) {
            val replies = mapOf(Place.Inqueuet to inqueuet, Place.Futapo to futapo, Place.Forest to forest)
            val client = FakeHttp(HttpStack.OkHttp) { request ->
                when (request.host) {
                    "may.inqueuet.com" -> when {
                        "/res/" in request.url -> respond("<html></html>", 200, mapOf("Content-Type" to "text/html"))
                        inqueuet == Reply.Failed -> respond("down", 503)
                        inqueuet == Reply.Found -> respond(inqueuetFound, 200, mapOf("Content-Type" to "application/json"))
                        else -> respond("""{"results":[]}""", 200, mapOf("Content-Type" to "application/json"))
                    }
                    "kako.futakuro.com" -> when (futapo) {
                        Reply.Failed -> respond("down", 503)
                        Reply.Found -> respond(futapoLine, 200, mapOf("Content-Type" to "text/plain; charset=utf-8"))
                        Reply.Empty -> respond("", 200)
                    }
                    "futabaforest.net" -> when (forest) {
                        Reply.Failed -> respond("down", 503)
                        Reply.Found -> respond(forestHtml, 200, mapOf("Content-Type" to "text/html; charset=utf-8"))
                        Reply.Empty -> respond("<html></html>", 200)
                    }
                    else -> error("Unexpected host ${request.host}")
                }
            }
            try {
                val answer = searchPastThreads(client.http, Json { ignoreUnknownKeys = true }, "SKYRIM", ArchiveSearchScope("may", "b"), sources)
                val (kind, failed) = expected(replies, sources)
                val seen = when (answer) {
                    is ArchiveSearchAnswer.Found -> Kind.Rows to answer.unanswered.map { it.substringBefore('：') + "：" }.toSet()
                    ArchiveSearchAnswer.NoneFound -> Kind.NoneFound to emptySet()
                    is ArchiveSearchAnswer.Unknown -> Kind.Retry to answer.unanswered.map { it.substringBefore('：') + "：" }.toSet()
                    is ArchiveSearchAnswer.Failed -> error("$replies $sources: the search could run, but failed with ${answer.error}")
                }
                assertEquals(kind to failed, seen, "$replies $sources")
                if (answer is ArchiveSearchAnswer.Unknown) unknownSeen++
                tried++
            } finally { client.close() }
        }
        assertEquals(54, tried)
        // The rows where every place either failed or found nothing, with at least one failure, in both orders.
        assertEquals(14, unknownSeen)
    }

    /** Words of digits are a thread's number or a title: "none found" only after both were asked, at every place offered. */
    @Test fun digitsAreLookedUpAsANumberAndThenAsWords() = runBlocking<Unit> {
        for (typed in listOf("2024", "２０２４", " 1440038751 ")) for (numberKept in listOf(true, false)) for (titled in listOf(true, false)) for (sources in ArchiveSources.entries) {
            val asked = mutableListOf<String>()
            val client = FakeHttp(HttpStack.OkHttp) { request ->
                asked += request.url
                when (request.host) {
                    "may.inqueuet.com" -> when {
                        "/res/1417196768" in request.url -> respond("<html></html>", 200)
                        "/res/" in request.url -> if (numberKept) respond("<html></html>", 200) else respond("", 404)
                        titled -> respond(inqueuetFound, 200, mapOf("Content-Type" to "application/json"))
                        else -> respond("""{"results":[]}""", 200, mapOf("Content-Type" to "application/json"))
                    }
                    else -> respond("", 200)
                }
            }
            try {
                val answer = searchPastThreads(client.http, Json { ignoreUnknownKeys = true }, typed, ArchiveSearchScope("may", "b"), sources)
                val row = "$typed kept=$numberKept titled=$titled $sources: $asked"
                assertEquals(numberKept || titled, answer is ArchiveSearchAnswer.Found, row)
                val number = typed.trim().map { '0' + Character.digit(it, 10) }.joinToString("")
                assertEquals("https://may.inqueuet.com/b/res/$number.htm", asked.first(), row)
                assertTrue(asked.first().all { it.code < 128 }, row)
                if (!numberKept) assertTrue(asked.any { "may.inqueuet.com/search?" in it }, "searched as words: $row")
                if (answer is ArchiveSearchAnswer.NoneFound || sources == ArchiveSources.All) {
                    assertTrue(asked.any { "futakuro.com" in it } && asked.any { "futabaforest.net" in it }, "every place was asked: $row")
                }
            } finally { client.close() }
        }
    }

    @Test fun aTimeoutInsideIsAnAnswerAndLeavingStillEndsTheSearch() = runBlocking<Unit> {
        val aimoge = ArchiveSearchScope("aimoge", "aimg", "aimg")
        val unused = FakeHttp(HttpStack.OkHttp) { error("an あいもげ board never asks the Futaba places") }
        try {
            aimogeArchiveSearcher = { _, _, _, _ -> withTimeout(1) { awaitCancellation() } }
            val timedOut = searchPastThreads(unused.http, Json, "x", aimoge, ArchiveSources.Usual)
            assertTrue(timedOut is ArchiveSearchAnswer.Failed && timedOut.error is CancellationException, "$timedOut")
            assertEquals("過去ログ検索がタイムアウトしました", (futacha(timedOut).message))

            val started = CompletableDeferred<Unit>()
            aimogeArchiveSearcher = { _, _, _, _ -> started.complete(Unit); awaitCancellation() }
            val search = async { searchPastThreads(unused.http, Json, "x", aimoge, ArchiveSources.Usual) }
            started.await()
            search.cancel()
            assertFailsWith<CancellationException> { search.await() }
        } finally { unused.close() }
    }

    @Test fun anAimogeBoardOffersAndAsksOnlyItsOwnArchive() = runBlocking<Unit> {
        val aimoge = ArchiveSearchScope("aimoge", "aimg", "aimg")
        val futaba = ArchiveSearchScope("may", "b")
        assertTrue(futaba.offersOtherArchives())
        assertTrue(!aimoge.offersOtherArchives())
        assertEquals(listOf(AIMOGE_PAST_SEARCH_NOTICE), pastThreadSearchNoticeMessages(aimoge))
        assertTrue(pastThreadSearchNoticeMessages(futaba).any { "ふたポ" in it })
        assertEquals(AIMOGE_PAST_SEARCH_NOTICE, futaberArchiveNotice(aimoge))
        assertTrue("ふたポ" !in futaberArchiveNotice(aimoge))

        var futabaRequests = 0
        var aimogeSearches = 0
        val client = FakeHttp(HttpStack.OkHttp) { futabaRequests++; respond("[]", 200) }
        try {
            aimogeArchiveSearcher = { slug, _, _, _ -> aimogeSearches++; listOf(ArchiveSearchItem("t", "aimoge", slug, htmlUrl = "u")) }
            for (sources in ArchiveSources.entries) {
                assertTrue(searchPastThreads(client.http, Json, "x", aimoge, sources) is ArchiveSearchAnswer.Found)
            }
            assertEquals(2, aimogeSearches)
            assertEquals(0, futabaRequests)
            // futacha's sheet offers no search of every place there, nor without words or a client.
            assertNull(pastSearchAllSourcesOf(client.http, "x", aimoge))
            assertNull(pastSearchAllSourcesOf(client.http, " ", futaba))
            assertNull(pastSearchAllSourcesOf(null, "x", futaba))
            assertTrue(pastSearchAllSourcesOf(client.http, "x", futaba) != null)
        } finally { client.close() }
    }

    private val inqueuetFound = """
        {"q":"SKYRIM","count":1,"results":[{"id":"may/b/1417196768","server":"may","board":"b","thread_no":"1417196768",
        "reply_count":1000,"title":"SKYRIM","archive_url":"https://may.inqueuet.com/b/res/1417196768.htm"}]}
    """.trimIndent()
    private val futapoLine =
        "http://may.2chan.net/b/res/1440038751.htm<>http://kako.futakuro.com/futa/may_b/1440038751/0s.jpg<>25<>0<>1791378010<>0<>0<>&gt;SKYRIM skyrim<>1<>42<>50<><><><>"
    private val forestHtml = """
        <table class='c5-1'><tr>
        <td class='c5-2'><a href='b/res/1440038751.htm' target='_blank'><div><img src='b/cat/1791378010612s.jpg' border=0 alt=''><br><small>SKYRIM s</small><br><font size=2>25</font></div></a></td>
        </tr></table>
    """.trimIndent()
}
