package com.valoser.futacha.wear

import android.app.Application
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchListItem
import com.valoser.futacha.shared.watch.WatchListKind
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.live.ReadAloudLiveUpdateNotifier
import com.valoser.futacha.wear.sync.OnWatchCommandNotSent
import com.valoser.futacha.wear.sync.PendingWatchListRemoval
import com.valoser.futacha.wear.sync.PendingWatchListRemovals
import com.valoser.futacha.wear.sync.WATCH_LIST_REMOVE_ANSWER_WAIT_MILLIS
import com.valoser.futacha.wear.sync.items
import com.valoser.futacha.wear.sync.PhoneReach
import com.valoser.futacha.wear.sync.PhoneWatchRuns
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
internal const val WATCH_COMMAND_UNCONFIRMED_NOTICE = "スマホに届いたか確かめられませんでした"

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
    private val rereadPhoneProtocolVersion: (() -> Unit)? = null,
    private val phoneReach: PhoneReach = PhoneReach.of(application),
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

    // Before init: its collector of the phone's lists starts there.
    private val watchListRemovals = PendingWatchListRemovals()

    /** The deletes sent and not yet answered: their items show as being removed. */
    internal val removingFromWatchList: StateFlow<List<PendingWatchListRemoval>> = watchListRemovals.pending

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
        // Each list from the phone answers the deletes it carries answers for.
        viewModelScope.launch { snapshot.collect { watchListRemovals.answered(it?.watchList).forEach(::showStatus) } }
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
        // One run per screen start, kept in the view model: an answer of a run that ended (the screen stopped and came
        // back) changes nothing, nor does one of an earlier notice or registration of this run.
        val run = phoneWatchRuns.start()
        // Each reachability notice starts its own connected-nodes query; only the latest one's answer is applied
        // (a slow older answer reset "missing since" with the reachability it had kept).
        fun onPhoneNodes(v2Nodes: Set<Node>) {
            val notice = phoneWatchRuns.beginNotice(run) ?: return
            val reachable = v2Nodes.isNotEmpty()
            _peer.update { it.copy(hasV2PhoneNode = reachable, peerChecked = true) }
            WearLog.d(POLL_LOG_TAG, "v2 phone reachable=$reachable")
            if (reconnectPolicy.onReachability(reachable, elapsedRealtime())) commands.requestSnapshot()
            // The phone can no longer be controlled from here.
            // A refused removal is logged there; the notice's own timeout ends it, and the next snapshot tries again.
            if (!reachable) { val _ = ReadAloudLiveUpdateNotifier.cancel(appContext) }
            phoneReach.connectedNodes()
                .addOnSuccessListener { nodes ->
                    if (phoneWatchRuns.isCurrentNotice(run, notice)) onConnectedNodes(nodes.isNotEmpty(), reachable)
                }
                .addOnFailureListener {
                    if (phoneWatchRuns.isCurrentNotice(run, notice)) _peer.update { it.copy(hasConnectedNode = false) }
                }
        }
        val listener = CapabilityClient.OnCapabilityChangedListener { info ->
            onPhoneNodes(info.nodes.filter { it.isNearby }.ifEmpty { info.nodes }.toSet())
        }
        // When the registration or the first lookup failed, the tick registers again, a few times at most (with both
        // failing once, no reachability notice came while the screen stayed on). A registration whose answer has not
        // come is pending, not failed; a late answer counts only for its own registration.
        // The first lookup's answer (success or failure) is applied only when its run, registration and notice are
        // all current, decided once before anything changes.
        fun subscribe() {
            val subscription = phoneWatchRuns.subscribe(run) ?: return
            phoneReach.addListener(listener)
                .addOnSuccessListener { phoneWatchRuns.registered(subscription, works = true) }
                .addOnFailureListener { phoneWatchRuns.registered(subscription, works = false) }
            phoneReach.reachablePhones()
                .addOnSuccessListener { info -> if (phoneWatchRuns.takesFirstLookup(subscription)) onPhoneNodes(info.nodes) }
                .addOnFailureListener {
                    if (!phoneWatchRuns.firstLookupFailed(subscription)) return@addOnFailureListener
                    _peer.update { it.copy(hasV2PhoneNode = false, peerChecked = true) }
                    reconnectPolicy.onReachability(false, elapsedRealtime())
                }
        }
        // From the first registration on, the run is ended and the listener removed however this ends (a registration
        // or a lookup that throws at once included).
        try {
            subscribe()
            while (true) {
                // Without the permission the watch-word alerts and the read-aloud Live Update
                // never appear; the request is made only once, so say so on screen. The system is asked off the
                // main thread: each question is a call into another process.
                val notifications = watchNotificationStateOffMain()
                // Lets the grace period before the "update the phone app" notice run out.
                _peer.update {
                    it.copy(
                        notificationsBlocked = notifications.blocked,
                        blockedNotificationChannels = notifications.blockedChannels,
                        nowElapsed = elapsedRealtime()
                    )
                }
                rereadPhoneVersionAfterGrace()
                if (phoneWatchRuns.resubscribeDue(run)) {
                    phoneWatchRuns.resubscribing()
                    phoneReach.stopListening(listener)
                    subscribe()
                }
                // A reconnection within a minute of the last request is fetched once that minute is over.
                if (reconnectPolicy.takeDueDeferredRequest(elapsedRealtime())) commands.requestSnapshot()
                _nowMillis.value = phoneNowOffMain()
                delay(WATCH_NOW_TICK_MILLIS)
            }
        } finally {
            phoneWatchRuns.stop(run)
            // Removing a listener that was never added does nothing; a removal that throws is not this run's to report.
            val _ = runCatching { phoneReach.stopListening(listener) }
        }
    }

    private val phoneWatchRuns = PhoneWatchRuns()

    private suspend fun watchNotificationStateOffMain(): WatchNotificationState = withContext(Dispatchers.IO) {
        val notificationManager = NotificationManagerCompat.from(appContext)
        val blocked = !notificationManager.areNotificationsEnabled()
        WatchNotificationState(
            blocked = blocked,
            blockedChannels = if (blocked) emptySet() else WatchNotificationChannel.entries.filterTo(mutableSetOf()) {
                notificationManager.getNotificationChannelCompat(it.id)?.importance == NotificationManagerCompat.IMPORTANCE_NONE
            }
        )
    }

    // Open and read-aloud commands are not queued while disconnected; a
    // command delivered on reconnection could start reading hours later.
    private val onNotSent: OnWatchCommandNotSent = { reason ->
        showStatus(notSentNotice(reason))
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

    /**
     * Asks the phone to remove [item] from its [kind] list: only an item of the list the phone sent last (a phone that
     * sends none cannot read the command), and only once while it waits for the answer.
     */
    fun removeFromWatchList(kind: WatchListKind, item: WatchListItem) {
        val list = snapshot.value?.watchList ?: return
        if (list.items(kind).none { it.key == item.key } || watchListRemovals.isRemoving(kind, item.key)) return
        sendUnlessPhoneOutdated("スマホで消しています") {
            // "Not sent" can come before the id is known (at once) or after the delete is waiting (later): both end it.
            var waitingId: String? = null
            var notSent = false
            val commandId = commands.removeFromWatchList(kind, item.key, item.foundAtMillis) { reason ->
                when (reason) {
                    // It may still arrive: the delete keeps waiting for the phone's answer (or the wait's end).
                    WatchCommandNotSent.Unconfirmed -> Unit
                    WatchCommandNotSent.NotConnected, WatchCommandNotSent.TooLarge -> {
                        notSent = true
                        waitingId?.let(watchListRemovals::notSent)
                    }
                }
                onNotSent(reason)
            }
            if (!notSent) {
                waitingId = commandId
                watchListRemovals.sent(PendingWatchListRemoval(commandId, kind, item.key, elapsedRealtime()))
                viewModelScope.launch {
                    delay(WATCH_LIST_REMOVE_ANSWER_WAIT_MILLIS)
                    watchListRemovals.expire(elapsedRealtime()).forEach(::showStatus)
                }
            }
        }
    }

    fun openWatchListItemOnPhone(item: WatchListItem) = sendUnlessPhoneOutdated("スマホでスレを開きます") {
        commands.openThreadOnPhone(item.boardId, item.boardUrl, item.threadId, onNotSent)
    }

    fun markThreadRead(thread: WatchThreadSummary) {
        // The count the person saw on the list they tapped, not the store's at the time it runs.
        viewModelScope.launch { WatchSnapshotStore.markThreadRead(appContext, thread.boardUrl, thread.threadId, thread.replyCount) }
    }
}

/** What the system says of the watch's notifications, asked off the main thread. */
internal class WatchNotificationState(val blocked: Boolean, val blockedChannels: Set<WatchNotificationChannel>)

/** What the watch says when a request was not confirmed sent. */
internal fun notSentNotice(reason: WatchCommandNotSent): String = when (reason) {
    WatchCommandNotSent.NotConnected -> WATCH_NOT_CONNECTED_NOTICE
    WatchCommandNotSent.TooLarge -> WATCH_COMMAND_TOO_LARGE_NOTICE
    WatchCommandNotSent.Unconfirmed -> WATCH_COMMAND_UNCONFIRMED_NOTICE
}
