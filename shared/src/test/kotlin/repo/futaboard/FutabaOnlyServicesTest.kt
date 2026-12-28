package com.valoser.futacha.shared.repo.futaboard

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.network.HttpBoardApi
import com.valoser.futacha.shared.network.buildInqueuetArchiveThreadUrl
import com.valoser.futacha.shared.network.buildInqueuetArchiveThreadUrlFromUrl
import com.valoser.futacha.shared.network.extractArchiveSearchScope
import com.valoser.futacha.shared.network.futabaServerSearchBase
import com.valoser.futacha.shared.network.extractPastSearchScope
import com.valoser.futacha.shared.network.serverPostSearchTitle
import com.valoser.futacha.shared.repo.createRemoteBoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.NoWebViewCookies
import com.valoser.futacha.shared.ui.board.FutachaSharedBoardRepository
import com.valoser.futacha.shared.ui.board.catalog.leftThreadsBoardOf
import com.valoser.futacha.shared.ui.board.mix.MixModePolicy
import com.valoser.futacha.shared.ui.board.mix.fetchMixCatalogPageForMode
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_CACHE_AVAILABLE_KEY
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_CACHE_ENABLED_KEY
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_CACHE_STATUS_URL_KEY
import com.valoser.futacha.shared.ui.toshiaki.buildCompatArchiveThreadCandidates
import com.valoser.futacha.shared.ui.toshiaki.buildCompatForestUrl
import com.valoser.futacha.shared.ui.toshiaki.buildCompatFutapoUrl
import com.valoser.futacha.shared.ui.toshiaki.canUseCompatCacheServer
import com.valoser.futacha.shared.ui.toshiaki.effectiveCompatCacheBaseUrl
import com.valoser.futacha.shared.ui.toshiaki.registerCompatTsumanne
import com.valoser.futacha.shared.ui.toshiaki.searchCompatCatalogCacheRemote
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A service that knows only Futaba is never asked about a thread of another site. ふたボード's addresses have Futaba's very
 * shape, so every place that took "not あいもげ" for "Futaba" would have asked the archives, the cache servers and the
 * search about them, and could have shown Futaba's thread of the same number.
 */
@RunWith(RobolectricTestRunner::class)
class FutabaOnlyServicesTest {
    private class Site(val board: String, val thread: String, val threadId: String)
    private val futaba = Site("https://may.2chan.net/b/", "https://may.2chan.net/b/res/11435.htm", "11435")
    private val others = listOf(
        Site(FUTABOARD_MAY, "${FUTABOARD_MAY}res/11435.htm", "11435"),
        Site("https://nijiurachan.net/b/aimg/", "https://nijiurachan.net/b/aimg/thread/0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f", "0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f"),
    )

    /** What each service would be asked for a site; null or empty when it is not asked. */
    private val asked: Map<String, (Site) -> Any?> = mapOf(
        "the archives, for a thread" to { buildCompatArchiveThreadCandidates(it.thread).ifEmpty { null } },
        "the archive search" to { extractArchiveSearchScope(it.board) },
        "inqueuet, by address" to { buildInqueuetArchiveThreadUrlFromUrl(it.thread) },
        "inqueuet, by board and id" to { buildInqueuetArchiveThreadUrl(it.board, it.threadId) },
        "Futaba's post search" to { futabaServerSearchBase(it.board) },
        "the cache server" to { canUseCompatCacheServer(true, true, it.thread, 0).takeIf { can -> can } },
        "ふたばフォレスト" to { buildCompatForestUrl(it.thread) },
        "ふたポ" to { buildCompatFutapoUrl(it.thread) },
    )

    @Test fun noServiceIsAskedAboutAnotherSite() {
        for ((service, ask) in asked) {
            assertNotNull(ask(futaba), "$service is not asked about Futaba either: the check checks nothing")
            for (other in others) assertNull(ask(other), "$service is asked about ${other.thread}")
        }
        // ふたボード has no past log the app can read; its post search is its own (FutaboardSearchTest), never Futaba's.
        assertNull(extractPastSearchScope(FUTABOARD_MAY))
        assertEquals("ふたボードのレス検索", serverPostSearchTitle(FUTABOARD_MAY))
    }

    @Test fun theCacheSearchAndTheRegistrationSendNothing() = FutaboardUnderTest { respond("") }.use { site -> runBlocking {
        var calls = 0
        val found = searchCompatCatalogCacheRemote(site.fake.http, FUTABOARD_MAY, "テスト",
            searchArchive = { _, _ -> calls++; emptyList() }, searchLegacy = { calls++; Result.success(emptyList()) })
        assertEquals(emptyList(), found.getOrThrow())
        assertEquals(0, calls)
        assertTrue(registerCompatTsumanne(site.fake.http, others.first().thread, "t").isFailure)
        assertTrue(site.fake.requests.isEmpty())
    } }

    /** Read as the modes read it: the cache server on, a page cut short, every catalog. Only ふたボード itself is asked. */
    @Test fun everyReadOfTheModesAsksTheSiteAlone() = FutaboardUnderTest { request ->
        respond(if ("res=" in request.url) FutaboardAnswers.thread else FutaboardAnswers.catalog)
    }.use { site -> runBlocking {
        val root = Files.createTempDirectory("futaba-only").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            for ((key, value) in mapOf(TOSHIAKI_CACHE_ENABLED_KEY to "ON", TOSHIAKI_CACHE_AVAILABLE_KEY to "ON",
                TOSHIAKI_CACHE_STATUS_URL_KEY to effectiveCompatCacheBaseUrl(null))) store.savePreference(key, value)
            val routed = createRemoteBoardRepository(HttpBoardApi(site.fake.http), CookieRepository(site.storage, NoWebViewCookies))
            val shared = FutachaSharedBoardRepository(routed, store, site.fake.http, entryRefreshOffered = false)
            assertEquals(3, shared.getCatalogPage(FUTABOARD_MAY, CatalogMode.Catalog).items.size)
            assertEquals(3, shared.getCatalog(FUTABOARD_MAY, CatalogMode.New).size)
            for (policy in MixModePolicy.entries) assertEquals(3, fetchMixCatalogPageForMode(shared, store, FUTABOARD_MAY, CatalogMode.Catalog, policy).items.size)
            assertEquals(3, shared.getThreadContent(FUTABOARD_MAY, "11435").page.posts.size)
            val content = shared.getThreadContentByUrl(others.first().thread)
            val cut = content.copy(page = content.page.copy(isTruncated = true))
            assertEquals(cut, shared.supplement(others.first().thread, cut))
            assertTrue(site.fake.requests.size >= 8)
            assertEquals(setOf("board.futakuro.com"), site.fake.requests.map { it.host }.toSet())
            assertFalse(site.fake.requests.any { "cxyl" in it.header("Cookie").orEmpty() })
        } finally {
            store.close()
            val _ = root.deleteRecursively()
        }
    } }

    @Test fun noThreadOfAnotherSiteIsRecordedAsIsolated() = runBlocking {
        val root = Files.createTempDirectory("futaba-only-left").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            fun recorded(site: Site) = leftThreadsBoardOf(BoardSummary("x", "x", "", site.board, ""), store, FakeBoardRepository())
            assertNotNull(recorded(futaba))
            for (other in others) assertNull(recorded(other), other.board)
        } finally {
            store.close()
            val _ = root.deleteRecursively()
        }
    }
}
