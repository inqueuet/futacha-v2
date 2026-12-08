package com.valoser.futacha.wear

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.valoser.futacha.shared.watch.WATCH_PHONE_CAPABILITY
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.live.ReadAloudLiveUpdateNotifier
import com.valoser.futacha.wear.sync.OnWatchCommandNotSent
import com.valoser.futacha.wear.sync.LatestOnly
import com.valoser.futacha.wear.sync.WatchCommandNotSent
import com.valoser.futacha.wear.sync.ReconnectSnapshotRequestPolicy
import com.valoser.futacha.wear.sync.WatchClockOffsetStore
import com.valoser.futacha.wear.sync.WATCH_PEER_CAPABILITY_GRACE_MILLIS
import com.valoser.futacha.wear.sync.WatchPeerState
import com.valoser.futacha.wear.sync.WatchPhoneCommands
import com.valoser.futacha.wear.sync.WatchPhoneModeStore
import com.valoser.futacha.wear.sync.WatchSnapshotStore
import com.valoser.futacha.wear.sync.blocksCommands
import com.valoser.futacha.wear.sync.PhoneProtocolVersion
import com.valoser.futacha.wear.sync.resolveWatchPeerState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val WATCH_NOW_TICK_MILLIS = 30_000L
/** How long a "要求しました" or "未接続" message stays on screen. */
internal const val WATCH_STATUS_MESSAGE_MILLIS = 5_000L
internal const val WATCH_NOT_CONNECTED_NOTICE = "未接続: スマホに送信できません"
internal const val WATCH_COMMAND_TOO_LARGE_NOTICE = "内容が大きすぎてスマホに送信できません"

/** `adb shell setprop log.tag.FutachaWearPoll DEBUG` shows each reachability change. */
private const val POLL_LOG_TAG = "FutachaWearPoll"

/** What the phone link looks like from the watch; the parts that feed [resolveWatchPeerState]. */
internal data class WearPeerUi(
    val hasConnectedNode: Boolean = false,
    val hasV2PhoneNode: Boolean = false,
    val peerChecked: Boolean = false,
    val missingCapabilitySince: Long? = null,
    val nowElapsed: Long = 0L,
    val notificationsBlocked: Boolean = false,
    /** Kinds turned off on their own while the app's notifications are allowed (audit 86). */
    val blockedNotificationChannels: Set<WatchNotificationChannel> = emptySet()
)

/**
 * The watch app's state (Phase 9, 9-2): it outlives configuration changes, unlike the `remember`s
 * it replaces. The phone is watched only while the screen is shown, through [watchPhoneWhileVisible].
 */
