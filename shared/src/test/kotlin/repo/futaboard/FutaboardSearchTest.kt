package com.valoser.futacha.shared.repo.futaboard

import com.valoser.futacha.shared.network.ServerPostSearch
import com.valoser.futacha.shared.network.futaboard.futaboardSearchBoard
import com.valoser.futacha.shared.network.futaboard.parseFutaboardSearch
import com.valoser.futacha.shared.network.futaboard.searchFutaboardPosts
import com.valoser.futacha.shared.network.serverPostSearchTitle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ふたボード's own post search: its page in the shape read on 2026-12-28, with made-up words. */
@RunWith(RobolectricTestRunner::class)
class FutaboardSearchTest {
    private fun post(no: Int, body: String, middle: String = "", date: String = "26/10/21(水)23:12:09") =
        "<table><tr><th>…</th><td><span class=\"s1\">無念</span> Name <span class=\"s2\">としあき</span> $date <span class=\"cno\">No.$no</span>$middle<blockquote>$body</blockquote></td></tr></table>\n"
    private fun page(threads: String) = """<html><head><title>検索</title></head><body><form action="search.php" method="POST"><input name="keyword"></form>
        <div class=d6><div class=d7><h4>[言葉]の検索結果</h4>
        $threads<hr></div></div></body></html>"""
    private val picture = "<br> &nbsp; 画像ファイル名：<a href=\"src/178.jpg\" target=_blank>178.jpg</a>-(9 B) <br><a href=\"src/178.jpg\"><img src=\"thumb/178s.jpg\" width=177 height=250></a>"
    private val found = page(
        "<h3><a href=\"res/34190.htm\">No.34190のスレッド</a></h3>\n" + post(34235, "言葉の&amp;一つ目<br>二行目") + post(34236, "二つ目", picture, "26/10/21(水)23:12:13 ID:abc/1.") +
            "<hr><h3><a href=\"res/934.htm\">No.934のスレッド</a></h3>\n" + post(934, "スレ文<br>続き", picture)
    )

    @Test fun thePostsAreReadThreadByThread() {
        val rows = parseFutaboardSearch(found, FUTABOARD_MAY)
        assertEquals(listOf("34190" to "34235", "34190" to "34236", "934" to "934"), rows.map { it.thread.id to it.postId })
        assertEquals(listOf("https://board.futakuro.com/may/res/34190.htm", "https://board.futakuro.com/may/res/934.htm"), rows.map { it.thread.threadUrl }.distinct())
        assertEquals("言葉の&一つ目\n二行目", rows[0].text)
        assertEquals("26/10/21(水)23:12:13", rows[1].date)
        // A reply's words and picture are not its thread's.
        assertNull(rows[1].thread.title); assertNull(rows[1].thread.thumbnailUrl)
        assertEquals("スレ文", rows[2].thread.title)
        assertEquals("https://board.futakuro.com/may/thumb/178s.jpg", rows[2].thread.thumbnailUrl)
    }

    @Test fun nothingFoundIsNotAPageThatCannotBeRead() {
        assertEquals(emptyList(), parseFutaboardSearch(page(""), FUTABOARD_MAY))
        for (other in listOf("", "<html><body>キーワードを入力してください。</body></html>", FutaboardAnswers.REFUSED,
            page("<h3><a href=\"res/5.htm\">No.5のスレッド</a></h3><p>知らない形</p>"))) assertFailsWith<IllegalStateException>(other) { parseFutaboardSearch(other, FUTABOARD_MAY) }
    }

    @Test fun aPageCutShortOrFullOfPostsStillEnds() {
        for (length in found.indices step 7) runCatching { parseFutaboardSearch(found.substring(0, length), FUTABOARD_MAY) }
        val many = page("<h3><a href=\"res/1.htm\">No.1のスレッド</a></h3>" + (2..900).joinToString("") { post(it, "x") })
        assertEquals(500, parseFutaboardSearch(many, FUTABOARD_MAY).size)
    }

    @Test fun theSiteIsAskedOnceAsItsFormAsks() = FutaboardUnderTest { respond(found) }.use { site ->
        assertEquals(3, runBlocking { searchFutaboardPosts(site.fake.http, FUTABOARD_MAY, " 言葉 a&b ") }.size)
        val request = site.fake.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://board.futakuro.com/may/search.php", request.url)
        assertEquals("keyword=%E8%A8%80%E8%91%89+a%26b", request.bodyText.replace("%20", "+"))
    }

    @Test fun aFailureIsToldAndNotAskedAgain() {
        for (status in listOf(403, 500, 503)) FutaboardUnderTest { respond("x", status) }.use { site ->
            assertTrue(runCatching { runBlocking { searchFutaboardPosts(site.fake.http, FUTABOARD_IMG, "語") } }.isFailure)
            assertEquals(1, site.fake.requests.size, "$status")
        }
        FutaboardUnderTest { respond(found) }.use { site ->
            for ((board, word) in listOf(FUTABOARD_MAY to " ", FUTABOARD_MAY to "あ".repeat(201), "https://may.2chan.net/b/" to "語"))
                assertTrue(runCatching { runBlocking { searchFutaboardPosts(site.fake.http, board, word) } }.isFailure)
            assertTrue(site.fake.requests.isEmpty())
        }
    }

    @Test fun theMenusOfTheModesNameIt() {
        assertEquals("ふたボードのレス検索", serverPostSearchTitle(FUTABOARD_MAY))
        assertEquals(ServerPostSearch.FUTABOARD, ServerPostSearch.of("https://board.futakuro.com/img/futaba.htm"))
        assertEquals(ServerPostSearch.FUTABA, ServerPostSearch.of("https://may.2chan.net/b/futaba.php"))
        assertNull(futaboardSearchBoard("https://board.futakuro.com/")); assertNull(futaboardSearchBoard("https://may.2chan.net/b/"))
    }
}
