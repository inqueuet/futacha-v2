package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.parser.ThreadHtmlParserCore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.ftutter.FtutterThreadLoadState
import com.valoser.futacha.shared.ui.futaber.FutaberNewCountNotice
import com.valoser.futacha.shared.ui.futaber.FutaberPageListeners
import com.valoser.futacha.shared.ui.futaber.FutaberThreadAutoSaver
import com.valoser.futacha.shared.ui.futaber.FutaberThreadLoadState
import com.valoser.futacha.shared.ui.futaber.FutaberThreadPages
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import com.valoser.futacha.shared.ui.toshiaki.loadCompatThreadWithFallback
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A page that lacks replies is filled in from the archives, which may not answer: a screen with nothing on it shows the
 * page it has while they are asked, in every mode. It stayed empty for some 8 seconds (ふたちゃ showed the page first).
 */
@RunWith(RobolectricTestRunner::class)
class PageShownWhileArchivesAreAskedTest {
    private val source = "https://may.2chan.net/b/res/123.htm"
    private val op = """<span class="cno">No.123</span><blockquote>OP</blockquote>"""
    private val reply = """<table border=0><tr><td><span class="cno">No.124</span><blockquote>reply</blockquote></td></tr></table>"""
    private val cut = runBlocking { ThreadHtmlParserCore.parseThread("""<div class="thre">$op</div>""").copy(isTruncated = true) }
    private val board = BoardSummary("may", "may", "", "https://may.2chan.net/b/", "")

    /** The shared repository over a board that answers [page], with archives that answer once [archives] is completed. */
    private fun withSite(page: ThreadPage, block: suspend (repository: BoardRepository, archives: CompletableDeferred<Unit>) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("first-page").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        val archives = CompletableDeferred<Unit>()
        val client = FakeHttp(HttpStack.OkHttp) { _ ->
            archives.await()
            respond("<script>\$data = `$op$reply`;</script>", headers = mapOf("Content-Type" to "text/html; charset=UTF-8"))
        }
        val site = object : BoardRepository by FakeBoardRepository() {
            override suspend fun getThreadContent(board: String, threadId: String) = ThreadPageContent(page)
        }
        try {
            store.initialize()
            withTimeout(30_000) { block(FutachaSharedBoardRepository(site, store, client.http, entryRefreshOffered = true), archives) }
        } finally { client.close(); store.close(); val _ = root.deleteRecursively() }
    }

    @Test fun theCutPageIsHandedOverBeforeTheArchivesAnswer() = withSite(cut) { repository, archives ->
        val first = CompletableDeferred<ThreadPage>()
        val whole = kotlinx.coroutines.CoroutineScope(kotlin.coroutines.coroutineContext).async {
            fetchShownThreadPage(repository, board.url, "123", source) { first.complete(it) }
        }
        assertEquals(listOf("123"), first.await().posts.map { it.id })
        assertFalse(whole.isCompleted)
        archives.complete(Unit)
        assertEquals(listOf("123", "124"), whole.await().page.posts.map { it.id })
    }

    @Test fun aWholePageIsNotHandedOverTwice() = withSite(cut.copy(isTruncated = false)) { repository, _ ->
        var handed = 0
        assertEquals(1, fetchShownThreadPage(repository, board.url, "123", source) { handed++ }.page.posts.size)
        assertEquals(0, handed)
    }

    @Test fun futaberShowsThePageAndThenTheWholeOneAsTheOpening() = withSite(cut) { repository, archives ->
        val state = FutaberThreadLoadState()
        val told = mutableListOf<Int>()
        val pages = FutaberThreadPages(state, board, FutaberThreadRef("may", "123", "題", "", 0), repository, null, Json,
            FutaberThreadAutoSaver(), FutaberNewCountNotice(null)) {
            FutaberPageListeners({ told += it.size }, {}, {}, null, null)
        }
        val opening = kotlinx.coroutines.CoroutineScope(kotlin.coroutines.coroutineContext).async { pages.refresh(null, automatic = false) }
        while (state.load.page == null) kotlinx.coroutines.delay(5)
        assertEquals(1, state.load.page?.posts?.size)
        assertTrue(state.load.isLoading, "still being filled in")
        assertFalse(state.liveConfirmed)
        archives.complete(Unit)
        opening.await()
        assertEquals(2, state.load.page?.posts?.size)
        assertTrue(state.liveConfirmed)
        assertNull(state.previousPage, "the opening leaves nothing to go back to")
        assertEquals(listOf(1, 2), told)
        // A refresh keeps what is on the screen until the whole page came.
        pages.refresh(null, automatic = false)
        assertEquals(listOf(1, 2, 2), told)
    }

    @Test fun ftutterShowsItOnlyOnAnEmptyScreen() {
        val state = FtutterThreadLoadState(pageInitial = null, fallenInitial = false, readThroughInitial = -1)
        assertFalse(state.showFirst(cut.copy(posts = emptyList())))
        assertTrue(state.showFirst(cut))
        assertFalse(state.liveConfirmed)
        assertFalse(state.showFirst(cut.copy(isTruncated = false)), "what is on the screen stays")
    }

    /** From the board and from the cache server; [first] is told before the first archive is asked. */
    @Test fun toshiakiIsGivenThePageBeforeTheArchivesAreAsked() = runBlocking {
        for (cache in listOf(false, true)) {
            val order = mutableListOf<String>()
            val result = loadCompatThreadWithFallback(
                source, cacheEnabled = cache, cacheBaseUrl = null, expectedReplyCount = 1,
                archiveLoader = { order += "archive"; error("silent") }, onFirstPage = { order += "first${it.posts.size}" }
            ) { url -> if (cache && url == source) error("down") else cut }
            assertEquals(1, result.getOrThrow().page.posts.size)
            assertEquals("first1", order.first())
            assertEquals(1, order.count { it.startsWith("first") })
            assertTrue(order.size > 1, "$order")
        }
    }
}
