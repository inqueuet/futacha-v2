package com.valoser.futacha.wear.live

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.notification.RefusingNotificationManager
import com.valoser.futacha.shared.watch.WATCH_ALERT_NOTIFICATION_ID_PREFS
import com.valoser.futacha.shared.watch.WatchAlert
import com.valoser.futacha.shared.watch.WatchAlertMatch
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.sync.WatchClockOffsetStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The watch's two notifications refused by the system where the watch really posts them: the watch app goes on, the
 * refused alert's number is not used again, and the next reading state is posted once the system takes it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [RefusingNotificationManager::class])
class WatchNotificationsRefusedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager get() = shadowOf(context.getSystemService(NotificationManager::class.java))

    @Before fun setUp() {
        RefusingNotificationManager.reset()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context.getSharedPreferences(WATCH_ALERT_NOTIFICATION_ID_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() = RefusingNotificationManager.reset()

    private fun alert(title: String) =
        WatchAlert(9L, listOf(WatchAlertMatch("1", "may-b", "may/b", "https://may.2chan.net/b/", title, 3)))

    private fun lastIssuedId(): Int =
        context.getSharedPreferences(WATCH_ALERT_NOTIFICATION_ID_PREFS, Context.MODE_PRIVATE).all.values.single() as Int

    @Test fun aRefusedAlertLeavesTheWatchRunningAndItsNumberUnused() {
        RefusingNotificationManager.refusing = true
        WatchAlertNotifier.notify(context, alert("一つ目"))
        runBlocking { WatchAlertNotifier.awaitAlerts() }
        assertTrue("the system refused the alert", RefusingNotificationManager.refused > 0)
        assertEquals(0, manager.allNotifications.size)
        val refusedId = lastIssuedId()

        RefusingNotificationManager.refusing = false
        WatchAlertNotifier.notify(context, alert("二つ目"))
        runBlocking { WatchAlertNotifier.awaitAlerts() }
        val posted = manager.activeNotifications.single()
        assertTrue("a new number, not the refused one's", posted.id != refusedId)
    }

    /** The phone is told the watch shows its alert only when the system shows it: never for a refused one. */
    @Test fun thePhoneIsToldOnlyOfAnAlertTheSystemShows() {
        var told = 0
        RefusingNotificationManager.refusing = true
        WatchAlertNotifier.notify(context, alert("一つ目")) { told++ }
        runBlocking { WatchAlertNotifier.awaitAlerts() }
        assertEquals("refused: not told", 0, told)

        RefusingNotificationManager.refusing = false
        WatchAlertNotifier.notify(context, alert("二つ目")) { told++ }
        runBlocking { WatchAlertNotifier.awaitAlerts() }
        assertEquals("shown: told once", 1, told)
    }

    @Test fun aRefusedReadingStateIsPostedByTheNextSnapshot() {
        RefusingNotificationManager.refusing = true
        offMain { ReadAloudLiveUpdateNotifier.update(context, snapshot(WatchClockOffsetStore.phoneNowMillis(context))) }
        assertTrue("the system refused the reading state", RefusingNotificationManager.refused > 0)
        assertEquals(0, manager.allNotifications.size)

        RefusingNotificationManager.refusing = false
        offMain { ReadAloudLiveUpdateNotifier.update(context, snapshot(WatchClockOffsetStore.phoneNowMillis(context))) }
        assertEquals(1, manager.allNotifications.size)
        offMain { ReadAloudLiveUpdateNotifier.update(context, null) }
    }

    private fun snapshot(now: Long) = WatchSnapshot(
        generatedAtMillis = now,
        boards = emptyList(),
        threads = listOf(
            WatchThreadSummary(
                threadId = "1", boardId = "b", boardName = "板", boardUrl = "https://example.invalid/b/",
                title = "スレ", thumbnailUrl = null, replyCount = 1, previousReplyCount = null,
                newReplyCount = 0, lastVisitedEpochMillis = 0L, isWatchWordMatch = false,
                previewPosts = emptyList(),
                readAloudStatus = WatchReadAloudStatus(
                    boardId = "b", boardUrl = "https://example.invalid/b/", threadId = "1",
                    state = WatchReadAloudPlaybackState.Speaking, postId = null,
                    currentIndex = 2, totalPosts = 9, updatedAtMillis = now
                )
            )
        ),
        watchWords = emptyList(),
        unreadTotal = 0,
        watchMatchTotal = 0
    )

    /** As the app calls it: from the store's queue, off the main thread (WatchPreferences refuses the main thread). */
    private fun offMain(block: () -> Unit) = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { block() }
}
