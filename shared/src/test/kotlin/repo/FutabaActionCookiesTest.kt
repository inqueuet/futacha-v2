package com.valoser.futacha.shared.repo

import com.valoser.futacha.shared.network.HttpBoardApi
import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.http.futabaUse
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.RecordingWebViewCookies
import com.valoser.futacha.shared.ui.toshiaki.toCompatUserMessage
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A person's action (そうだね, del, a deletion) on a board whose cookies went while the app runs: the board is made ready
 * again before the action, and a cookie the server hands out with a refusal is kept for the next try.
 */
class FutabaActionCookiesTest {
    /** As the real server: pages that make cookies hand out the missing ones; an action without them is refused with new ones. */
    private class Server(val setupGivesCookies: Boolean = true) {
        val accepted = mutableListOf<String>()
        val refused = mutableListOf<String>()
        val storage = PersistentCookieStorage(InMemoryFileSystem(), "cookies.json")
        val cookies = CookieRepository(storage, RecordingWebViewCookies())
        private val issued = listOf("Set-Cookie" to "posttime=1798272565518; path=/; domain=.2chan.net; Max-Age=8640000",
            "Set-Cookie" to "ptmt=abc; path=/; domain=.2chan.net; Max-Age=349124682")
        val http = FakeHttp(okHttp = { futabaUse(cookies = storage) }) { request -> answer(request) }
        val repository = DefaultBoardRepository(api = HttpBoardApi(http.http), parser = com.valoser.futacha.shared.parser.createHtmlParser(), cookieRepository = cookies)

        private fun FakeHttpScope.answer(request: FakeRequest): FakeResponse {
            val held = request.header("cookie").orEmpty().contains("posttime=")
            val action = when {
                request.encodedPath == "/sd.php" -> "vote"
                request.encodedPath == "/del.php" -> "del"
                request.bodyText.contains("usrdel") -> "delete"
                else -> null
            }
            if (action == null) return respondHeaders("<html></html>", 200, if (held || !setupGivesCookies) emptyList() else issued)
            if (held) { accepted += action; return respond(if (action == "vote") "1" else "ok") }
            refused += action
            return respondHeaders(REFUSAL, 200, issued)
        }

        suspend fun act(action: String): Result<Unit> = runCatching {
            when (action) {
                "vote" -> repository.voteSaidane(BOARD, "1", "2")
                "del" -> repository.requestDeletion(BOARD, "1", "2", "110")
                else -> repository.deleteByUser(BOARD, "1", "2", "key", false)
            }
        }
    }

    @Test
    fun anActionAfterTheCookiesWentMakesTheBoardReadyAgain() = runBlocking {
        for (action in ACTIONS) {
            val server = Server()
            server.act(action).getOrThrow()
            server.cookies.clearAll()
            val second = server.act(action)
            assertEquals(listOf(action, action), server.accepted, "$action: ${second.exceptionOrNull()?.message}; refused ${server.refused}")
        }
    }

    @Test
    fun aCookieGivenWithARefusalIsKeptForTheNextTry() = runBlocking {
        for (action in ACTIONS) {
            val server = Server(setupGivesCookies = false)
            val first = server.act(action)
            val second = server.act(action)
            assertEquals(listOf(action), server.refused, "$action: ${first.exceptionOrNull()?.message} / ${second.exceptionOrNull()?.message}")
            assertEquals(listOf(action), server.accepted, action)
        }
    }

    /** The layout cookie alone deleted (the cookie screen deletes one at a time): the next catalog sets it again. */
    @Test
    fun aCatalogWhoseLayoutCookieWentIsSetUpAgain() = runBlocking {
        val server = Server()
        val mode = com.valoser.futacha.shared.model.CatalogMode.Catalog
        val settings = com.valoser.futacha.shared.model.CatalogFetchSettings(rows = 60)
        fun setups() = server.http.requests.count { it.encodedQuery == "mode=catset" }
        runCatching { server.repository.getCatalogWithSettings(BOARD, mode, settings) }
        assertEquals(1, setups())
        runCatching { server.repository.getCatalogWithSettings(BOARD, mode, settings) }
        assertEquals(1, setups(), "nothing went, nothing is set up again")
        server.cookies.requestCookies().filter { it.name == "cxyl" }.forEach { server.cookies.deleteCookie(it.domain, it.path, it.name) }
        runCatching { server.repository.getCatalogWithSettings(BOARD, mode, settings) }
        assertEquals(2, setups())
    }

    /** Every mode tells the site's reason: としあき(仮) hid it behind "could not be sent". */
    @Test
    fun aRefusalSaysTheSitesReason() = runBlocking {
        for (action in ACTIONS) {
            val refusal = checkNotNull(Server(setupGivesCookies = false).act(action).exceptionOrNull())
            assertEquals("送信できませんでした（$REFUSAL）", refusal.toCompatUserMessage("送信できませんでした"), action)
        }
    }

    private companion object {
        const val REFUSAL = "クッキーを有効にしてもう一度送信してください"
        const val BOARD = "https://may.2chan.net/b/"
        val ACTIONS = listOf("vote", "del", "delete")
    }
}
