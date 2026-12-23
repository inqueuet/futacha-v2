package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import com.valoser.futacha.shared.repo.SITE_BOARD_PAUSE_MILLIS
import com.valoser.futacha.shared.repo.SiteRefreshPause

class SiteRefreshPausePersistenceTest {
    @Test fun concurrentPersistsCannotReplaceANewerPauseWithAnOlderSnapshot() = runTest {
        val files = InMemoryFileSystem()
        val firstWriting = CompletableDeferred<Unit>()
        val allowFirstWrite = CompletableDeferred<Unit>()
        var writes = 0
        val slow = object : FileSystem by files {
            override suspend fun writeString(path: String, content: String): Result<Unit> {
                if (++writes == 1) { firstWriting.complete(Unit); allowFirstWrite.await() }
                return files.writeString(path, content)
            }
        }
        try {
            SiteRefreshPause.reset()
            SiteRefreshPause.nowMillis = { 1L }
            SiteRefreshPause.recordSiteError(500, null)
            val first = async { SiteRefreshPause.persist(slow) }
            firstWriting.await()
            SiteRefreshPause.recordSiteError(429, null)
            val second = async { SiteRefreshPause.persist(slow) }
            // Let the newer caller attempt its write while the old one is blocked.
            testScheduler.runCurrent()
            allowFirstWrite.complete(Unit)
            first.await(); second.await()
            val expected = SiteRefreshPause.snapshot()
            SiteRefreshPause.reset()
            SiteRefreshPause.nowMillis = { 1L }
            SiteRefreshPause.load(files)
            assertEquals(expected, SiteRefreshPause.snapshot())
        } finally { SiteRefreshPause.reset() }
    }

    /** Fails its [failAt]th look at a file (its presence or its text), as a disk busy for a moment. */
    private class BusyFor(private val inner: InMemoryFileSystem, private val failAt: Int, private val cancel: Boolean) : FileSystem by inner {
        var looks = 0
        var hit = 0
        private fun look() {
            if (++looks != failAt) return
            hit++
            if (cancel) throw kotlinx.coroutines.CancellationException("left")
        }
        override suspend fun exists(path: String): Boolean {
            look()
            if (looks == failAt) throw java.io.IOException("busy")
            return inner.exists(path)
        }
        override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> {
            look()
            return if (looks == failAt) Result.failure(java.io.IOException("busy")) else inner.readByteStream(path, block)
        }
    }

    /**
     * A read that failed for a moment was marked as done: the pause the site had asked for was not kept to in this
     * process, and the next persist wrote its absence over the file.
     */
    @Test fun aReadThatFailedIsDoneAgainAndNothingIsWrittenOverWhatItDidNotSee() = runTest {
        try {
            val stored = InMemoryFileSystem()
            SiteRefreshPause.reset()
            SiteRefreshPause.nowMillis = { 1L }
            SiteRefreshPause.recordSiteError(429, null)
            SiteRefreshPause.persist(stored)
            val asked = SiteRefreshPause.snapshot()
            var hits = 0
            for (step in 1..2) for (cancel in listOf(false, true)) for (persistFirst in listOf(false, true)) {
                SiteRefreshPause.reset()
                SiteRefreshPause.nowMillis = { 1L }
                val busy = BusyFor(stored, step, cancel)
                val first = runCatching { if (persistFirst) SiteRefreshPause.persist(busy) else SiteRefreshPause.load(busy) }
                assertEquals(1, busy.hit, "step $step")
                assertEquals(cancel, first.isFailure)
                SiteRefreshPause.load(busy)
                assertEquals(asked, SiteRefreshPause.snapshot(), "step $step cancel=$cancel persistFirst=$persistFirst")
                SiteRefreshPause.persist(busy)
                SiteRefreshPause.reset()
                SiteRefreshPause.nowMillis = { 1L }
                SiteRefreshPause.load(stored)
                assertEquals(asked, SiteRefreshPause.snapshot(), "the file: step $step cancel=$cancel persistFirst=$persistFirst")
                hits += busy.hit
            }
            assertEquals(8, hits)
        } finally { SiteRefreshPause.reset() }
    }

    @Test fun persistingRemovesExpiredBoardsFromMemoryToo() = runTest {
        try {
            SiteRefreshPause.reset()
            var now = 1L
            SiteRefreshPause.nowMillis = { now }
            SiteRefreshPause.recordBoardGone("board")
            now += SITE_BOARD_PAUSE_MILLIS + 1
            SiteRefreshPause.persist(InMemoryFileSystem())
            assertTrue(SiteRefreshPause.snapshot().boards.isEmpty())
        } finally { SiteRefreshPause.reset() }
    }
}
