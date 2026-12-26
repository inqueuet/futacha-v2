package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.board.thread.buildThreadRefreshFailureMessage
import com.valoser.futacha.shared.ui.board.thread.buildThreadInitialLoadErrorMessage
import com.valoser.futacha.shared.network.statusCodeOrNull
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.testing.NeverCalled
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
        // The archives do not answer, and reading the 1000-reply copy takes 12 s (old: 8 s, then a 5 s cut).
        val result = performThreadLoadWithOfflineFallback(config(), callbacks(
            archive = { delay(10_000); ArchiveFallbackOutcome.Unreached },
            local = { delay(12_000); page(1000) }
        ))
        assertTrue(result.usedOffline)
        assertTrue(result.remoteGone)
        assertEquals(1001, result.page.posts.size)
        // Read side by side: done when the local read is, not after the archives' wait plus it.
        assertEquals(12_000L, currentTime)
    }

    @Test
    fun aLocalCopyReadDuringTheArchiveWaitOpensWhenTheArchivesDoNotAnswer() = runTest {
        val result = performThreadLoadWithOfflineFallback(config(), callbacks(
            archive = { delay(8_000); ArchiveFallbackOutcome.Unreached },
            local = { delay(6_000); page(300) }
        ))
        assertTrue(result.usedOffline)
        assertEquals(301, result.page.posts.size)
        assertEquals(8_000L, currentTime)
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

    /** An archive that takes longer than any limit there was (a slow phone parsing 1000 replies) is waited for. */
    @Test
    fun anArchiveStillAtWorkIsNotCutOff() = runTest {
        val result = performThreadLoadWithOfflineFallback(config(), callbacks(
            archive = { delay(40_000); ArchiveFallbackOutcome.Success(page(1000), null) },
            local = { null }
        ))
        assertTrue(result.fromArchive)
        assertEquals(1001, result.page.posts.size)
    }

    /** Archives that did not answer are told as such, never as the board's 404 alone; the thread is still known as gone. */
    @Test
    fun archivesThatDoNotAnswerAreToldInsteadOfA404() = runTest {
        suspend fun failure(outcome: ArchiveFallbackOutcome, offline: Boolean) = assertFailsWith<Exception> {
            performThreadLoadWithOfflineFallback(config().copy(allowOfflineFallback = offline), callbacks(archive = { outcome }, local = { null }))
        }
        for (offline in listOf(true, false)) {
            val silent = failure(ArchiveFallbackOutcome.Unreached, offline)
            assertEquals(404, silent.statusCodeOrNull())
            for (text in listOf(buildThreadInitialLoadErrorMessage(silent, 404), buildThreadRefreshFailureMessage(silent, 404))) {
                assertTrue("過去ログから応答がありません" in text, text)
                assertFalse("404" in text, text)
            }
            assertTrue("404" in buildThreadInitialLoadErrorMessage(failure(ArchiveFallbackOutcome.NotFound, offline), 404))
        }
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
