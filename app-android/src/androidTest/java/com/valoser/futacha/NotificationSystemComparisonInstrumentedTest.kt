@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
package com.valoser.futacha

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.notification.AppNotifications
import com.valoser.futacha.shared.notification.NotificationPost
import com.valoser.futacha.shared.notification.NotificationSeen
import com.valoser.futacha.shared.service.SaveNotificationAsked
import com.valoser.futacha.shared.service.collectSaveProgressNotifications
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The tests' notification system (FakeNotificationSystem) against Android's own: what the fake makes is what Android
 * does. A post's mark is read back from what the system shows; a burst of updates is taken without any error and its
 * last one may not be shown (Android drops an update of an app that updates too fast); and the save notification's
 * collector, run against the real system while the app lock changes quickly, ends with no title shown.
 */
@RunWith(AndroidJUnit4::class)
class NotificationSystemComparisonInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notifications = AppNotifications.of(context)
    private val id = 9_301

    @Before fun grant() {
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "comparison", NotificationManager.IMPORTANCE_LOW))
        manager.cancelAll()
    }

    @After fun clear() = manager.cancelAll()

    private fun note(text: String): Notification = Notification.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(text)
        .setOnlyAlertOnce(true)
        .build()

    /** [seen] once it stops changing, or the last answer after [millis]. */
    private fun seenWithin(post: NotificationPost.Accepted, want: NotificationSeen, millis: Long = 5_000): NotificationSeen {
        val deadline = SystemClock.uptimeMillis() + millis
        while (true) {
            val seen = notifications.seen(id, post)
            if (seen == want || SystemClock.uptimeMillis() > deadline) return seen
            Thread.sleep(50)
        }
    }

    @Test fun aPostsMarkIsReadBackFromWhatTheSystemShows() {
        val post = notifications.post(id, note("a"))
        assertTrue("$post", post is NotificationPost.Accepted)
        assertEquals(NotificationSeen.SHOWN, seenWithin(post as NotificationPost.Accepted, NotificationSeen.SHOWN))
        val later = notifications.post(id, note("b")) as NotificationPost.Accepted
        assertEquals(NotificationSeen.SHOWN, seenWithin(later, NotificationSeen.SHOWN))
        assertEquals("an earlier post is another", NotificationSeen.OTHER, notifications.seen(id, post))
        manager.cancel(id)
        assertEquals(NotificationSeen.GONE, seenWithin(later, NotificationSeen.GONE))
    }

    /** What FakeNotificationSystem's DROP makes: every update taken without an error, and the last not shown. */
    @Test fun aBurstOfUpdatesIsTakenWithoutAnErrorAndItsLastIsNotShown() {
        val first = notifications.post(id, note("0")) as NotificationPost.Accepted
        assertEquals(NotificationSeen.SHOWN, seenWithin(first, NotificationSeen.SHOWN))
        val posts = (1..60).map { notifications.post(id, note("$it")) }
        assertTrue("every update taken: $posts", posts.all { it is NotificationPost.Accepted })
        Thread.sleep(3_000)
        val last = posts.last() as NotificationPost.Accepted
        val shownTitle = manager.activeNotifications.single { it.id == id }.notification.extras.getCharSequence(Notification.EXTRA_TITLE)
        assertEquals("the last update is dropped (shown: $shownTitle)", NotificationSeen.OTHER, notifications.seen(id, last))
        // Once the burst is over, a post is shown again: what the collector's next try relies on.
        val after = notifications.post(id, note("after")) as NotificationPost.Accepted
        assertEquals(NotificationSeen.SHOWN, seenWithin(after, NotificationSeen.SHOWN, millis = 10_000))
    }

    /** The save notification's promise on the real system: the lock toggled quickly with progress moving ends with no title. */
    @Test fun theSaveNotificationEndsWithNoTitleUnderTheLockOnTheRealSystem() = runBlocking {
        val hidden = MutableStateFlow(false)
        val progress = MutableStateFlow<Int?>(0)
        var lastAt = 0L
        val start = notifications.post(id, note(TITLE)) as NotificationPost.Accepted
        val collector = launch {
            collectSaveProgressNotifications(
                progress = progress, hidden = hidden, start = SaveNotificationAsked(false, start),
                nowMillis = SystemClock::elapsedRealtime, lastPostedAt = { lastAt }, markPosted = { lastAt = it },
                seen = { notifications.seen(id, it) },
            ) { p, h -> notifications.post(id, note(if (h) "保存中 ${p ?: 0}%" else "$TITLE ${p ?: 0}%")) }
        }
        // Fast changes on top of the progress, as a person locking and unlocking quickly would make them; then the
        // progress stands still (a slow download), so no later progress post puts right what the system dropped.
        val mover = launch { for (step in 1..56) { delay(15); progress.value = step } }
        repeat(21) { delay(40); hidden.value = !hidden.value }
        check(hidden.value) // ends locked
        mover.join()
        // The collector's tries back off from 1 s; ten seconds is several of them.
        delay(10_000)
        val title = manager.activeNotifications.singleOrNull { it.id == id }?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)
        collector.cancel()
        assertTrue("the title is shown under the lock: $title", title != null && !title.contains(TITLE))
    }

    private companion object {
        const val CHANNEL = "comparison"
        const val TITLE = "スレの題名"
    }
}
