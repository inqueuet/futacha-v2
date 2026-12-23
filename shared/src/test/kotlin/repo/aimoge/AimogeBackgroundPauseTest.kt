package com.valoser.futacha.shared.repo.aimoge

import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repo.SITE_REFRESH_PAUSE_PATH
import com.valoser.futacha.shared.repo.SiteRefreshPause
import com.valoser.futacha.shared.repo.withBackgroundSiteReads
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * While あいもげ asked to wait, no read of a background run goes out, whichever check makes it: only the history check
 * knew the pause, so the shared patrol, the watch words and the probes asked during it and each refusal renewed it.
 * Every read × the pause kept by an earlier process, met before in this one, met part way in this run.
 */
class AimogeBackgroundPauseTest {
    private val board = "https://nijiurachan.net/b/img/"
    private val thread = "0197a1f0-1111-7abc-8def-000000000001"
    private val fs = InMemoryFileSystem()
    private var sent = 0
    private var status = 429

    private val repository = AimogeBoardRepository(
        FakeHttp(HttpStack.OkHttp) { sent++; respond("{}", status, mapOf("Content-Type" to "application/json")) }.http,
        pausedNow = SiteRefreshPause::sitePausedNow,
        onReadError = SiteRefreshPause::recordError,
        boardPause = SiteRefreshPause,
    )

    /** Every read of the repository that asks the site; a new one has to be named here (SiteReadsArchitectureTest). */
    private val reads: Map<String, suspend () -> Unit> = mapOf(
        "getCatalog" to { val _ = repository.getCatalog(board, CatalogMode.New) },
        "getCatalogPage" to { val _ = repository.getCatalogPage(board, CatalogMode.Many) },
        "getCatalogPageWithSettings" to { val _ = repository.getCatalogPageWithSettings(board, CatalogMode.Many, com.valoser.futacha.shared.model.CatalogFetchSettings()) },
        "getThread" to { val _ = repository.getThread(board, thread) },
        "getThreadContent" to { val _ = repository.getThreadContent(board, thread) },
        "getThreadByUrl" to { val _ = repository.getThreadByUrl("https://nijiurachan.net/b/img/thread/$thread") },
        "getThreadSummaries" to { val _ = repository.getThreadSummaries(board, listOf(thread)) },
        "probeThread" to { val _ = repository.probeThread("https://nijiurachan.net/b/img/thread/$thread") },
        "getArchivedThreadContent" to { val _ = repository.getArchivedThreadContent(board, thread) },
        "boards" to { val _ = repository.boards() },
    )

    @BeforeTest fun begin() = SiteRefreshPause.reset()
    @AfterTest fun end() = SiteRefreshPause.reset()

    private suspend fun attempt(read: suspend () -> Unit) { val _ = runCatching { read() } }

    @Test fun noBackgroundReadGoesOutWhileTheSiteWaits() = runBlocking {
        for ((name, read) in reads) {
            SiteRefreshPause.reset()
            // Met by an earlier process: the file is all that knows it.
            withBackgroundSiteReads(fs) { SiteRefreshPause.recordSiteError(429, null) }
            assertTrue(fs.exists(SITE_REFRESH_PAUSE_PATH), "kept for the next process")
            SiteRefreshPause.reset()
            sent = 0
            withBackgroundSiteReads(fs) { attempt(read) }
            assertEquals(0, sent, "$name, the pause of an earlier process")
            // A read a person asks for goes out all the same.
            attempt(read)
            assertEquals(1, sent, "$name, by hand")

            // Met part way: the first read is refused, and nothing follows it.
            SiteRefreshPause.reset()
            fs.delete(SITE_REFRESH_PAUSE_PATH).getOrThrow()
            sent = 0
            withBackgroundSiteReads(fs) { attempt(read); reads.values.forEach { attempt(it) } }
            assertEquals(1, sent, "$name, met in this run")
            assertTrue(fs.exists(SITE_REFRESH_PAUSE_PATH), "$name: the pause this run met is kept")
        }
    }

    @Test fun aBoardThatIsGoneIsAskedOnceADay() = runBlocking {
        status = 404
        for (name in listOf("getCatalog", "getCatalogPage", "getThreadSummaries", "probeThread")) {
            SiteRefreshPause.reset()
            fs.delete(SITE_REFRESH_PAUSE_PATH).getOrThrow()
            sent = 0
            withBackgroundSiteReads(fs) { attempt(reads.getValue(name)) }
            assertEquals(1, sent, name)
            SiteRefreshPause.reset()
            withBackgroundSiteReads(fs) { attempt(reads.getValue(name)) }
            assertEquals(1, sent, "$name again")
        }
    }
}
