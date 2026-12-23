package com.valoser.futacha.shared.classic.aimoge

import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.shouldPreferLocalCompatSnapshot
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiThreadFetchSource
import com.valoser.futacha.shared.ui.toshiaki.loadCompatThreadWithFallback
import com.valoser.futacha.shared.ui.toshiaki.resolveCompatThreadDeadState
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule

/** AM-B3b: fallen あいもげ threads keep their posts and are treated as gone; removed posts are not brought back. */
class AimogeFallenThreadTest {
    @get:Rule val never = NeverCalled()

    private fun page(archived: Boolean) = ThreadPage(
        threadId = "t", boardTitle = null, expiresAtLabel = null, deletedNotice = null, posts = emptyList(), archived = archived
    )

    @Test
    fun aGoneThreadAsksTheSiteArchiveOnceBeforeTheOtherArchives() = runTest {
        var siteCalls = 0
        var archiveCalls = 0
        val result = loadCompatThreadWithFallback(
            sourceUrl = "https://nijiurachan.net/b/ai2/thread/u",
            cacheEnabled = false,
            cacheBaseUrl = null,
            archiveLoader = { archiveCalls++; never("not reached") },
            siteArchiveLoader = { siteCalls++; page(archived = true) },
            loader = { throw NetworkException("HTTP 404", statusCode = 404) }
        ).getOrThrow()
        assertEquals(1, siteCalls)
        assertEquals(0, archiveCalls)
        assertEquals(ToshiakiThreadFetchSource.ARCHIVE, result.source)
        assertTrue(resolveCompatThreadDeadState(false, result))
    }

    @Test
    fun aLiveAnswerThatIsArchivedIsTreatedAsGone() = runTest {
        var siteCalls = 0
        val result = loadCompatThreadWithFallback(
            sourceUrl = "https://nijiurachan.net/b/ai2/thread/u",
            cacheEnabled = false,
            cacheBaseUrl = null,
            siteArchiveLoader = { siteCalls++; null },
            loader = { page(archived = true) }
        ).getOrThrow()
        assertEquals(0, siteCalls)
        assertTrue(result.primaryThreadGone)
        assertTrue(resolveCompatThreadDeadState(false, result))
    }

    @Test
    fun aFutabaLiveAnswerStaysAlive() = runTest {
        val result = loadCompatThreadWithFallback(
            sourceUrl = "https://may.2chan.net/b/res/1.htm",
            cacheEnabled = false,
            cacheBaseUrl = null,
            loader = { page(archived = false) }
        ).getOrThrow()
        assertFalse(result.primaryThreadGone)
        assertFalse(resolveCompatThreadDeadState(true, result))
    }

    private fun snap(count: Int) = ClassicThreadSnapshot(
        tabKey = "k", revision = 0, fetchedAtEpochMillis = 0,
        posts = (1..count).map { ClassicPostSnapshot(position = it, postNo = it.toString(), timestamp = "", messageHtml = "") }
    )

    @Test
    fun aLongerDeviceCopyDoesNotBringBackRemovedPostsOnAimoge() {
        assertTrue(shouldPreferLocalCompatSnapshot(snap(3), snap(2)))
        assertFalse(shouldPreferLocalCompatSnapshot(snap(3), snap(2), serverDropsRemovedPosts = true))
        assertTrue(shouldPreferLocalCompatSnapshot(snap(3), snap(0), serverDropsRemovedPosts = true))
    }
}
