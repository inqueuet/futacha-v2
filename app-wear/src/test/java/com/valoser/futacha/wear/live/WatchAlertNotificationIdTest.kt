package com.valoser.futacha.wear.live

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.watch.WATCH_ALERT_NOTIFICATION_ID_PREFS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchAlertNotificationIdTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun reset() {
        context.getSharedPreferences(WATCH_ALERT_NOTIFICATION_ID_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun twoAlertsInTheSameSecondGetTwoIds() {
        val first = WatchAlertNotifier.nextNotificationId(context, 5_000L)
        val second = WatchAlertNotifier.nextNotificationId(context, 5_000L)
        assertNotEquals(first, second)
    }

    // Audit 72: the counter lived only in the process, so the first id after a restart in the same second was one
    // already on screen. It is kept in the app's preferences now.
    @Test fun theNextIdAfterARestartInTheSameSecondIsNew() {
        val first = WatchAlertNotifier.nextNotificationId(context, 5_000L)
        val second = WatchAlertNotifier.nextNotificationId(context, 5_000L)
        // Only what the preferences hold survives a restart; a new reader sees it.
        val kept = context.getSharedPreferences(WATCH_ALERT_NOTIFICATION_ID_PREFS, Context.MODE_PRIVATE).all.values.single()
        assertEquals(second, kept)
        assertEquals(second + 1, WatchAlertNotifier.nextNotificationId(context, 5_500L))
        assertNotEquals(first, second)
    }
}