@HiltViewModel
class WearViewModel internal constructor(
    application: Application,
    private val commands: WatchPhoneCommands,
    private val elapsedRealtime: () -> Long,
    loadOnStart: Boolean,
    private val rereadPhoneProtocolVersion: (() -> Unit)? = null
) : AndroidViewModel(application) {

    /** Hilt's constructor (audit D03): the phone commands come from [com.valoser.futacha.wear.di.WearModule]. */
    @Inject
    constructor(application: Application, commands: WatchPhoneCommands) : this(
        application = application,
        commands = commands,
        elapsedRealtime = SystemClock::elapsedRealtime,
        loadOnStart = true
    )

    private val appContext = application.applicationContext
    private val reconnectPolicy = ReconnectSnapshotRequestPolicy()

    /** The [WearPeerUi.missingCapabilitySince] the snapshot DataItem was last re-read for (audit 3). */
    private var versionRereadForMissingSince: Long? = null

    val snapshot: StateFlow<WatchSnapshot?> = WatchSnapshotStore.observe()
    val isPhoneUnsupported: StateFlow<Boolean> = WatchPhoneModeStore.observeUnsupported()
    val phoneProtocolVersion: StateFlow<PhoneProtocolVersion?> = WatchPhoneModeStore.observePhoneProtocolVersion()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _peer = MutableStateFlow(WearPeerUi(nowElapsed = elapsedRealtime()))
    internal val peer: StateFlow<WearPeerUi> = _peer.asStateFlow()

    /**
     * The phone's time as far as the watch can tell: the watch clock can be minutes off. It starts from the watch
     * clock and takes the learned offset once that is read off the main thread (audit 19: the first frame waited
     * for the clock preferences to load).
     */
    private val _nowMillis = MutableStateFlow(System.currentTimeMillis())
    val nowMillis: StateFlow<Long> = _nowMillis.asStateFlow()

    private suspend fun phoneNowOffMain(): Long =
        withContext(Dispatchers.IO) { WatchClockOffsetStore.phoneNowMillis(appContext) }

    init {
        viewModelScope.launch { _nowMillis.value = phoneNowOffMain() }
        viewModelScope.launch {
            WatchPhoneModeStore.observeDroppedCommands().collect { count ->
                if (WatchPhoneModeStore.takeUnshownDroppedCommand(count)) showStatus(WATCH_COMMAND_DROPPED_NOTICE)
            }
        }
        if (loadOnStart) {
            viewModelScope.launch {
                WatchSnapshotStore.loadPersisted(appContext)
                WatchSnapshotStore.loadDataLayerSnapshotAsync(appContext)
            }
            commands.requestSnapshot()
            reconnectPolicy.recordRequest(elapsedRealtime())
        }
    }

    internal fun peerState(peer: WearPeerUi, protocolVersion: PhoneProtocolVersion?): WatchPeerState = resolveWatchPeerState(
        hasConnectedNode = peer.hasConnectedNode,
        hasV2PhoneNode = peer.hasV2PhoneNode,
        phoneProtocolVersion = protocolVersion?.version,
        missingCapabilitySinceElapsedMillis = peer.missingCapabilitySince,
        nowElapsedMillis = peer.nowElapsed,
        phoneProtocolVersionReceivedElapsedMillis = protocolVersion?.receivedElapsedMillis
    )

    internal fun onConnectedNodes(hasConnectedNode: Boolean, v2Reachable: Boolean) {
        val now = elapsedRealtime()
        _peer.update {
            it.copy(
                hasConnectedNode = hasConnectedNode,
                missingCapabilitySince = if (hasConnectedNode && !v2Reachable) it.missingCapabilitySince ?: now else null,
                nowElapsed = now
            )
        }
        rereadPhoneVersionAfterGrace()
    }

    /**
     * The phone version read at start-up was recorded before the capability was found missing, so it
     * never counts as fresh (audit 3). Once the capability has been missing for the grace period, the
     * snapshot DataItem is read again: a phone just updated to v2 has by then written a v2 snapshot or
     * shown its capability, so a version 1 read now is the phone's current build.
     */
    internal fun rereadPhoneVersionAfterGrace() {
        val peer = _peer.value
        val since = peer.missingCapabilitySince ?: return
        if (since == versionRereadForMissingSince) return
        if (elapsedRealtime() - since < WATCH_PEER_CAPABILITY_GRACE_MILLIS) return
        versionRereadForMissingSince = since
        (rereadPhoneProtocolVersion ?: { WatchSnapshotStore.loadDataLayerSnapshotAsync(appContext) })()
    }

    /** Null until the first check: "接続確認中". */
    internal fun isPhoneReachable(peer: WearPeerUi): Boolean? =
        if (peer.peerChecked) peer.hasConnectedNode || peer.hasV2PhoneNode else null

    private var clearStatusJob: Job? = null

    /** Shows [message] for [WATCH_STATUS_MESSAGE_MILLIS]; it used to stay until the next one. */
    internal fun showStatus(message: String?) {
        clearStatusJob?.cancel()
        _statusMessage.value = message
        if (message != null) {
            clearStatusJob = viewModelScope.launch {
                delay(WATCH_STATUS_MESSAGE_MILLIS)
                _statusMessage.value = null
            }
        }
    }

    /**
     * Watches the v2 phone capability through a listener (Phase 9, 9-1) and ticks the clocks; call it
     * from `repeatOnLifecycle(STARTED)` so it runs only while the app is on screen.
     */
    suspend fun watchPhoneWhileVisible() {
        // Each reachability notice starts its own connected-nodes query; only the latest one's answer is applied
        // (audit 84: a slow older answer reset "missing since" with the reachability it had kept).
        val reachabilityNotices = LatestOnly()
        fun onPhoneNodes(v2Nodes: Set<Node>) {
            val notice = reachabilityNotices.begin()
            val reachable = v2Nodes.isNotEmpty()
            _peer.update { it.copy(hasV2PhoneNode = reachable, peerChecked = true) }
            if (Log.isLoggable(POLL_LOG_TAG, Log.DEBUG)) Log.d(POLL_LOG_TAG, "v2 phone reachable=$reachable")
            if (reconnectPolicy.onReachability(reachable, elapsedRealtime())) commands.requestSnapshot()
            // The phone can no longer be controlled from here.
            if (!reachable) ReadAloudLiveUpdateNotifier.cancel(appContext)
            Wearable.getNodeClient(appContext).connectedNodes
                .addOnSuccessListener { nodes ->
                    if (reachabilityNotices.isCurrent(notice)) onConnectedNodes(nodes.isNotEmpty(), reachable)
                }
                .addOnFailureListener {
                    if (reachabilityNotices.isCurrent(notice)) _peer.update { it.copy(hasConnectedNode = false) }
                }
        }
        val capabilityClient = Wearable.getCapabilityClient(appContext)
        val listener = CapabilityClient.OnCapabilityChangedListener { info ->
            onPhoneNodes(info.nodes.filter { it.isNearby }.ifEmpty { info.nodes }.toSet())
        }
        // Whether the listener is registered (null until known) and the first lookup failed; when either failed the
        // tick registers again, a few times at most (audit 85: with both failing once, no reachability notice came
        // while the screen stayed on).
        var listenerRegistered: Boolean? = null
        var firstLookupFailed = false
        var resubscribeAttempts = 0
        fun subscribe() {
            capabilityClient.addListener(listener, WATCH_PHONE_CAPABILITY)
                .addOnSuccessListener { listenerRegistered = true }
                .addOnFailureListener { listenerRegistered = false }
            // The first lookup's answer is older than any notice the listener delivered meanwhile.
            val beforeFirstLookup = reachabilityNotices.current()
            firstLookupFailed = false
            capabilityClient.getCapability(WATCH_PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener { info -> if (reachabilityNotices.isCurrent(beforeFirstLookup)) onPhoneNodes(info.nodes) }
                .addOnFailureListener {
                    firstLookupFailed = true
                    if (!reachabilityNotices.isCurrent(beforeFirstLookup)) return@addOnFailureListener
                    _peer.update { it.copy(hasV2PhoneNode = false, peerChecked = true) }
                    reconnectPolicy.onReachability(false, elapsedRealtime())
                }
        }
        subscribe()
        try {
            while (true) {
                // Without the permission the watch-word alerts and the read-aloud Live Update
                // never appear; the request is made only once, so say so on screen.
                val notificationManager = NotificationManagerCompat.from(appContext)
                val blocked = !notificationManager.areNotificationsEnabled()
                val blockedChannels = if (blocked) emptySet() else WatchNotificationChannel.entries.filterTo(mutableSetOf()) {
                    notificationManager.getNotificationChannelCompat(it.id)?.importance == NotificationManagerCompat.IMPORTANCE_NONE
                }
                // Lets the grace period before the "update the phone app" notice run out.
                _peer.update {
                    it.copy(notificationsBlocked = blocked, blockedNotificationChannels = blockedChannels, nowElapsed = elapsedRealtime())
                }
                rereadPhoneVersionAfterGrace()
                if (shouldResubscribeToPhoneCapability(listenerRegistered, firstLookupFailed, resubscribeAttempts)) {
                    resubscribeAttempts++
                    capabilityClient.removeListener(listener, WATCH_PHONE_CAPABILITY)
                    subscribe()
                }
                // A reconnection within a minute of the last request is fetched once that minute is over (audit 83).
                if (reconnectPolicy.takeDueDeferredRequest(elapsedRealtime())) commands.requestSnapshot()
                _nowMillis.value = phoneNowOffMain()
                delay(WATCH_NOW_TICK_MILLIS)
            }
        } finally {
            capabilityClient.removeListener(listener, WATCH_PHONE_CAPABILITY)
        }
    }

    // Open and read-aloud commands are not queued while disconnected; a
    // command delivered on reconnection could start reading hours later.
    private val onNotSent: OnWatchCommandNotSent = { reason ->
        showStatus(if (reason == WatchCommandNotSent.TooLarge) WATCH_COMMAND_TOO_LARGE_NOTICE else WATCH_NOT_CONNECTED_NOTICE)
    }

    // A phone that cannot read this watch's requests is not sent any (decision C).
    private inline fun sendUnlessPhoneOutdated(message: String, send: () -> Unit) {
        if (peerState(_peer.value, phoneProtocolVersion.value).blocksCommands()) {
            showStatus(null)
            return
        }
        showStatus(message)
        send()
    }

    fun refresh() = sendUnlessPhoneOutdated("スマホで更新を要求しました") { commands.requestRefresh(onNotSent) }

    fun requestSync() = sendUnlessPhoneOutdated("同期を要求しました") {
        commands.requestSnapshot(onNotSent)
        reconnectPolicy.recordRequest(elapsedRealtime())
    }

    fun openBoardOnPhone(board: WatchBoard) = sendUnlessPhoneOutdated("スマホで板を開きます") {
        commands.openBoardOnPhone(board.id, board.url, onNotSent)
    }

    fun openThreadOnPhone(thread: WatchThreadSummary) = sendUnlessPhoneOutdated("スマホでスレを開きます") {
        commands.openThreadOnPhone(thread.boardId, thread.boardUrl, thread.threadId, onNotSent)
    }

    fun startReadAloud(thread: WatchThreadSummary) = sendUnlessPhoneOutdated("読み上げ開始を要求しました") {
        commands.startReadAloudOnPhone(thread, onNotSent)
    }

    fun pauseReadAloud(thread: WatchThreadSummary) = sendUnlessPhoneOutdated("一時停止を要求しました") {
        commands.pauseReadAloudOnPhone(thread, onNotSent)
    }

    fun stopReadAloud(thread: WatchThreadSummary) = sendUnlessPhoneOutdated("停止を要求しました") {
        commands.stopReadAloudOnPhone(thread, onNotSent)
    }

    fun nextReadAloud(thread: WatchThreadSummary) = sendUnlessPhoneOutdated("次へ移動を要求しました") {
        commands.nextReadAloudOnPhone(thread, onNotSent)
    }

    fun previousReadAloud(thread: WatchThreadSummary) = sendUnlessPhoneOutdated("前へ移動を要求しました") {
        commands.previousReadAloudOnPhone(thread, onNotSent)
    }

    fun markThreadRead(thread: WatchThreadSummary) {
        viewModelScope.launch { WatchSnapshotStore.markThreadRead(appContext, thread.boardUrl, thread.threadId) }
    }
}

internal const val WATCH_CAPABILITY_RESUBSCRIBE_MAX_ATTEMPTS = 3

/** Whether the tick registers for the phone capability again: only after a failure, and a few times at most. */
internal fun shouldResubscribeToPhoneCapability(listenerRegistered: Boolean?, firstLookupFailed: Boolean, attempts: Int): Boolean =
    attempts < WATCH_CAPABILITY_RESUBSCRIBE_MAX_ATTEMPTS && (listenerRegistered == false || firstLookupFailed)
