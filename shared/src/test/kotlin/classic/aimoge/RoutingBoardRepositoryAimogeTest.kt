package com.valoser.futacha.shared.classic.aimoge

import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.normalizeArchiveReportThreadUrl
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.aimoge.AimogeApiException
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.RoutingBoardRepository
import com.valoser.futacha.shared.repo.aimoge.AIMOGE_APPROVAL_NEEDED_MESSAGE
import com.valoser.futacha.shared.repo.aimoge.AimogeBoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.repo.withSiteRouting
import com.valoser.futacha.shared.ui.board.FutachaSharedBoardRepository
import com.valoser.futacha.shared.ui.board.shouldOfferCookieManagerForPostingFailure
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_CACHE_AVAILABLE_KEY
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_CACHE_ENABLED_KEY
import com.valoser.futacha.shared.ui.toshiaki.buildCompatArchiveThreadCandidates
import com.valoser.futacha.shared.ui.image.archiveImageFallbackCandidates
import com.valoser.futacha.shared.util.JvmFileSystem
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.HttpStack
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val UUID = "0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f"
private const val A_BOARD = "https://nijiurachan.net/b/aimoge/"
private const val A_THREAD = "https://nijiurachan.net/b/aimoge/thread/$UUID"
private const val F_BOARD = "https://may.2chan.net/b/"

