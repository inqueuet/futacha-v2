package com.valoser.futacha

import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Only the phone's own watch-word alerts with titles are made count-only when the app lock is set: not a notification
 * of another channel, not one made count-only already, and not the summary the system makes to group the app's
 * notifications (on the channel of what it groups): taken for an alert, a count-only alert was posted under the
 * system's id.
 */
class WatchAlertRecognitionTest {
    @Test fun everyCombination() {
        for (channel in listOf(WATCH_ALERT_CHANNEL_ID, "other", null)) for (summary in listOf(false, true))
            for (body in listOf("監視のスレ", WATCH_ALERT_COUNT_ONLY_BODY, null)) {
                val flags = if (summary) Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_AUTO_CANCEL else Notification.FLAG_AUTO_CANCEL
                val expected = channel == WATCH_ALERT_CHANNEL_ID && !summary && body != WATCH_ALERT_COUNT_ONLY_BODY
                assertEquals("channel=$channel summary=$summary body=$body", expected, isWatchAlertWithTitles(channel, flags, body))
            }
    }
}
