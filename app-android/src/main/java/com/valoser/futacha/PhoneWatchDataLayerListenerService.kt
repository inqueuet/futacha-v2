package com.valoser.futacha

import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.watch.WATCH_PROTOCOL_VERSION
import com.valoser.futacha.shared.watch.WATCH_COMMAND_PATH
import com.valoser.futacha.shared.watch.WATCH_ALERT_ID_MAX_BYTES
import com.valoser.futacha.shared.watch.WATCH_ALERT_SHOWN_PATH
import com.valoser.futacha.shared.watch.WATCH_PHONE_STATUS_PATH
import com.valoser.futacha.shared.watch.WATCH_REQUEST_SNAPSHOT_PATH
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_ACK_KEY
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_ACK_PATH
import com.valoser.futacha.shared.watch.WATCH_WATCH_CAPABILITY
import com.valoser.futacha.shared.watch.decodeWatchClockRequestPayload
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

// Hilt hands in the profile store and NetworkServices (10-11); a Data Layer cold start reaches here
// after FutachaApplication.onCreate, so these are the objects it already started.
@dagger.hilt.android.AndroidEntryPoint
class PhoneWatchDataLayerListenerService : WearableListenerService() {
    @javax.inject.Inject
    internal lateinit var experienceProfileStoreProvider: dagger.Lazy<com.valoser.futacha.compat.AndroidExperienceProfileStore>
    @javax.inject.Inject
    internal lateinit var networkServicesProvider: dagger.Lazy<com.valoser.futacha.di.NetworkServices>

