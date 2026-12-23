package com.valoser.futacha

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import com.valoser.futacha.shared.watch.WatchAlertIds
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A delivery of watch-word matches says what it came to: notifications the person turned off are Blocked (recorded, not
 * tried again at every run), a post that failed otherwise is NotPosted (tried again). Every setting is tried.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchAlertPostingTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val manager = shadowOf(context.getSystemService(NotificationManager::class.java))

    @Test fun eachSettingGivesItsOutcome() {
        for (permitted in listOf(true, false)) for (enabled in listOf(true, false)) {
            if (permitted) shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            else shadowOf(context as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            manager.setNotificationsEnabled(enabled)
            val notifier = WatchAlertNotifier(context, ids = WatchAlertIds(read = { 0 }, keep = { true }), detailsHidden = { false })
            val blocked = !permitted || !enabled
            assertEquals("permitted=$permitted enabled=$enabled", WatchAlertPosting.Posted, notifier.postingOf(true))
            assertEquals(
                "permitted=$permitted enabled=$enabled",
                if (blocked) WatchAlertPosting.Blocked else WatchAlertPosting.NotPosted,
                notifier.postingOf(false),
            )
        }
    }

    /**
     * The switch turned off, or the mode changed, at each stage before the post (before it all, while the id is kept, while
     * the switch is read): nothing is posted, and only a switch turned off counts the matches as told.
     */
    @Test fun aSwitchTurnedOffRightBeforeThePostPostsNothing() = kotlinx.coroutines.runBlocking {
        for (stage in listOf("nothing", "off at the id", "mode at the start", "mode at the id", "mode at the switch", "switch not read")) {
            var wanted = true
            var current = stage != "mode at the start"
            var posts = 0
            val ids = WatchAlertIds(read = { 0 }, keep = {
                if (stage == "off at the id") wanted = false
                if (stage == "mode at the id") current = false
                true
            })
            val notifier = WatchAlertNotifier(context, ids = ids, detailsHidden = { false })
            val answer = runCatching {
                notifier.postWhileWanted({ current }, {
                    if (stage == "mode at the switch") current = false
                    if (stage == "switch not read") throw java.io.IOException("not read")
                    wanted
                }) { posts++; true }
            }
            val expected = when (stage) {
                "nothing" -> WatchAlertPosting.Posted
                "off at the id" -> WatchAlertPosting.Unwanted
                "switch not read" -> null
                else -> WatchAlertPosting.NotPosted
            }
            assertEquals(stage, expected, answer.getOrNull())
            assertEquals(stage, if (stage == "nothing") 1 else 0, posts)
        }
    }
}