/** AM-B4: the routing, the Futaba-only paths shut for あいもげ, and the current write calls refused without a request. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class RoutingBoardRepositoryAimogeTest {
    /** Counts the calls that reach it; everything else is the fake's. */
    private class Counting(private val inner: BoardRepository = FakeBoardRepository()) : BoardRepository by inner {
        val calls = mutableListOf<String>()
        override suspend fun getThreadContent(board: String, threadId: String): ThreadPageContent {
            calls += "thread $board"; return ThreadPageContent(ThreadPage(threadId, null, null, null, emptyList()))
        }
        override suspend fun getThreadContentByUrl(threadUrl: String): ThreadPageContent {
            calls += "url $threadUrl"; return ThreadPageContent(ThreadPage("t", null, null, null, emptyList()))
        }
        override suspend fun getCatalogPage(board: String, mode: CatalogMode) = inner.getCatalogPage(board, mode).also { calls += "catalog $board" }
        override suspend fun getCatalog(board: String, mode: CatalogMode) = inner.getCatalog(board, mode).also { calls += "catalogList $board" }
        override suspend fun getArchivedThreadContent(board: String, threadId: String): ThreadPageContent? { calls += "archive $board"; return null }
        override suspend fun probeThread(threadUrl: String): ThreadPresence { calls += "gone $threadUrl"; return ThreadPresence.ALIVE }
        var closed = 0
        override fun close() { closed++ }
    }

    @Test
    fun whileAimogeIsOffEverythingGoesToFutaba() = runBlocking {
        val futaba = Counting(); val aimoge = Counting(); val futaboard = Counting()
        val routing = RoutingBoardRepository(futaba, aimoge, futaboard)
        routing.getThreadContent(A_BOARD, UUID)
        routing.getArchivedThreadContent(A_BOARD, UUID)
        assertEquals(2, futaba.calls.size)
        assertTrue(aimoge.calls.isEmpty() && futaboard.calls.isEmpty())
    }

    @Test
    fun eachSiteGoesToItsOwnRepository() = withAimoge {
        runBlocking {
            val futaba = Counting(); val aimoge = Counting(); val futaboard = Counting()
            val routing = RoutingBoardRepository(futaba, aimoge, futaboard)
            routing.getThreadContent(A_BOARD, UUID)
            routing.getThreadContentByUrl(A_THREAD)
            routing.getArchivedThreadContent(A_BOARD, UUID)
            routing.probeThread(A_THREAD)
            routing.getThreadContent(F_BOARD, "1")
            routing.getArchivedThreadContent(F_BOARD, "1")
            assertEquals(listOf("thread $A_BOARD", "url $A_THREAD", "archive $A_BOARD", "gone $A_THREAD"), aimoge.calls)
            assertEquals(listOf("thread $F_BOARD", "archive $F_BOARD"), futaba.calls)
            routing.getThreadContent("https://board.futakuro.com/may/", "1")
            routing.getThreadContentByUrl("https://board.futakuro.com/may/res/1.htm")
            routing.probeThread("https://board.futakuro.com/may/res/1.htm")
            assertEquals(3, futaboard.calls.size, futaboard.calls.toString())
            assertEquals(2, futaba.calls.size, "ふたボード went to Futaba")
            routing.close()
            assertEquals(1, futaba.closed); assertEquals(1, aimoge.closed); assertEquals(1, futaboard.closed)
        }
    }

    @Test
    fun theAimogeClientIsOnlyMadeForAnAimogeRequest() = withAimoge {
        runBlocking {
            var made = 0
            val routing = withSiteRouting(Counting(), Counting()) { made++; (FakeHttp(HttpStack.OkHttp) { respond("{}", 404) }).http }
            routing.getThreadContent(F_BOARD, "1")
            routing.close()
            assertEquals(0, made)
        }
    }

    /** The current write calls (the 26 call sites of the plan go through these 8): refused, nothing sent, also via routing. */
    @Test
    fun writeCallsSendNothingForAimogeBeforeApproval() = withAimoge {
        runBlocking {
            val requests = mutableListOf<FakeRequest>()
            val client = FakeHttp(HttpStack.OkHttp) { requests += it; respond("{}", 200) }
            val routing = RoutingBoardRepository(Counting(), AimogeBoardRepository(client.http), Counting())
            val writes: List<Pair<String, suspend () -> Any?>> = listOf(
                "replyToThread" to { routing.replyToThread(A_BOARD, UUID, "", "", "", "本文", "", null, true) },
                "createThread" to { routing.createThread(A_BOARD, "", "", "", "本文", "", null, true) },
                "voteSaidane" to { routing.voteSaidane(A_BOARD, UUID, "1") },
                "requestDeletion" to { routing.requestDeletion(A_BOARD, UUID, "1", "110") },
                "deleteByUser" to { routing.deleteByUser(A_BOARD, UUID, "1", "key", false) },
                "voteSaidaneResponse" to { routing.voteSaidaneResponse(A_BOARD, UUID, "1") },
                "requestDeletionResponse" to { routing.requestDeletionResponse(A_BOARD, UUID, "1", "110") },
                "deleteByUserResponse" to { routing.deleteByUserResponse(A_BOARD, UUID, "1", "key", false) },
            )
            for ((name, write) in writes) {
                val failure = assertFailsWith<NetworkException>(name) { write() }
                // Not approved (AM-B9): the approval is asked for and nothing is read or sent.
                assertEquals(AIMOGE_APPROVAL_NEEDED_MESSAGE, failure.message, name)
            }
            assertTrue(requests.isEmpty(), requests.joinToString { it.url })
            client.close()
        }
    }

    @Test
    fun theSharedRepositoryPassesAimogeStraightThrough() = withAimoge {
        runBlocking {
            val root = Files.createTempDirectory("am-b4-shared").toFile()
            val requests = mutableListOf<FakeRequest>()
            val client = FakeHttp(HttpStack.OkHttp) { requests += it; respond("missing", 404) }
            try {
                val store = androidCompatibilityStore(JvmFileSystem(root))
                store.initialize()
                store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, "ON")
                store.savePreference(TOSHIAKI_CACHE_AVAILABLE_KEY, "ON")
                // The record names the server it speaks for (the default one here).
                store.savePreference(com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_CACHE_STATUS_URL_KEY, com.valoser.futacha.shared.ui.toshiaki.effectiveCompatCacheBaseUrl(null))
                val delegate = Counting()
                val shared = FutachaSharedBoardRepository(delegate, store, client.http, entryRefreshOffered = true)
                shared.getThreadContent(A_BOARD, UUID)
                val content = shared.getThreadContentByUrl(A_THREAD)
                shared.getCatalogPage(A_BOARD, CatalogMode.Catalog)
                shared.getCatalog(A_BOARD, CatalogMode.Catalog)
                // A truncated page would ask the Futaba archives: not for あいもげ.
                shared.supplement(A_THREAD, content.copy(page = content.page.copy(isTruncated = true)))
                assertEquals(
                    listOf("thread $A_BOARD", "url $A_THREAD", "catalog $A_BOARD", "catalogList $A_BOARD"),
                    delegate.calls
                )
                assertTrue(requests.isEmpty(), requests.joinToString { it.url })
            } finally {
                client.close()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun anAimogeFailureNeverOffersTheCookieScreen() {
        val words = "posttime cookie ipアドレス 期限"
        assertTrue(shouldOfferCookieManagerForPostingFailure(NetworkException(words)))
        assertFalse(shouldOfferCookieManagerForPostingFailure(NetworkException(words, cause = AimogeApiException("x", 403, words, null))))
        assertFalse(withAimoge { shouldOfferCookieManagerForPostingFailure(NetworkException(words), boardUrl = A_BOARD) })
        assertTrue(shouldOfferCookieManagerForPostingFailure(NetworkException(words), boardUrl = F_BOARD))
    }

    @Test
    fun theFutabaArchivesNeverSeeAnAimogeAddress() {
        assertTrue(buildCompatArchiveThreadCandidates(A_THREAD).isEmpty())
        assertTrue(buildCompatArchiveThreadCandidates("https://may.2chan.net/b/res/1.htm").isNotEmpty())
        assertNull(normalizeArchiveReportThreadUrl(A_THREAD))
        assertTrue(archiveImageFallbackCandidates("https://nijiurachan.net/b/aimoge/src/1.jpg").isEmpty())
    }
}
