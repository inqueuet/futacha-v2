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
}