    /**
     * A watch with the v2 app became reachable, or the last one went away (audit 20, D02). Away, the collectors stop:
     * a history change no longer loads previews, encodes and writes an urgent DataItem for nobody. Back, they start
     * again and send the current snapshot at once, and the v2 watch asks for one on reconnection too. Phase 5 kept
     * them running because the phone could not see the watch go and an older watch never asked again; since Phase 9
     * both apps declare their capability and only the v2 watch is served.
     */
    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        when (phoneWatchCapabilityAction(capabilityInfo.name, capabilityInfo.nodes.isEmpty())) {
            // The event itself says a v2 watch is reachable: no second lookup that could time out (audit B4).
            // Gemini 12-07 Low: the mode first, so another mode never waits up to 5 s on the database gate.
            // The database and the sync are waited for within one limit, not one each.
            PhoneWatchCapabilityAction.Start -> {
                val deadline = watchWaitDeadline()
                if (isFutachaMode() && databaseOpenForWatch(deadline)) activeManagerOrNull(deadline)?.start(watchKnownReachable = true)
                // A watch back in reach while the app lock is set hides the titles of the alerts it shows (in the
                // background, on the sync's own scope; nothing is sent before the app read the lock).
                // In every mode: the lock is set in any of them, and a watch keeps the titles ふたちゃ sent it until told.
                if (com.valoser.futacha.shared.service.TitlesOutsideTheApp.lockKnownSet) {
                    managerInAnyModeOrNull(deadline)?.tellWatchesTitlesHiddenInBackground { com.valoser.futacha.shared.service.TitlesOutsideTheApp.lockKnownSet }
                }
            }
            PhoneWatchCapabilityAction.Stop -> activeManagerOrNull(watchWaitDeadline())?.stop()
            PhoneWatchCapabilityAction.Ignore -> Unit
        }
    }

    /** Only the snapshot receipt comes as a DataItem (Phase 9, 9-1); requests and commands are messages. */
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        if (!isFutachaMode()) return
        // DB-GATE-WATCH: as the messages below, nothing starts while the database is stopped or still opening.
        val deadline = watchWaitDeadline()
        if (!databaseOpenForWatch(deadline)) return
        val manager = activeManagerOrNull(deadline) ?: return
        manager.start()
        dataEvents.forEach { event ->
            if (event.type != DataEvent.TYPE_CHANGED) return@forEach
            when (routePhoneWatchDataItem(event.dataItem.uri.path)) {
                PhoneWatchRoute.SnapshotAck -> {
                    val rawDataSize = event.dataItem.data?.size ?: 0
                    if (rawDataSize <= 0 || rawDataSize > WATCH_SNAPSHOT_ACK_DATA_ITEM_MAX_BYTES) {
                        return@forEach
                    }
                    val dataMap = runCatching { DataMapItem.fromDataItem(event.dataItem).dataMap }
                        .getOrNull()
                        ?: return@forEach
                    val ackId = dataMap
                        .getString(WATCH_SNAPSHOT_ACK_KEY)
                        ?: return@forEach
                    manager.handleSnapshotAckPayload(ackId.encodeToByteArray())
                }
                // A request or command an older watch queued while disconnected; it would arrive late.
                PhoneWatchRoute.RequestSnapshot, PhoneWatchRoute.Command, PhoneWatchRoute.Ignore -> Unit
            }
        }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        // A watch shows the alert it was sent: no database, no sync, whatever the mode (the send waits for it).
        if (takeWatchAlertShown(messageEvent.path, messageEvent.data, messageEvent.sourceNodeId, watchAlertShownReplies)) return
        if (!isFutachaMode()) {
            if (messageEvent.path == WATCH_REQUEST_SNAPSHOT_PATH || messageEvent.path == WATCH_COMMAND_PATH) {
                replyPhoneStatus(messageEvent.sourceNodeId, watchSentAtMillis = 0L, isSupported = false)
            }
            return
        }
        val route = routePhoneWatchMessage(messageEvent.path)
        if (route != PhoneWatchRoute.Ignore &&
            declaredWatchProtocolVersion(route, messageEvent.data) < WATCH_PROTOCOL_VERSION &&
            isOutdatedWatchRequest(messageEvent.sourceNodeId, v2WatchNodeIdsOrNull())
        ) {
            // An older watch app: it cannot read this phone's protocol, so say "unsupported" instead
            // of serving it half way, and ask for the watch app to be updated (Phase 9, 9-1).
            replyPhoneStatus(messageEvent.sourceNodeId, watchSentAtMillis = 0L, isSupported = false)
            OutdatedWatchNotice.report(applicationContext, messageEvent.sourceNodeId)
            return
        }
        // A path this phone does nothing with: no waiting for the database or the sync.
        if (route == PhoneWatchRoute.Ignore) return
        // 12-S1 (design part 2, 1-4): the watch is told "not served" (the same answer as a phone not ready yet) while
        // the compatibility database is stopped or still opening. The two waits share one limit.
        val deadline = watchWaitDeadline()
        val databaseOpen = databaseOpenForWatch(deadline)
        val manager = if (databaseOpen) activeManagerOrNull(deadline) else null
        if (manager == null) {
            // The phone was not ready in time: tell the watch its command was dropped instead of leaving it at
            // "requested" (audit 06).
            if (phoneWatchMessageDroppedWithoutManager(route)) {
                replyPhoneStatus(messageEvent.sourceNodeId, watchSentAtMillis = 0L, isSupported = true, droppedCommand = true)
            }
            return
        }
        manager.start()
        when (route) {
            PhoneWatchRoute.RequestSnapshot -> {
                manager.requestSnapshot()
                // The request carries the watch clock; echo it with the phone clock so the watch
                // can learn how far its own clock is off.
                replyPhoneStatus(
                    messageEvent.sourceNodeId,
                    decodeWatchClockRequestPayload(messageEvent.data),
                    isSupported = true
                )
            }
            PhoneWatchRoute.Command -> {
                if (messageEvent.data.size <= WATCH_COMMAND_PAYLOAD_MAX_BYTES) {
                    manager.handleCommandPayload(messageEvent.data, messageEvent.sourceNodeId)
                }
            }
            PhoneWatchRoute.SnapshotAck, PhoneWatchRoute.Ignore -> Unit
        }
    }

    private fun v2WatchNodeIdsOrNull(): Set<String>? = v2WatchNodeIdsWithin(
        Wearable.getCapabilityClient(this).getCapability(WATCH_WATCH_CAPABILITY, CapabilityClient.FILTER_ALL)
    )

    private fun isFutachaMode(): Boolean {
        return experienceProfileStoreProvider.get().readActiveProfile() == ExperienceProfile.FUTACHA
    }

    private fun replyPhoneStatus(
        nodeId: String?,
        watchSentAtMillis: Long,
        isSupported: Boolean,
        droppedCommand: Boolean = false
    ) {
        if (nodeId.isNullOrBlank()) return
        val payload = buildWatchPhoneStatusPayload(
            phoneNowMillis = System.currentTimeMillis(),
            watchSentAtMillis = watchSentAtMillis,
            isSupported = isSupported,
            droppedCommand = droppedCommand
        )
        // Waited for on this binder thread (no longer than PHONE_STATUS_SEND_WAIT_MILLIS) until Play services took it: the
        // send was handed off, and the service could return (and the process end) before Play had it.
        val sent = runCatching {
            runBlocking {
                withTimeoutOrNull(PHONE_STATUS_SEND_WAIT_MILLIS) {
                    Wearable.getMessageClient(this@PhoneWatchDataLayerListenerService)
                        .sendMessage(nodeId, WATCH_PHONE_STATUS_PATH, payload)
                        .await()
                }
            }
        }
        if (sent.getOrNull() == null) {
            com.valoser.futacha.shared.util.Logger.w("PhoneWatchDataLayer", "Failed to send the phone status to the watch")
        }
    }

    /** One limit for an entry's waits (the database, then the sync), [BackgroundDatabaseGate.WATCH_WAIT_MILLIS] together. */
    private fun watchWaitDeadline() = WaitDeadline(BackgroundDatabaseGate.WATCH_WAIT_MILLIS)

    /** 12-S1 / DB-GATE-WATCH: the compatibility database is open (waits for what is left of [deadline]). */
    private fun databaseOpenForWatch(deadline: WaitDeadline): Boolean = runCatching {
        runBlocking { BackgroundDatabaseGate.isOpen(applicationContext, deadline.remainingMillis().coerceAtLeast(1L)) }
    }.getOrDefault(false)

    /** The sync, for ふたちゃ mode only (the snapshot, the requests and commands it serves). */
    private fun activeManagerOrNull(deadline: WaitDeadline): WatchSyncManager? {
        if (experienceProfileStoreProvider.get().readActiveProfile() != ExperienceProfile.FUTACHA) return null
        return managerInAnyModeOrNull(deadline)
    }

    /**
     * The sync whatever the mode, for what the watch must be told in every mode (that titles are hidden under the app
     * lock): the manager exists in every mode. `WatchPrivacyTellArchitectureTest` keeps such tells off [activeManagerOrNull].
     */
    private fun managerInAnyModeOrNull(deadline: WaitDeadline): WatchSyncManager? {
        val networkServices = networkServicesProvider.get()
        networkServices.watchSyncManager?.let { return it }
        // A watch message can cold-start the process before the Application's
        // asynchronous network setup creates the manager. Listener callbacks
        // run on a background thread and their DataEventBuffer is released
        // on return, so wait here (bounded) instead of dropping the command.
        return runCatching {
            runBlocking {
                withTimeoutOrNull(deadline.remainingMillis().coerceAtLeast(1L)) { networkServices.awaitWatchSyncManagerOrNull() }
            }
        }.getOrNull()
    }

    private companion object {
        private const val PHONE_STATUS_SEND_WAIT_MILLIS = 5_000L
        private const val WATCH_COMMAND_PAYLOAD_MAX_BYTES = 4 * 1024
        private const val WATCH_SNAPSHOT_ACK_DATA_ITEM_MAX_BYTES = 4 * 1024
    }
}

