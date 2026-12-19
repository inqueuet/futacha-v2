package com.valoser.futacha.wear.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.MessageEvent
import com.valoser.futacha.shared.watch.WATCH_ALERT_KEY
import com.valoser.futacha.shared.watch.WATCH_ALERT_PATH
import com.valoser.futacha.shared.watch.WATCH_PHONE_STATUS_PATH
import com.valoser.futacha.wear.WearLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * A message from the phone that does not decode leaves nothing of itself in the log, in any output: the message, the
 * throwable and its stack (a kotlinx.serialization error quotes the JSON it read, and an alert holds board names, URLs
 * and thread titles). Each message is cut at several places so the parser fails at different points.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchDecodeLogCanaryRobolectricTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun clearLog() = ShadowLog.clear()

    private fun message(path: String, data: ByteArray) = object : MessageEvent {
        override fun getRequestId() = 1
        override fun getPath() = path
        override fun getData() = data
        override fun getSourceNodeId() = "phone"
    }

    private val alert = """{"detectedAtMillis":9,"matches":[{"threadId":"1","boardId":"may-b","boardName":"AUDIT_CANARY",""" +
        """"boardUrl":"https://may.2chan.net/b/AUDIT_CANARY","title":"AUDIT_CANARY","replyCount":3}]}"""
    private val status = """{"isSupported":true,"phoneNowMillis":"AUDIT_CANARY","watchSentAtMillis":1}"""

    private fun cuts(text: String): List<String> = listOf(text.length / 3, text.indexOf("AUDIT_CANARY") + 20, text.length - 2)
        .map { text.substring(0, it) }

    private fun everyLogText(): String = ShadowLog.getLogs().joinToString("\n") { item ->
        "${item.tag} ${item.msg} ${item.throwable?.let { android.util.Log.getStackTraceString(it) + it.message } ?: ""}"
    }

    @Test fun aWatchAlertThatDoesNotDecodeLeavesNothingOfItselfInTheLog() {
        var delivered = 0
        val service = Robolectric.setupService(WatchDataLayerListenerService::class.java)
        cuts(alert).forEach { cut ->
            service.onMessageReceived(message(WATCH_ALERT_PATH, DataMap().apply { putString(WATCH_ALERT_KEY, cut) }.toByteArray()))
            service.onMessageReceived(message(WATCH_ALERT_PATH, cut.encodeToByteArray()))
            delivered += 2
        }
        val logged = everyLogText()
        assertEquals("each failed decode is logged once: $logged", delivered, ShadowLog.getLogs().count { "watch alert" in it.msg })
        assertTrue("the input reached the log:\n$logged", "AUDIT_CANARY" !in logged)
    }

    @Test fun aPhoneStatusThatDoesNotDecodeLeavesNothingOfItselfInTheLog() {
        val service = Robolectric.setupService(WatchDataLayerListenerService::class.java)
        (cuts(status) + status).forEach { service.onMessageReceived(message(WATCH_PHONE_STATUS_PATH, it.encodeToByteArray())) }
        val logged = everyLogText()
        assertEquals("each failed decode is logged once: $logged", 4, ShadowLog.getLogs().count { "phone status" in it.msg })
        assertTrue("the input reached the log:\n$logged", "AUDIT_CANARY" !in logged)
    }

    @Test fun aFailureIsItsOperationAndItsKindOnly() {
        val failure = IllegalStateException("AUDIT_CANARY", RuntimeException("AUDIT_CANARY cause"))
        assertEquals("Decoding failed (IllegalStateException)", WearLog.failureText("Decoding", failure))
        WearLog.failure("T", "Decoding", failure)
        assertTrue("AUDIT_CANARY" !in everyLogText())
        assertTrue(ShadowLog.getLogs().all { it.throwable == null })
    }
}
