package com.valoser.futacha.wear.live

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.wear.ongoing.OngoingActivity
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.R
import com.valoser.futacha.wear.sync.WatchClockOffsetStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadAloudOngoingActivityRobolectricTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun theReadAloudNotificationCarriesAnOngoingActivity() {
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        offMain { ReadAloudLiveUpdateNotifier.update(context, snapshot(WatchClockOffsetStore.phoneNowMillis(context))) }

        val manager = context.getSystemService(NotificationManager::class.java)
        val posted = shadowOf(manager).allNotifications
        assertEquals(1, posted.size)
        assertEquals(R.drawable.ic_read_aloud, posted.single().smallIcon.resId)
        val ongoing = OngoingActivity.recoverOngoingActivity(context)
        assertNotNull(ongoing)
        assertEquals(R.drawable.ic_read_aloud, ongoing!!.staticIcon.resId)
        assertNotNull(ongoing.touchIntent)
        // Gemini 12-07 r2 Low: a locked watch shows the state and progress, not the thread's title.
        val notification = posted.single()
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, notification.visibility)
        val public = assertNotNull(notification.publicVersion).let { notification.publicVersion!! }
        assertEquals("読み上げ中 3/9", public.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString())
        assertNull(public.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
        assertEquals("スレ", notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString())

        offMain { ReadAloudLiveUpdateNotifier.update(context, null) }
        assertEquals(0, shadowOf(manager).allNotifications.size)
        assertNull(OngoingActivity.recoverOngoingActivity(context))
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
