package com.valoser.futacha.wear

import com.valoser.futacha.wear.sync.WatchPeerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchStatusNoticeTest {
    @Test
    fun nothingToReportKeepsTheStatusMessage() {
        assertNull(buildWatchStatusNotice(null, isPhoneUnsupported = false, areNotificationsBlocked = false))
        assertEquals(
            "同期を要求しました",
            buildWatchStatusNotice("同期を要求しました", isPhoneUnsupported = false, areNotificationsBlocked = false)
        )
    }

    @Test
    fun unsupportedPhoneReplacesTheOptimisticRequestMessage() {
        assertEquals(
            PHONE_UNSUPPORTED_NOTICE,
            buildWatchStatusNotice("スマホで更新を要求しました", isPhoneUnsupported = true, areNotificationsBlocked = false)
        )
    }

    @Test
    fun blockedNotificationsAreAppended() {
        assertEquals(NOTIFICATIONS_BLOCKED_NOTICE, buildWatchStatusNotice(null, false, true))
        assertEquals(
            "同期を要求しました\n$NOTIFICATIONS_BLOCKED_NOTICE",
            buildWatchStatusNotice("同期を要求しました", false, true)
        )
        assertEquals(
            "$PHONE_UNSUPPORTED_NOTICE\n$NOTIFICATIONS_BLOCKED_NOTICE",
            buildWatchStatusNotice("x", true, true)
        )
    }

    @Test
    fun anOutdatedOrMissingPhoneAppComesFirst() {
        assertEquals(
            "$PHONE_OUTDATED_NOTICE\n$NOTIFICATIONS_BLOCKED_NOTICE",
            buildWatchStatusNotice("x", true, true, WatchPeerState.PhoneOutdated)
        )
        assertEquals(
            PHONE_MISSING_OR_OUTDATED_NOTICE,
            buildWatchStatusNotice("x", false, false, WatchPeerState.PhoneMissingOrOutdated)
        )
        assertEquals("x", buildWatchStatusNotice("x", false, false, WatchPeerState.Disconnected))
    }

    // Audit 86: with only the watch-word (or read-aloud) channel turned off and the app's notifications allowed,
    // nothing told why its notifications did not appear.
    @Test
    fun aKindTurnedOffOnItsOwnIsNamed() {
        val notice = buildWatchStatusNotice(null, isPhoneUnsupported = false, areNotificationsBlocked = false,
            blockedChannels = setOf(WatchNotificationChannel.WatchAlerts))
        org.junit.Assert.assertEquals(WatchNotificationChannel.WatchAlerts.notice, notice)
        // The whole app turned off says that alone.
        org.junit.Assert.assertEquals(NOTIFICATIONS_BLOCKED_NOTICE, buildWatchStatusNotice(null, false, true,
            blockedChannels = setOf(WatchNotificationChannel.ReadAloud)))
        // The checked ids are the notifiers' channels.
        org.junit.Assert.assertEquals(com.valoser.futacha.wear.live.WatchAlertNotifier.CHANNEL_ID, WatchNotificationChannel.WatchAlerts.id)
        org.junit.Assert.assertEquals(com.valoser.futacha.wear.live.ReadAloudLiveUpdateNotifier.CHANNEL_ID, WatchNotificationChannel.ReadAloud.id)
    }
}
