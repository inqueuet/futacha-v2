package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.parser.ThreadHtmlParserCore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Rule

/** The archived copy of a thread that fell off its board, as the ふたばー風 thread screen asks for it. */
class FutaberArchivedThreadTest {
    @get:Rule val never = NeverCalled()

    private val board = "https://may.2chan.net/b/"
    private val html = """<html><body><span class="thre" data-res="123">
        <span class="cno">No.123</span><blockquote>archived body</blockquote></span></body></html>"""

    private fun repository(load: suspend () -> ThreadPageContent) = object : BoardRepository by FakeBoardRepository() {
        override suspend fun getThreadContentByUrl(threadUrl: String) = load()
    }

    @Test fun anArchiveThatHasTheThreadGivesItsPage() = runBlocking<Unit> {
        val client = FakeHttp(HttpStack.OkHttp) { error("The board's own archive answered; no third party is asked") }
        try {
            val copy = futaberArchivedThread(client.http, repository { ThreadPageContent(ThreadHtmlParserCore.parseThread(html, board)) }, "123", board, Json)
            val page = assertIs<ArchivedThreadAnswer.Found>(copy).copy.over(visible = null, visibleIsLocalCopy = false)
            assertEquals("123", page.threadId)
            assertEquals("archived body", page.posts.first().messageHtml)
        } finally { client.close() }
    }

    /** An archive that stopped early never takes away the posts on screen, in either order of who holds more. */
    @Test fun aShorterArchiveKeepsThePostsOnScreen() = runBlocking<Unit> {
        suspend fun page(vararg ids: String, body: String) = ThreadHtmlParserCore.parseThread(html, board).let { page ->
            page.copy(posts = ids.map { page.posts.first().copy(id = it, messageHtml = body) })
        }
        val visible = page("123", "124", "125", body = "seen")
        val copy = com.valoser.futacha.shared.ui.board.thread.ArchivedThreadCopy(page("123", "124", body = "archive"), "123")
        val shown = copy.over(visible, visibleIsLocalCopy = false)
        assertEquals(listOf("123", "124", "125"), shown.posts.map { it.id })
        assertEquals(listOf("archive", "archive", "seen"), shown.posts.map { it.messageHtml })
        assertEquals(listOf("seen", "seen", "seen"), copy.over(visible, visibleIsLocalCopy = true).posts.map { it.messageHtml })
        assertEquals(listOf("123", "124"), copy.over(visible.copy(threadId = "999"), visibleIsLocalCopy = false).posts.map { it.id })
    }

    @Test fun noArchiveHavingItGivesNullSoTheLoadErrorIsKept() = runBlocking<Unit> {
        val client = FakeHttp(HttpStack.OkHttp) { respond("missing", 404) }
        try {
            assertEquals(ArchivedThreadAnswer.None, futaberArchivedThread(client.http, repository { throw NetworkException("gone", statusCode = 404) }, "123", board, Json))
        } finally { client.close() }
    }

    @Test fun withoutAConnectionThereIsNothingToAsk() = runBlocking<Unit> {
        assertEquals(ArchivedThreadAnswer.Unreached, futaberArchivedThread(null, repository { never("must not be asked") }, "123", board, Json))
    }

    @Test fun leavingTheScreenCancelsTheLookup() = runBlocking<Unit> {
        val client = FakeHttp(HttpStack.OkHttp) { error("A cancelled lookup must not fall through to another archive") }
        try {
            assertFailsWith<CancellationException> {
                futaberArchivedThread(client.http, repository { throw CancellationException("left the thread") }, "123", board, Json)
            }
        } finally { client.close() }
    }
}
