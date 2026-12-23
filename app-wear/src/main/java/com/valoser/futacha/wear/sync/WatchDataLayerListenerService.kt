package com.valoser.futacha.wear.sync

import com.valoser.futacha.wear.WearLog
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.valoser.futacha.shared.watch.WATCH_ALERT_KEY
import com.valoser.futacha.shared.watch.WATCH_ALERT_PATH
import com.valoser.futacha.shared.watch.WATCH_ALERT_ID_MAX_BYTES
import com.valoser.futacha.shared.watch.WATCH_ALERT_SHOWN_PATH
import com.valoser.futacha.shared.watch.decodeWatchTitlesHiddenPayload
import com.valoser.futacha.shared.watch.WATCH_TITLES_HIDDEN_PATH
import com.valoser.futacha.shared.watch.WATCH_PHONE_STATUS_PATH
import com.valoser.futacha.shared.watch.WATCH_PROTOCOL_VERSION_KEY
import com.valoser.futacha.shared.watch.WATCH_READ_ALOUD_STATUS_KEY
import com.valoser.futacha.shared.watch.WATCH_READ_ALOUD_STATUS_PATH
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_ACK_KEY
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_ACK_PATH
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_KEY
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_PATH
import com.valoser.futacha.shared.watch.WATCH_UPDATED_AT_KEY
import com.valoser.futacha.shared.watch.WatchAlert
import com.valoser.futacha.shared.watch.WatchPhoneStatus
import com.valoser.futacha.wear.live.WatchAlertNotifier
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

