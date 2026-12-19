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

    /** The worker takes the id before it sends the watch its alert: a run that ends without one sent nothing anywhere. */
    @Test fun theWorkerTakesTheIdBeforeTheWatchSend() {
        val worker = java.io.File("src/main/java/com/valoser/futacha/HistoryRefreshWorker.kt").readText()
        val id = worker.indexOf("notifier.newNotificationId().getOrElse { return@deliverNewWatchAlertMatches WatchAlertPosting.NotPosted }")
        val send = worker.indexOf("watchSyncManager.sendWatchAlert(newMatches)")
        assertTrue("id at $id, send at $send", id in 0 until send)
    }
}
