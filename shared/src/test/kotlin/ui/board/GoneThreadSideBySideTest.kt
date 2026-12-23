package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.ThreadLoadRunnerCallbacks
import com.valoser.futacha.shared.ui.board.thread.buildThreadLoadRunnerConfig
import com.valoser.futacha.shared.ui.board.thread.performThreadLoadWithOfflineFallback
import com.valoser.futacha.shared.ui.board.thread.ArchiveFallbackOutcome
import com.valoser.futacha.shared.ui.board.thread.ARCHIVE_FALLBACK_TIMEOUT_MS
import com.valoser.futacha.shared.ui.board.thread.OFFLINE_FALLBACK_TIMEOUT_MS
import org.junit.Rule

/**
 * v1 review R-2a: a fallen thread (404/410) opens from its local copy even when the archive is slow and the
 * copy is large. The local read starts at once, next to the archive, and is no longer cut at 5 s; an archive
 * that answers in time still wins (it may hold more replies).
 */
class GoneThreadSideBySideTest {
    @get:Rule val never = NeverCalled()

    private fun page(replies: Int) = ThreadPage(
        threadId = "123", boardTitle = "board", expiresAtLabel = null, deletedNotice = null,
        posts = (0..replies).map { Post(id = "$it", author = null, subject = null, timestamp = "", messageHtml = "r$it", imageUrl = null, thumbnailUrl = null) }
    )

    private fun config() = buildThreadLoadRunnerConfig(
        threadId = "123",
        effectiveBoardUrl = "https://may.2chan.net/b/futaba.php",
        threadUrlOverride = null,
        allowOfflineFallback = true,
        archiveFallbackTimeoutMillis = ARCHIVE_FALLBACK_TIMEOUT_MS,
        offlineFallbackTimeoutMillis = OFFLINE_FALLBACK_TIMEOUT_MS
    )

    private fun callbacks(
        archive: suspend () -> ArchiveFallbackOutcome,
        local: suspend () -> ThreadPage?
    ) = ThreadLoadRunnerCallbacks(
        loadRemoteByUrl = { never("unexpected") },
        loadRemoteByBoard = { _, _ -> throw NetworkException("gone", statusCode = 404) },
        loadArchiveFallback = archive,
        loadOfflineFallback = local
    )

    @Test
    fun aLargeLocalCopyThatTakesLongerThanTheOldLimitsStillOpens() = runTest {
        // The archive never answers in time, and reading the 1000-reply copy takes 12 s (old: 8 s, then a 5 s cut).
        val result = performThreadLoadWithOfflineFallback(config(), callbacks(
            archive = { awaitCancellation() },
            local = { delay(12_000); page(1000) }
        ))
        assertTrue(result.usedOffline)
        assertTrue(result.remoteGone)
        assertEquals(1001, result.page.posts.size)
        // Read side by side: done when the local read is, not after the archive's 8 s plus it.
        assertEquals(12_000L, currentTime)
    }

    @Test
    fun aLocalCopyReadDuringTheArchiveWaitOpensWhenTheArchiveTimesOut() = runTest {
        val result = performThreadLoadWithOfflineFallback(config(), callbacks(
            archive = { awaitCancellation() },
            local = { delay(6_000); page(300) }
        ))
        assertTrue(result.usedOffline)
        assertEquals(301, result.page.posts.size)
        assertEquals(ARCHIVE_FALLBACK_TIMEOUT_MS, currentTime)
    }

    @Test
    fun anArchiveThatAnswersInTimeStillWinsAndTheLocalReadStops() = runTest {
        var localCancelled = false
        val result = performThreadLoadWithOfflineFallback(config(), callbacks(
            archive = { delay(2_000); ArchiveFallbackOutcome.Success(page(3), "https://may.inqueuet.com/b/res/123.htm") },
            local = {
                try { delay(30_000); page(500) } catch (c: kotlinx.coroutines.CancellationException) { localCancelled = true; throw c }
            }
        ))
        assertTrue(result.fromArchive)
        assertFalse(result.usedOffline)
        assertEquals(2_000L, currentTime)
        assertTrue(localCancelled)
    }

    @Test
    fun aLocalReadThatFailsCountsAsNoCopy() = runTest {
        val error = assertFailsWith<NetworkException> {
            performThreadLoadWithOfflineFallback(config(), callbacks(
                archive = { ArchiveFallbackOutcome.NoMatch },
                local = { throw IllegalStateException("broken copy") }
            ))
        }
        assertEquals(404, error.statusCode)
    }

    @Test
    fun withoutALocalCopyTheArchiveIsUsed() = runTest {
        val result = performThreadLoadWithOfflineFallback(config(), callbacks(
            archive = { delay(2_000); ArchiveFallbackOutcome.Success(page(3), "https://may.inqueuet.com/b/res/123.htm") },
            local = { null }
        ))
        assertTrue(result.fromArchive)
        assertFalse(result.usedOffline)
        assertEquals("https://may.inqueuet.com/b/res/123.htm", result.nextThreadUrlOverride)
        assertEquals(2_000L, currentTime)
    }

    @Test
    fun withNeitherTheGoneErrorIsShown() = runTest {
        val error = assertFailsWith<NetworkException> {
            performThreadLoadWithOfflineFallback(config(), callbacks(
                archive = { ArchiveFallbackOutcome.NotFound },
                local = { null }
            ))
        }
        assertEquals(404, error.statusCode)
    }
}
