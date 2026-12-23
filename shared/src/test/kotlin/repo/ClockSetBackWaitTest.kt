package com.valoser.futacha.shared.repo

import com.valoser.futacha.shared.network.aimoge.aimogeWaitSeconds
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A wait noted while the device's clock was ahead ends when the clock is put right, also across a restart. */
class ClockSetBackWaitTest {
    private val board = "https://aimg.example/ai2/"
    private val right = 1_800_000_000_000L
    private val month = 30L * 24 * 60 * 60 * 1000

    @BeforeTest fun before() = SiteRefreshPause.reset()
    @AfterTest fun after() = SiteRefreshPause.reset()

    @Test fun aPauseHoldsForItsLengthAndEnds() {
        SiteRefreshPause.nowMillis = { right }
        SiteRefreshPause.recordSiteError(429, null)
        SiteRefreshPause.recordBoardGone(board)
        assertTrue(SiteRefreshPause.sitePausedNow() && SiteRefreshPause.boardPausedNow(board))
        SiteRefreshPause.nowMillis = { right + SITE_PAUSE_429_MILLIS }
        assertFalse(SiteRefreshPause.sitePausedNow())
        SiteRefreshPause.nowMillis = { right + SITE_BOARD_PAUSE_MILLIS }
        assertFalse(SiteRefreshPause.boardPausedNow(board))
    }

    @Test fun aLongWaitTheServerAskedForIsKept() {
        SiteRefreshPause.nowMillis = { right }
        SiteRefreshPause.recordSiteError(503, retryAfterSeconds = 3 * 60 * 60)
        assertTrue(SiteRefreshPause.sitePausedNow())
        SiteRefreshPause.nowMillis = { right + 3 * 60 * 60_000L - 1 }
        assertTrue(SiteRefreshPause.sitePausedNow())
    }

    @Test fun aPauseOfAClockThatWasAheadIsOver() = runBlocking {
        for (restarted in listOf(false, true)) {
            SiteRefreshPause.reset()
            val files = InMemoryFileSystem()
            SiteRefreshPause.nowMillis = { right + month }
            SiteRefreshPause.recordSiteError(429, null)
            SiteRefreshPause.recordBoardGone(board)
            SiteRefreshPause.persist(files)
            if (restarted) { SiteRefreshPause.reset(); SiteRefreshPause.nowMillis = { right }; SiteRefreshPause.load(files) }
            SiteRefreshPause.nowMillis = { right }
            assertFalse(SiteRefreshPause.sitePausedNow(), "restarted: $restarted")
            assertFalse(SiteRefreshPause.boardPausedNow(board), "restarted: $restarted")
            // The next error counts from the right clock.
            SiteRefreshPause.recordSiteError(429, null)
            assertTrue(SiteRefreshPause.sitePausedNow())
            SiteRefreshPause.nowMillis = { right + SITE_PAUSE_MAX_MILLIS }
            assertFalse(SiteRefreshPause.sitePausedNow())
        }
    }

    @Test fun aBoardsWaitIsNeverLongerThanItsRule() {
        assertEquals(0, aimogeWaitSeconds(null, 30, right))
        assertEquals(30, aimogeWaitSeconds(right, 30, right))
        assertEquals(1, aimogeWaitSeconds(right, 30, right + 29_001))
        assertEquals(0, aimogeWaitSeconds(right, 30, right + 30_000))
        assertEquals(0, aimogeWaitSeconds(right, 30, right - 3_600_000), "the clock was set back an hour")
    }
}