class WatchDataLayerListenerService : WearableListenerService() {
    private val json = Json { ignoreUnknownKeys = true }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        dataEvents.forEach { event ->
            if (event.type != DataEvent.TYPE_CHANGED) return@forEach
            val item = event.dataItem
            when (item.uri.path) {
                WATCH_SNAPSHOT_PATH -> {
                    val rawDataSize = item.data?.size ?: 0
                    if (rawDataSize <= 0 || rawDataSize > WATCH_SNAPSHOT_PAYLOAD_MAX_BYTES) {
                        return@forEach
                    }
                    val dataMap = runCatching { DataMapItem.fromDataItem(item).dataMap }
                        .getOrNull()
                        ?: return@forEach
                    val encoded = dataMap.getString(WATCH_SNAPSHOT_KEY) ?: return@forEach
                    val ackId = dataMap
                        .getString(WATCH_SNAPSHOT_ACK_KEY)
                        ?.takeIf { it.encodeToByteArray().size <= WATCH_SNAPSHOT_ACK_PAYLOAD_MAX_BYTES }
                    decodeAndSaveSnapshot(encoded, ackId, readPhoneProtocolVersion(dataMap), item.uri.host)
                }
                WATCH_READ_ALOUD_STATUS_PATH -> {
                    val rawDataSize = item.data?.size ?: 0
                    if (rawDataSize <= 0 || rawDataSize > WATCH_READ_ALOUD_STATUS_PAYLOAD_MAX_BYTES) {
                        return@forEach
                    }
                    val encoded = runCatching { DataMapItem.fromDataItem(item).dataMap }
                        .getOrNull()
                        ?: return@forEach
                    val status = encoded
                        .getString(WATCH_READ_ALOUD_STATUS_KEY)
                        ?: return@forEach
                    decodeAndSaveReadAloudStatusUpdate(status)
                }
            }
        }
    }

    /** The snapshot and read-aloud status come only as DataItems (Phase 9, 9-1). */
    override fun onMessageReceived(messageEvent: MessageEvent) {
        when (messageEvent.path) {
            WATCH_PHONE_STATUS_PATH -> {
                if (messageEvent.data.isEmpty() || messageEvent.data.size > WATCH_PHONE_STATUS_PAYLOAD_MAX_BYTES) return
                decodeAndApplyPhoneStatus(messageEvent.data.decodeToString())
            }
            WATCH_TITLES_HIDDEN_PATH -> {
                // Either form: the decimal one (an older phone, or one that does not know this watch reads the ordered one).
                val word = decodeWatchTitlesHiddenPayload(messageEvent.data) ?: return
                // Waited for on this binder thread, as the snapshot is: the process may be frozen or ended once this
                // returns, with the titles still shown.
                waitFor(
                    WatchAlertNotifier.hideShownTitles(applicationContext, word.phoneMillis),
                    WatchSnapshotStore.hideTitlesUpTo(applicationContext, word),
                )
            }
            WATCH_ALERT_PATH -> {
                if (messageEvent.data.isEmpty() || messageEvent.data.size > WATCH_ALERT_PAYLOAD_MAX_BYTES) return
                val dataMap = runCatching { DataMap.fromByteArray(messageEvent.data) }.getOrNull()
                val encoded = dataMap
                    ?.getString(WATCH_ALERT_KEY)
                    ?: messageEvent.data.decodeToString()
                decodeAndNotifyWatchAlert(encoded, messageEvent.sourceNodeId)
            }
        }
    }

    private fun decodeAndSaveSnapshot(encoded: String, ackId: String?, version: Int, sourceNodeId: String?) {
        if (encoded.isBlank() || encoded.encodeToByteArray().size > WATCH_SNAPSHOT_PAYLOAD_MAX_BYTES) {
            return
        }
        // onDataChanged runs on a binder thread, not the main one: waiting here keeps the service (and so the process)
        // alive until the snapshot is written and its ACK handed to Play services (Gemini 12-07 whole-code audit).
        // The phone's version is recorded only with a snapshot the store took (takeSnapshotItem).
        val appContext = applicationContext
        val saved = runBlocking {
            withTimeoutOrNull(LISTENER_WORK_TIMEOUT_MILLIS) {
                takeSnapshotItem(
                    version = version,
                    sourceNodeId = sourceNodeId,
                    save = { WatchSnapshotStore.saveEncoded(appContext, encoded) },
                    connectedNodes = {
                        runSuspendCatchingPreservingCancellation {
                            awaitDataLayerRead(Wearable.getNodeClient(appContext).connectedNodes).mapTo(mutableSetOf()) { it.id }
                        }.getOrNull()
                    },
                    record = WatchPhoneModeStore::recordReadBackPhoneProtocolVersion,
                )
            }
        }
        if (saved == true) ackId?.let { sendSnapshotAck(it) }
    }

    private fun decodeAndSaveReadAloudStatusUpdate(encoded: String) {
        if (
            encoded.isBlank() ||
            encoded.encodeToByteArray().size > WATCH_READ_ALOUD_STATUS_PAYLOAD_MAX_BYTES
        ) {
            return
        }
        runBlocking {
            withTimeoutOrNull(LISTENER_WORK_TIMEOUT_MILLIS) { WatchSnapshotStore.saveReadAloudStatusUpdateEncoded(applicationContext, encoded) }
        }
    }

    /** The phone answers a snapshot request with its clock and whether it can serve the watch. */
    private fun decodeAndApplyPhoneStatus(encoded: String) {
        val status = runCatching {
            json.decodeFromString(WatchPhoneStatus.serializer(), encoded)
        }.onFailure {
            WearLog.failure(TAG, "Decoding the phone status", it)
        }.getOrNull() ?: return
        WatchPhoneModeStore.phoneStatus(status.isSupported, status.phoneNowMillis, status.watchSentAtMillis)
        if (status.droppedCommand) WatchPhoneModeStore.recordDroppedCommand()
        if (status.watchSentAtMillis > 0L) {
            WatchClockOffsetStore.recordSample(
                context = applicationContext,
                watchSentAtMillis = status.watchSentAtMillis,
                phoneNowMillis = status.phoneNowMillis
            )
        }
    }

    private fun decodeAndNotifyWatchAlert(encoded: String, phoneNodeId: String) {
        if (encoded.isBlank() || encoded.encodeToByteArray().size > WATCH_ALERT_PAYLOAD_MAX_BYTES) {
            return
        }
        runCatching {
            json.decodeFromString(WatchAlert.serializer(), encoded)
        }.onSuccess { alert ->
            // The phone keeps its own alert off this watch only once this one says it shows its own.
            val appContext = applicationContext
            val replyShown: (suspend () -> Unit)? = alert.alertId?.takeIf { it.encodeToByteArray().size <= WATCH_ALERT_ID_MAX_BYTES }
                ?.let { id -> { tellThePhoneItShows(appContext, phoneNodeId, id) } }
            // Waited for (the post, the look for it shown and the reply), as the snapshot is.
            waitFor(WatchAlertNotifier.notify(applicationContext, alert, replyShown))
        }.onFailure {
            WearLog.failure(TAG, "Decoding a watch alert", it)
        }
    }

    /**
     * A failed reply leaves the phone to bridge its own alert (the watch may then show two). Waits until Play services
     * took it, no longer than [SNAPSHOT_ACK_WAIT_MILLIS]: the send was handed off and the service could return (and the
     * process end) before Play had it.
     */
    private suspend fun tellThePhoneItShows(appContext: android.content.Context, phoneNodeId: String, alertId: String) {
        val handed = handOverAck(
            SNAPSHOT_ACK_WAIT_MILLIS,
            put = { Wearable.getMessageClient(appContext).sendMessage(phoneNodeId, WATCH_ALERT_SHOWN_PATH, alertId.encodeToByteArray()) },
            failed = { WearLog.failure(TAG, "Telling the phone the alert shows", it) },
        )
        if (handed == AckHandOver.Late) WearLog.w(TAG, "The alert-shown reply was not taken within $SNAPSHOT_ACK_WAIT_MILLIS ms")
    }

    /**
     * Waits on this binder thread, no longer than [LISTENER_WORK_TIMEOUT_MILLIS], for [work] a callback started: the
     * system may freeze or end the process once the callback returns. Work still running then goes on, unwaited.
     */
    private fun waitFor(vararg work: Job) {
        runBlocking { withTimeoutOrNull(LISTENER_WORK_TIMEOUT_MILLIS) { work.toList().joinAll() } }
    }

    private fun sendSnapshotAck(ackId: String) {
        // Urgent: a non-urgent item may wait up to 30 minutes for the next
        // sync, leaving the phone waiting for the receipt (C-10).
        val request = PutDataMapRequest.create(WATCH_SNAPSHOT_ACK_PATH).apply {
            dataMap.putString(WATCH_SNAPSHOT_ACK_KEY, ackId)
            dataMap.putLong(WATCH_UPDATED_AT_KEY, System.currentTimeMillis())
        }.asPutDataRequest().setUrgent()
        // Waits (on this binder thread, as the save did) until Play services took the ACK, so the process is not ended
        // before; no longer than SNAPSHOT_ACK_WAIT_MILLIS. A put that failed, threw at once, was cancelled by Play or is
        // late is only logged: the phone sends the snapshot again when no ACK comes, and the next item is still handled.
        val appContext = applicationContext
        val handed = runBlocking {
            handOverAck(
                SNAPSHOT_ACK_WAIT_MILLIS,
                put = { Wearable.getDataClient(appContext).putDataItem(request) },
                failed = { WearLog.failure(TAG, "Sending the watch snapshot ack", it) },
            )
        }
        if (handed == AckHandOver.Late) WearLog.w(TAG, "The watch snapshot ack was not taken within $SNAPSHOT_ACK_WAIT_MILLIS ms")
    }

    private companion object {
        private const val TAG = "WatchDataLayerListener"
        private const val WATCH_SNAPSHOT_PAYLOAD_MAX_BYTES = 128 * 1024
        private const val WATCH_SNAPSHOT_ACK_PAYLOAD_MAX_BYTES = 128
        private const val WATCH_READ_ALOUD_STATUS_PAYLOAD_MAX_BYTES = 4 * 1024
        private const val WATCH_ALERT_PAYLOAD_MAX_BYTES = 8 * 1024
        private const val WATCH_PHONE_STATUS_PAYLOAD_MAX_BYTES = 1024
        private const val LISTENER_WORK_TIMEOUT_MILLIS = 15_000L
        private const val SNAPSHOT_ACK_WAIT_MILLIS = 5_000L
    }
}

/** An older phone writes no protocol version: that is version 1. */
internal fun readPhoneProtocolVersion(dataMap: DataMap): Int =
    dataMap.getLong(WATCH_PROTOCOL_VERSION_KEY, 1L).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