internal enum class PhoneWatchRoute { RequestSnapshot, SnapshotAck, Command, Ignore }

private fun routeWatchPath(path: String?): PhoneWatchRoute = when (path) {
    WATCH_REQUEST_SNAPSHOT_PATH -> PhoneWatchRoute.RequestSnapshot
    WATCH_SNAPSHOT_ACK_PATH -> PhoneWatchRoute.SnapshotAck
    WATCH_COMMAND_PATH -> PhoneWatchRoute.Command
    else -> PhoneWatchRoute.Ignore
}

/** What the phone does with a DataItem the watch put: only the snapshot receipt is state. */
internal fun routePhoneWatchDataItem(path: String?): PhoneWatchRoute =
    routeWatchPath(path).takeIf { it == PhoneWatchRoute.SnapshotAck } ?: PhoneWatchRoute.Ignore

/**
 * Whether [path] is a watch's reply that it shows an alert, taken into [replies] (one of a sane size; a reply nobody
 * waits for is dropped there). Handled before the mode, the database and the sync: the send waits for it.
 */
internal fun takeWatchAlertShown(path: String?, data: ByteArray, nodeId: String, replies: WatchAlertShownReplies): Boolean {
    if (path != WATCH_ALERT_SHOWN_PATH) return false
    if (data.size in 1..WATCH_ALERT_ID_MAX_BYTES) replies.received(data.decodeToString(), nodeId)
    return true
}

/** What the phone does with a message the watch sent: requests and commands only. */
internal fun routePhoneWatchMessage(path: String?): PhoneWatchRoute =
    routeWatchPath(path).takeIf { it != PhoneWatchRoute.SnapshotAck } ?: PhoneWatchRoute.Ignore

/** Whether a message that found no sync manager (phone start-up too slow) was a dropped command the watch must hear of. */
internal fun phoneWatchMessageDroppedWithoutManager(route: PhoneWatchRoute): Boolean = route == PhoneWatchRoute.Command

internal enum class PhoneWatchCapabilityAction { Start, Stop, Ignore }

/** What a capability change does to the watch sync: start for a reachable v2 watch, stop when none is left. */
internal fun phoneWatchCapabilityAction(capabilityName: String, noNodes: Boolean): PhoneWatchCapabilityAction = when {
    capabilityName != WATCH_WATCH_CAPABILITY -> PhoneWatchCapabilityAction.Ignore
    noNodes -> PhoneWatchCapabilityAction.Stop
    else -> PhoneWatchCapabilityAction.Start
}
