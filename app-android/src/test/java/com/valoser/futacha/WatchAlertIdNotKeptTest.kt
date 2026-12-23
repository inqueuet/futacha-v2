package com.valoser.futacha

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
import com.valoser.futacha.shared.watch.WatchAlertIdNotKept
import com.valoser.futacha.shared.watch.WatchAlertIds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * An alert's id is kept on disk before it is used: when it could not be kept, nothing is posted and the run answers
 * "not delivered", so the matches stay new for the next run (a process made again in the same second would read the
 * earlier id and issue this one again over the alert on screen).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchAlertIdNotKeptTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val shown = shadowOf(context.getSystemService(NotificationManager::class.java))
    private val match = CatalogWatchAlertMatch("1", "b", "may/b", "https://may.2chan.net/b/", "スレ", "", 1, 0L)

    private fun notifier(keeps: Boolean): WatchAlertNotifier {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        var stored = 0
        val ids = WatchAlertIds(read = { stored }, keep = { id -> keeps.also { if (it) stored = id } })
        return WatchAlertNotifier(context, ids = ids, detailsHidden = { false })
    }

    @Test fun anIdThatCouldNotBeKeptPostsNothing() = runBlocking {
        val notifier = notifier(keeps = false)
        assertTrue(notifier.newNotificationId().exceptionOrNull() is WatchAlertIdNotKept)
        assertFalse(notifier.notifyMatches(listOf(match)))
        assertEquals(0, shown.allNotifications.size)
    }

    @Test fun anIdKeptPostsTheAlert() = runBlocking {
        assertTrue(notifier(keeps = true).notifyMatches(listOf(match)))
        assertEquals(1, shown.allNotifications.size)
    }

    @Test fun anIdThatCouldNotBeKeptRunsNoPost() = runBlocking {
        var posts = 0
        assertEquals(WatchAlertPosting.NotPosted, notifier(keeps = false).postWhileWanted({ true }, { true }) { posts++; true })
        assertEquals(0, posts)
    }

    /**
     * Every alert of the worker is posted inside postWhileWanted, which takes the id and looks at the switch first: a run
     * that ends without an id, or whose switch was turned off, sent nothing anywhere (the watch's send included).
     */
    @Test fun theWorkerPostsOnlyWhileTheAlertsAreWanted() {
        val worker = java.io.File("src/main/java/com/valoser/futacha/HistoryRefreshWorker.kt").readText()
        val posts = Regex("""\.notifyMatches\(|notifyAlongsideWatchSend\(|sendWatchAlert\(""").findAll(worker).toList()
        assertEquals("the patrol's post, the watch's send and the post beside it", 3, posts.size)
        for (post in posts) {
            val inside = worker.lastIndexOf("notifier.postWhileWanted(", post.range.first)
            assertTrue("${post.value} is not inside postWhileWanted", inside >= 0)
            val between = worker.substring(inside, post.range.first)
            assertTrue("${post.value} is after the end of postWhileWanted", between.count { it == '{' } > between.count { it == '}' })
        }
    }
}
