package com.valoser.futacha.wear.sync

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.MessageEvent
import com.valoser.futacha.shared.watch.WATCH_ALERT_KEY
import com.valoser.futacha.shared.watch.WATCH_ALERT_PATH
import com.valoser.futacha.shared.watch.WATCH_UPDATED_AT_KEY
import com.valoser.futacha.shared.watch.WatchAlert
import com.valoser.futacha.shared.watch.WatchAlertMatch
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Phase 14 stage 1, design 3-5: the watch's 8 KiB cap on an alert message, through the listener service. A message of
 * exactly 8 KiB is shown; one byte more is dropped without a notice. The phone fits what it sends under the same cap
 * (app-android Watch269PhoneSideTest).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchAlertSizeLimitRobolectricTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val json = Json { ignoreUnknownKeys = true }
    private val notifications = shadowOf(context.getSystemService(NotificationManager::class.java))

    @Before
    fun allowNotifications() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun message(data: ByteArray) = object : MessageEvent {
        override fun getRequestId() = 1
        override fun getPath() = WATCH_ALERT_PATH
        override fun getData() = data
        override fun getSourceNodeId() = "phone"
    }

    private fun payload(titleLength: Int): ByteArray = DataMap().apply {
        val alert = WatchAlert(9L, listOf(WatchAlertMatch("1", "may-b", "may/b", "https://may.2chan.net/b/", "a".repeat(titleLength), 3)))
        putString(WATCH_ALERT_KEY, json.encodeToString(WatchAlert.serializer(), alert))
        putLong(WATCH_UPDATED_AT_KEY, 9L)
    }.toByteArray()

    /** The payload of exactly [size] bytes (the title is ASCII, so each extra letter adds one byte at this length). */
    private fun payloadOfSize(size: Int): ByteArray {
        val length = (0..size).first { payload(it).size >= size }
        return payload(length).also { assertEquals(size, it.size) }
    }

    private fun deliver(data: ByteArray): Int {
        val service = Robolectric.setupService(WatchDataLayerListenerService::class.java)
        service.onMessageReceived(message(data))
        kotlinx.coroutines.runBlocking { com.valoser.futacha.wear.live.WatchAlertNotifier.awaitAlerts() }
        return notifications.allNotifications.size
    }

    @Test
    fun anAlertOfExactlyEightKiBIsShown() {
        assertEquals(1, deliver(payloadOfSize(8 * 1024)))
    }

    @Test
    fun anAlertOneByteOverIsDropped() {
        assertEquals(0, deliver(payloadOfSize(8 * 1024 + 1)))
    }
}
