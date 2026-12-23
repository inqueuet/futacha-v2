package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.asAllowedNow
import com.valoser.futacha.wear.WearLog
import androidx.annotation.CheckResult
import kotlinx.coroutines.Job
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import android.content.Context
import android.net.Uri
import com.google.android.gms.common.api.Releasable
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchTitlesHiddenWord
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_KEY
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_PATH
import com.valoser.futacha.shared.watch.decodeWatchSnapshotTolerant
import com.valoser.futacha.shared.watch.hasValidTransportShape
import com.valoser.futacha.shared.watch.shouldAcceptWatchSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import com.valoser.futacha.shared.util.PreferencesCommit
import com.valoser.futacha.shared.util.WorkQueue
import com.valoser.futacha.shared.util.commitEdits
import com.valoser.futacha.shared.util.writeHeldValues
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.Json
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException

/**
 * [Saved]: on disk. [AlreadyCurrent]: the same snapshot was on disk already. [Rejected]: not taken (older, from the future).
 * [NotWritten]: taken but not known to be on disk (a commit failed; Android's memory may hold it while the disk does not):
 * never acknowledged, so the phone sends it again.
 */
internal enum class WatchSnapshotSaveResult { Saved, AlreadyCurrent, Rejected, NotWritten }

object WatchSnapshotStore {
    private const val PREFS_NAME = "futacha_watch_snapshot"
    private const val SNAPSHOT_JSON_KEY = "snapshot_json"
    // Read-aloud statuses saved apart from the snapshot, so a 5-second status update does not rewrite
    // the whole snapshot (Phase 5, P5-1). Valid only for the stored snapshot with the same generatedAt.
    private const val READ_ALOUD_OVERLAY_KEY = "read_aloud_overlay_json"
    private const val READ_ALOUD_OVERLAY_BASE_KEY = "read_aloud_overlay_generated_at"
    /**
     * The read-aloud statuses live in their own small file (audit 17): in the snapshot's file every update rewrote
     * the whole XML with the snapshot in it. The same keys in the snapshot's file are read only as a fallback.
     */
    private const val READ_ALOUD_PREFS_NAME = "futacha_watch_read_aloud"
    /** What the watch knows of the read-aloud updates it applied ([ReadAloudOrderingState]): a file of its own. */
    private const val READ_ALOUD_ORDER_PREFS_NAME = "futacha_watch_read_aloud_order"
    private const val READ_ALOUD_ORDER_KEY = "state_json"
    private const val NEW_REPLY_BASELINES_KEY = "new_reply_baselines_json"
    private val baselinesSerializer = kotlinx.serialization.builtins.MapSerializer(
        String.serializer(), WatchNewReplyBaseline.serializer()
    )
    @Volatile private var newReplyBaselines: Map<String, WatchNewReplyBaseline>? = null
    private val overlaySerializer = ListSerializer(WatchReadAloudStatus.serializer().nullable)
    private const val SNAPSHOT_PAYLOAD_MAX_BYTES = 128 * 1024
    private const val READ_ALOUD_STATUS_PAYLOAD_MAX_BYTES = 4 * 1024

    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val snapshotState = MutableStateFlow<WatchSnapshot?>(null)
    /**
     * Every save, read-aloud update, mark as read and the first load, one at a time without a lock
     * (docs/work-queue-design-2026-12-14.md): each reads what is there, decides, and from its commit point writes and
     * publishes to its end. What the store shows ([snapshotState], [newReplyBaselines]) is written only by [publish] and
     * [rememberBaselines], inside the queue's work.
     */
    // Every call is free at once when cancelled: no caller lets go of anything the work uses, a cancelled save sends no
    // acknowledgement (it never got an answer), and the next work queues behind.
    private val queue = WorkQueue("watch-snapshot", maxRequests = SNAPSHOT_QUEUE_MAX_REQUESTS)
    /** Read from its file on first use in the queue; null until then (and as a new process). */
    @Volatile private var readAloudOrdering: ReadAloudStatusUpdateOrdering? = null

    /**
     * The notice, the tile and the complication, told after a save's commit decided it: their failures never change
     * what the save answers (2026-12-15).
     */
    @Volatile internal var displays = WatchDisplays(storeScope, shownNow = { snapshotState.value })

    /**
     * The steps of a save, for the tests' faults: [Decided] (accepted, before the commit point), each SharedPreferences
     * commit, and [Published] (after the shown state changed).
     */
    internal enum class SaveStep { OrderWrite, Decided, HeldWrite, ReadAloudWrite, OverlayCopy, OverlayClear, SnapshotWrite, OverlayCleanup, Published }

    /** Tests: called before ([after] false) and after each step's commit; it may throw, or answer false for the commit. */
    @Volatile internal var saveStepHookForTest: ((step: SaveStep, after: Boolean) -> Boolean)? = null


    /**
     * The files a commit of this process left not known to be on disk: Android keeps the new values in memory, so what
     * any read of them shows proves nothing until a later commit of the file is written (it writes the whole memory).
     * While a file is here, a load first writes its held values ([writeHeld]) and a snapshot read back is never taken
     * for one on disk.
     */
    private val unwritten: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // Off the main thread only: the store's work runs on its queue's thread, and every read below is inside it or IO.
    private fun preferences(context: Context, name: String): SharedPreferences = WatchPreferences.open(context, name)


    fun observe(): StateFlow<WatchSnapshot?> {
        return snapshotState.asStateFlow()
    }

    /**
     * The phone says its app lock is set ([word]: its clock then, and where it stood among its snapshots when the form
     * carries it): the history it holds keeps no title, picture or preview (as the phone sends it under the lock).
     *
     * Hidden before anything is written, on the caller's thread and from memory only ([hideShownNow]): what is shown (the
     * app, the tile, the complication and the reading notice all read it) loses its titles at once, and the notice, the
     * tile and the complication are told at once, off the caller's thread. Before, the hiding was a piece of the queue's
     * work: a full queue, a write that did not end or a failure before the publish left the titles shown, and only a log
     * said so. The writing follows: the state ([WatchTitlesHiddenUpTo], on disk) at once, off the queue, and the history
     * held without titles in the queue. A write not taken stays owed and is written again by the store's next work.
     *
     * The state takes the word's order, and its cutoff rises to the history held, whatever its time (a phone clock set
     * back made it look later than the lock), so a snapshot made before then that arrives late, by any way in and in a
     * later process, is hidden the same way. Answers the work, which the listener service waits for before it returns
     * (the process may be frozen or ended once it has).
     */
    @CheckResult
    fun hideTitlesUpTo(context: Context, word: WatchTitlesHiddenWord): Job {
        val appContext = context.applicationContext
        val shownHidden = hideShownNow(word)
        return storeScope.launch {
            // At once: the titles stop showing on the tile now, not after the spacing.
            if (shownHidden != null) displays.shown(appContext, WatchDisplays.Urgency.AtOnce, unreadMayChange = false)
            // Not waiting for the queue: a later process keeps the cutoff even while the queue is full or stuck.
            val _ = withContext(Dispatchers.IO) { WatchTitlesHiddenUpTo.write(appContext) }
            queue.run(WorkQueue.CallerCancel.FreeAtOnce) {
                WatchTitlesHiddenUpTo.load(appContext)
                val stored = load(appContext)
                val held = snapshotState.value ?: stored
                held?.let { WatchTitlesHiddenUpTo.raiseInMemory(it.generatedAtMillis) }
                writeIfOwed(appContext)
                if (held == null) return@run
                val hidden = held.asAllowedNow(titlesHiddenNow = true)
                // Already on disk as it is, and shown so.
                if (hidden == stored && snapshotState.value == hidden) return@run
                val baselines = loadBaselines(appContext)
                val (encoded, encodedBaselines) = withContext(Dispatchers.Default) {
                    json.encodeToString(WatchSnapshot.serializer(), hidden) to json.encodeToString(baselinesSerializer, baselines)
                }
                commit {
                    // Shown hidden whether or not the write went through: the titles are not shown again either way.
                    val written = withContext(Dispatchers.IO) { commitFullSnapshot(appContext, encoded, encodedBaselines, hidden) }
                    if (!written) WearLog.w(TAG, "The history without titles could not be written; it is shown without them")
                    publish(hidden, baselines = null)
                }
                // Nothing was shown when the word came: the history the queue shows now goes to the tile at once.
                if (shownHidden == null) displays.shown(appContext, WatchDisplays.Urgency.AtOnce, unreadMayChange = false)
            }.onFailure { failure -> WearLog.failure(TAG, "Writing the history without titles", failure) }
        }
    }

    /**
     * Tells [WatchTitlesHiddenUpTo] the word and hides what is shown, as one step against every other publish (both under
     * [shownLock]): a publish decided before the word cannot land after this hiding with its titles. Memory only, no disk.
     * What is shown now, or null when nothing is.
     */
    private fun hideShownNow(word: WatchTitlesHiddenWord): WatchSnapshot? = synchronized(shownLock) {
        WatchTitlesHiddenUpTo.tellLockSet(word)
        val shown = snapshotState.value ?: return null
        WatchTitlesHiddenUpTo.raiseInMemory(shown.generatedAtMillis)
        shown.asAllowedNow(titlesHiddenNow = true).also { publish(it, baselines = null) }
    }

    /** Held by each change of what is shown ([publish], [hideShownNow]); nothing under it reads or writes the disk. */
    private val shownLock = Any()

    /** Whether [snapshot] shows no titles, as the phone's lock leaves it (with something in it to hide). */
    private fun titlesLocked(snapshot: WatchSnapshot): Boolean =
        (snapshot.threads.isNotEmpty() || snapshot.watchList != null) && snapshot.asAllowedNow(titlesHiddenNow = true) == snapshot

    /**
     * [incoming] without titles when the phone made it before a lock it told of ([WatchTitlesHiddenUpTo.allowedNow]). From
     * memory: each piece of the queue's work that can publish loads the state first ([WatchTitlesHiddenUpTo.load]); one
     * that did not hides everything. One that proves the lock was taken off since clears the state in memory, which is
     * then owed to the disk ([writeIfOwed]).
     */
    private fun allowedNow(incoming: WatchSnapshot): WatchSnapshot = WatchTitlesHiddenUpTo.allowedNow(incoming).first

    /**
     * Writes the state of the phone's lock when memory holds one not yet on disk (a lock word whose write was not taken, a
     * cutoff raised, a lock proved taken off), off the caller's thread; a failure is tried again by the next work.
     */
    private suspend fun writeIfOwed(appContext: Context) {
        if (!WatchTitlesHiddenUpTo.owesWrite()) return
        val _ = withContext(Dispatchers.IO) { WatchTitlesHiddenUpTo.write(appContext) }
    }

    /** The stored snapshot, when nothing is shown yet; never in place of one a save published meanwhile. */
    suspend fun loadPersisted(context: Context) {
        if (snapshotState.value != null) return
        val appContext = context.applicationContext
        queue.run(WorkQueue.CallerCancel.FreeAtOnce) {
            if (snapshotState.value != null) return@run
            WatchTitlesHiddenUpTo.load(appContext)
            val loaded = load(appContext) ?: return@run
            // The clock checks as before: a stored snapshot from the far future is not shown.
            if (accepts(appContext, current = null, incoming = loaded)) commit { publish(loaded, baselines = null) }
            writeIfOwed(appContext)
        }.onFailure { failure -> WearLog.failure(TAG, "Loading the stored snapshot", failure) }
    }

    fun loadDataLayerSnapshotAsync(context: Context) {
        val appContext = context.applicationContext
        storeScope.launch {
            loadLatestDataLayerSnapshot(appContext)?.let { item ->
                // The phone's version is recorded only with a snapshot the store took, as the listener does: the newest
                // item in the Data Layer can still be older than the one stored, and the save then refuses it.
                val _ = takeSnapshotItem(
                    version = item.version,
                    sourceNodeId = item.sourceNodeId,
                    save = { save(appContext, item.snapshot) },
                    connectedNodes = {
                        runSuspendCatchingPreservingCancellation {
                            awaitDataLayerRead(Wearable.getNodeClient(appContext).connectedNodes).mapTo(mutableSetOf()) { it.id }
                        }.getOrNull()
                    },
                    record = WatchPhoneModeStore::recordReadBackPhoneProtocolVersion,
                )
            }
        }
    }

    suspend fun getSnapshot(context: Context): WatchSnapshot? {
        loadPersisted(context)
        return snapshotState.value
    }

    fun saveEncodedAsync(
        context: Context,
        encoded: String,
        onSaved: (() -> Unit)? = null
    ) {
        if (!isValidSnapshotPayload(encoded)) return
        val appContext = context.applicationContext
        storeScope.launch {
            if (saveEncoded(appContext, encoded)) onSaved?.invoke()
        }
    }

    /**
     * Decodes and saves [encoded]; true when it is to be acknowledged. A snapshot already saved (e.g. read from the Data
     * Layer at app open) is acknowledged too, so the phone's pending ACK completes (audit 03). The listener waits for
     * this before it returns (Gemini 12-07 whole-code audit: a process frozen right after onDataChanged lost the write
     * and the ACK). The save itself lives as long as the store: a listener that stops waiting (its 15 seconds) does not
     * stop it.
     */
    suspend fun saveEncoded(context: Context, encoded: String): Boolean {
        if (!isValidSnapshotPayload(encoded)) return false
        val snapshot = decodeSnapshot(encoded) ?: return false
        val appContext = context.applicationContext
        return when (storeScope.async { saveWithResult(appContext, snapshot) }.await()) {
            WatchSnapshotSaveResult.Saved, WatchSnapshotSaveResult.AlreadyCurrent -> true
            WatchSnapshotSaveResult.Rejected, WatchSnapshotSaveResult.NotWritten -> false
        }
    }

    fun saveReadAloudStatusUpdateEncodedAsync(
        context: Context,
        encoded: String
    ) {
        if (!isValidReadAloudStatusPayload(encoded)) return
        val appContext = context.applicationContext
        storeScope.launch { saveReadAloudStatusUpdateEncoded(appContext, encoded) }
    }

    /** Decodes and applies a read-aloud status update (the listener waits for it, as for [saveEncoded]). */
    suspend fun saveReadAloudStatusUpdateEncoded(context: Context, encoded: String) {
        if (!isValidReadAloudStatusPayload(encoded)) return
        val update = decodeReadAloudStatusUpdate(encoded) ?: return
        val appContext = context.applicationContext
        // Whether it was saved is told by the store's state; a refused update needs nothing more here.
        val _ = storeScope.async { applyReadAloudStatusUpdate(appContext, update) }.await()
    }

    suspend fun save(context: Context, snapshot: WatchSnapshot): Boolean =
        saveWithResult(context, snapshot) == WatchSnapshotSaveResult.Saved

    internal suspend fun saveWithResult(context: Context, snapshot: WatchSnapshot): WatchSnapshotSaveResult {
        val appContext = context.applicationContext
        return queue.run(WorkQueue.CallerCancel.FreeAtOnce) { saveInQueue(appContext, snapshot) }.getOrElse { failure ->
            WearLog.failure(TAG, "Saving the snapshot", failure)
            WatchSnapshotSaveResult.Rejected
        }
    }

    /**
     * One save, inside the queue. After a listener-only cold start nothing is in memory yet: it compares with what is on
     * disk, so an older snapshot that arrives late never overwrites a newer saved one (audit 02), and shows what is on
     * disk whatever it decides (without writing it back).
     */
    private suspend fun WorkQueue.Step.saveInQueue(appContext: Context, sent: WatchSnapshot): WatchSnapshotSaveResult {
        WatchTitlesHiddenUpTo.load(appContext)
        val shown = snapshotState.value
        val currentSnapshot = shown ?: load(appContext)
        // A history held without titles never gets them back from one the phone made no later (the same history read
        // back from the Data Layer, sent again): the cutoff rises to it, also when its own write had failed.
        if (currentSnapshot != null && titlesLocked(currentSnapshot) && sent.generatedAtMillis <= currentSnapshot.generatedAtMillis) {
            WatchTitlesHiddenUpTo.raiseInMemory(currentSnapshot.generatedAtMillis)
        }
        // A snapshot made before a lock the phone told of keeps no titles, whenever it arrives; one made before the last
        // read-aloud update applied has that update laid over it again.
        val incoming = readAloudOrdering(appContext).overFullSnapshot(allowedNow(sent), WatchClockOffsetStore.phoneNowMillis(appContext))
        writeIfOwed(appContext)
        val storedBaselines = loadBaselines(appContext)
        val counted = applyWatchNewReplyBaselines(incoming, storedBaselines)
        val snapshot = counted.snapshot
        // A watch clock minutes behind the phone made every snapshot look like it came from the future; use the learned
        // phone time, or skip that check without one.
        if (!accepts(appContext, currentSnapshot, snapshot)) return showStored(shown, currentSnapshot, WatchSnapshotSaveResult.Rejected)
        // The phone sent a snapshot, so it is serving the watch (again), unless it said otherwise after making this one.
        WatchPhoneModeStore.snapshotAccepted(snapshot.generatedAtMillis)
        // Already on disk when it equals what is current: what is shown changes only once every commit that changes what a
        // load shows was written (a tidy-up after it changes nothing a load shows), and a load writes the values held in
        // memory first, so neither is ever a snapshot in memory only.
        if (snapshot == currentSnapshot) return showStored(shown, currentSnapshot, WatchSnapshotSaveResult.AlreadyCurrent)
        // Only the reading changed and so did no count: the small file alone (one commit). Otherwise the whole snapshot.
        val readAloudOnly = currentSnapshot != null && differsOnlyInReadAloudStatus(currentSnapshot, snapshot) &&
            counted.baselines == storedBaselines
        val (encoded, encodedBaselines) = withContext(Dispatchers.Default) {
            if (readAloudOnly) {
                json.encodeToString(overlaySerializer, snapshot.threads.map { it.readAloudStatus }) to null
            } else {
                json.encodeToString(WatchSnapshot.serializer(), snapshot) to json.encodeToString(baselinesSerializer, counted.baselines)
            }
        }
        hook(SaveStep.Decided)
        val result = commit {
            val committed = withContext(Dispatchers.IO) {
                if (readAloudOnly) commitReadAloud(appContext, encoded, snapshot.generatedAtMillis)
                else commitFullSnapshot(appContext, encoded, checkNotNull(encodedBaselines), snapshot)
            }
            if (!committed) {
                // Not known to be on disk, whatever a read shows now (the memory may hold it): said not saved, and what
                // was shown stays shown (on a start with nothing shown, what was stored before this save).
                if (shown == null && currentSnapshot != null) publish(currentSnapshot, baselines = null)
                return@commit WatchSnapshotSaveResult.NotWritten
            }
            publish(snapshot, counted.baselines)
            hook(SaveStep.Published)
            WatchSnapshotSaveResult.Saved
        }
        // A read-aloud-only change keeps the snapshot time and every count, so the unread complication shows the same:
        // the watch face is not woken for it (audit 24). The tile shows the reading and is updated.
        if (result == WatchSnapshotSaveResult.Saved) {
            displays.shown(appContext, WatchDisplays.urgencyOf(currentSnapshot, snapshotState.value ?: snapshot), unreadMayChange = !readAloudOnly)
        }
        return result
    }

    /** Shows what is on disk when nothing was shown (as a cold start's save did), without writing anything. */
    private suspend fun WorkQueue.Step.showStored(
        shown: WatchSnapshot?,
        stored: WatchSnapshot?,
        result: WatchSnapshotSaveResult,
    ): WatchSnapshotSaveResult {
        if (shown == null && stored != null) commit { publish(stored, baselines = null) }
        return result
    }

    private fun accepts(context: Context, current: WatchSnapshot?, incoming: WatchSnapshot): Boolean = shouldAcceptWatchSnapshot(
        current = current,
        incoming = incoming,
        nowMillis = WatchClockOffsetStore.phoneNowMillis(context),
        tolerateIncomingClockSkew = !WatchClockOffsetStore.isCalibrated(context)
    )

    /**
     * The only writer of what the store shows (with [rememberBaselines]); called inside the queue's work, from its commit,
     * and by the phone's lock word ([hideShownNow]), which only ever takes titles away. [baselines] null keeps the
     * remembered ones. What is shown never carries titles the phone's lock hid ([allowedNow]), whichever way it came in (a
     * save, the stored load, a read-back): decided and set under [shownLock], as one step against the lock word.
     */
    private fun publish(snapshot: WatchSnapshot, baselines: Map<String, WatchNewReplyBaseline>?) {
        if (baselines != null) rememberBaselines(baselines)
        synchronized(shownLock) { snapshotState.value = allowedNow(snapshot) }
    }

    private fun rememberBaselines(baselines: Map<String, WatchNewReplyBaseline>) {
        newReplyBaselines = baselines
    }

    suspend fun applyReadAloudStatusUpdate(
        context: Context,
        update: WatchReadAloudStatusUpdate
    ): Boolean {
        val appContext = context.applicationContext
        // The base is read and the result written in one piece of the queue's work: two quick updates never both start
        // from the same base and let the older one win.
        return queue.run(WorkQueue.CallerCancel.FreeAtOnce) {
            WatchTitlesHiddenUpTo.load(appContext)
            val shown = snapshotState.value
            // No snapshot stored yet: the update's order is recorded all the same, and laid over the first one that comes.
            val baseSnapshot = shown ?: load(appContext)
            val ordering = readAloudOrdering(appContext)
            val (updatedSnapshot, next) = ordering.decide(
                base = baseSnapshot,
                update = update,
                nowMillis = WatchClockOffsetStore.phoneNowMillis(appContext)
            ) ?: return@run showStored(shown, baseSnapshot, WatchSnapshotSaveResult.Rejected) == WatchSnapshotSaveResult.Saved
            // What the watch knows of the order is written first: a restart then still drops what came before this
            // update, whether or not the snapshot below gets written. Not written: the update is not applied.
            val encodedOrder = json.encodeToString(ReadAloudOrderingState.serializer(), next)
            // That write is the commit: a load lays the update over the stored snapshot from then on ([load]), so it runs
            // to its end for a caller that stops waiting, and what is shown follows it also when the snapshot's own write
            // fails. Before, the reading the phone had stopped stayed shown until the process ended.
            commit {
                val written = withContext(Dispatchers.IO) {
                    writeHeld(appContext) && step(SaveStep.OrderWrite, READ_ALOUD_ORDER_PREFS_NAME, preferences(appContext, READ_ALOUD_ORDER_PREFS_NAME)) {
                        putString(READ_ALOUD_ORDER_KEY, encodedOrder)
                    }
                }
                if (!written) return@commit false
                ordering.take(next)
                if (updatedSnapshot == null) return@commit false
                when (runSuspendCatchingPreservingCancellation { saveInQueue(appContext, updatedSnapshot) }
                    .onFailure { WearLog.failure(TAG, "Saving the read-aloud update", it) }.getOrDefault(WatchSnapshotSaveResult.NotWritten)) {
                    WatchSnapshotSaveResult.Saved -> true
                    WatchSnapshotSaveResult.Rejected -> false
                    // With nothing shown yet (a start for this update alone), the load already laid it over what is stored.
                    WatchSnapshotSaveResult.AlreadyCurrent, WatchSnapshotSaveResult.NotWritten -> {
                        publish(updatedSnapshot, baselines = null)
                        if (updatedSnapshot != baseSnapshot) {
                            displays.shown(appContext, WatchDisplays.urgencyOf(baseSnapshot, updatedSnapshot), unreadMayChange = false)
                        }
                        true
                    }
                }
            }
        }.getOrElse { failure ->
            WearLog.failure(TAG, "Saving the read-aloud update", failure)
            false
        }
    }

    /**
     * The thread was opened on the watch with [shownReplyCount] replies on the screen: those are read (markWatchThreadRead),
     * and the count stays there until more arrive.
     */
    suspend fun markThreadRead(context: Context, boardUrl: String, threadId: String, shownReplyCount: Int) {
        val appContext = context.applicationContext
        queue.run(WorkQueue.CallerCancel.FreeAtOnce) {
            val current = snapshotState.value ?: return@run
            WatchTitlesHiddenUpTo.load(appContext)
            writeIfOwed(appContext)
            val baselines = loadBaselines(appContext)
            // Called from viewModelScope (the main thread): the whole snapshot is encoded off it, as a normal save is
            // (audit 18).
            val (result, encoded, encodedBaselines) = withContext(Dispatchers.Default) {
                val marked = markWatchThreadRead(current, baselines, watchNewReplyKey(boardUrl, threadId), shownReplyCount)
                if (marked.snapshot == current) {
                    null
                } else {
                    Triple(
                        marked,
                        json.encodeToString(WatchSnapshot.serializer(), marked.snapshot),
                        json.encodeToString(baselinesSerializer, marked.baselines)
                    )
                }
            } ?: return@run
            hook(SaveStep.Decided)
            commit {
                val committed = withContext(Dispatchers.IO) {
                    commitFullSnapshot(appContext, encoded, encodedBaselines, result.snapshot)
                }
                // Not known to be on disk: what was shown stays (marking read answers nothing; the next save writes
                // the held values with it).
                if (committed) {
                    publish(result.snapshot, result.baselines)
                    hook(SaveStep.Published)
                }
                committed
            }.let { committed -> if (committed) displays.shown(appContext, WatchDisplays.Urgency.Spaced) }
        }.onFailure { failure -> WearLog.failure(TAG, "Saving a thread marked read", failure) }
    }

    private suspend fun loadBaselines(context: Context): Map<String, WatchNewReplyBaseline> {
        newReplyBaselines?.let { return it }
        return readStoredBaselines(context).also(::rememberBaselines)
    }

    suspend fun decodeSnapshot(encoded: String): WatchSnapshot? {
        if (!isValidSnapshotPayload(encoded)) return null
        return withContext(Dispatchers.Default) {
            runCatching {
                decodeWatchSnapshotTolerant(json, encoded)
            }.getOrNull()?.takeIf(WatchSnapshot::hasValidTransportShape)
        }
    }

    suspend fun decodeReadAloudStatusUpdate(encoded: String): WatchReadAloudStatusUpdate? {
        if (!isValidReadAloudStatusPayload(encoded)) return null
        return withContext(Dispatchers.Default) {
            runCatching {
                json.decodeFromString(WatchReadAloudStatusUpdate.serializer(), encoded)
            }.getOrNull()
        }
    }

    private fun hook(step: SaveStep) {
        val _ = saveStepHookForTest?.invoke(step, false)
    }

    /**
     * One commit of the file [name] with the tests' hook around it; true only when it is written. Not written (refused,
     * failed, thrown, or its answer lost) leaves the file in [unwritten] until a later commit of it is written.
     */
    private fun step(step: SaveStep, name: String, prefs: SharedPreferences, edits: SharedPreferences.Editor.() -> Unit): Boolean {
        val hook = saveStepHookForTest
        val written = try {
            (hook == null || hook(step, false)) &&
                when (val result = prefs.commitEdits(edits)) {
                    PreferencesCommit.Written -> hook == null || hook(step, true)
                    is PreferencesCommit.NotWritten -> {
                        result.cause?.let { WearLog.failure(TAG, "The $step commit", it) }
                        false
                    }
                }
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // the tests' hook throws for a fault
            WearLog.failure(TAG, "The $step commit", failure)
            false
        }
        if (written) unwritten -= name else unwritten += name
        return written
    }

    /** The order of the read-aloud updates, read from its file the first time (an unreadable one is none). */
    private suspend fun readAloudOrdering(appContext: Context): ReadAloudStatusUpdateOrdering =
        readAloudOrdering ?: withContext(Dispatchers.IO) {
            val text = preferences(appContext, READ_ALOUD_ORDER_PREFS_NAME).getString(READ_ALOUD_ORDER_KEY, null)
            val stored = text?.let { runCatching { json.decodeFromString(ReadAloudOrderingState.serializer(), it) }.getOrNull() }
            ReadAloudStatusUpdateOrdering(stored ?: ReadAloudOrderingState())
        }.also { readAloudOrdering = it }

    /** Writes the values the memory holds for every file in [unwritten]; true when none is left (the disk shows what a read does). */
    private fun writeHeld(appContext: Context): Boolean {
        for (name in unwritten.toList()) {
            val prefs = preferences(appContext, name)
            if (!step(SaveStep.HeldWrite, name, prefs) { }) return false
        }
        return true
    }

    private suspend fun readStoredBaselines(context: Context): Map<String, WatchNewReplyBaseline> {
        val text = withContext(Dispatchers.IO) {
            preferences(context, PREFS_NAME).getString(NEW_REPLY_BASELINES_KEY, null)
        }
        return withWatchNewReplyKeys(text?.let { runCatching { json.decodeFromString(baselinesSerializer, it) }.getOrNull() } ?: emptyMap())
    }

    /** A read-aloud-only change: the statuses in their own small file, laid over the stored snapshot of [generatedAt]. */
    private fun commitReadAloud(appContext: Context, encoded: String, generatedAt: Long): Boolean =
        writeHeld(appContext) &&
            step(SaveStep.ReadAloudWrite, READ_ALOUD_PREFS_NAME, preferences(appContext, READ_ALOUD_PREFS_NAME)) {
                putString(READ_ALOUD_OVERLAY_KEY, encoded)
                putLong(READ_ALOUD_OVERLAY_BASE_KEY, generatedAt)
            }

    /**
     * Writes a full snapshot so that what a load shows changes in its last commit only, whatever stops it before. Each
     * step leaves the memory one commit ahead of the disk at most when it fails, so the values held are a state a load
     * shows as the earlier snapshot or this one, and [writeHeld] may write them as they are.
     *
     * The read-aloud statuses saved apart name their snapshot by its time alone, and a snapshot of the same time can
     * follow (marking read, or the phone's next one). When the statuses left would be laid over [next] and change it,
     * they are first made unable to: (a) copied to the snapshot file's own read-aloud keys (a load reads those when the
     * small file has none, so it still shows the same), (b) the small file emptied, (c) the snapshot written with its
     * own read-aloud keys removed. A failure or a kill at any step leaves the load showing the earlier snapshot with
     * its statuses; the save says it did not save. Statuses that would not change [next] stay until the tidy-up after
     * (c), and that tidy-up's result changes nothing a load shows.
     */
    private fun commitFullSnapshot(appContext: Context, encoded: String, encodedBaselines: String, next: WatchSnapshot): Boolean {
        // What is read below decides the steps: a file held unwritten is written first, so that read is the disk's.
        if (!writeHeld(appContext)) return false
        val prefs = preferences(appContext, PREFS_NAME)
        val readAloud = preferences(appContext, READ_ALOUD_PREFS_NAME)
        val leftOverlay = readAloud.getString(READ_ALOUD_OVERLAY_KEY, null)
        val leftBase = readAloud.getLong(READ_ALOUD_OVERLAY_BASE_KEY, Long.MIN_VALUE)
        if (leftOverlay != null && overlaid(next, leftOverlay, leftBase) != next) {
            if (!step(SaveStep.OverlayCopy, PREFS_NAME, prefs) {
                    putString(READ_ALOUD_OVERLAY_KEY, leftOverlay)
                    putLong(READ_ALOUD_OVERLAY_BASE_KEY, leftBase)
                }
            ) return false
            if (!step(SaveStep.OverlayClear, READ_ALOUD_PREFS_NAME, readAloud) { clear() }) return false
        }
        val committed = step(SaveStep.SnapshotWrite, PREFS_NAME, prefs) {
            putString(SNAPSHOT_JSON_KEY, encoded)
            remove(READ_ALOUD_OVERLAY_KEY)
            remove(READ_ALOUD_OVERLAY_BASE_KEY)
            putString(NEW_REPLY_BASELINES_KEY, encodedBaselines)
        }
        // Tidy-up: what is left names another snapshot or would not change this one (checked above).
        if (committed && readAloud.contains(READ_ALOUD_OVERLAY_KEY)) {
            // Not written: the file stays held, and the next save or load writes it.
            val _ = step(SaveStep.OverlayCleanup, READ_ALOUD_PREFS_NAME, readAloud) { clear() }
        }
        return committed
    }

    /**
     * What is stored, with the last read-aloud update applied laid over it ([ReadAloudStatusUpdateOrdering.overFullSnapshot]:
     * a kill between the order's write and the snapshot's left the order on disk alone); null when nothing is, or when
     * values held in memory only could not be written (they are not shown). Called in the queue's work only.
     */
    private suspend fun load(context: Context): WatchSnapshot? {
        val (encoded, overlay, overlayBase) = withContext(Dispatchers.IO) {
            val prefs = preferences(context, PREFS_NAME)
            val readAloudPrefs = preferences(context, READ_ALOUD_PREFS_NAME)
            if (!writeHeld(context)) return@withContext Triple(null, null, Long.MIN_VALUE)
            // Statuses saved by an older build, or copied there by a full save (commitFullSnapshot), are in the
            // snapshot's file.
            val source = if (readAloudPrefs.contains(READ_ALOUD_OVERLAY_KEY)) readAloudPrefs else prefs
            Triple(
                prefs.getString(SNAPSHOT_JSON_KEY, null),
                source.getString(READ_ALOUD_OVERLAY_KEY, null),
                source.getLong(READ_ALOUD_OVERLAY_BASE_KEY, Long.MIN_VALUE)
            )
        }
        if (encoded == null || !isValidSnapshotPayload(encoded)) return null
        val base = decodeSnapshot(encoded) ?: return null
        val ordering = readAloudOrdering(context)
        return withContext(Dispatchers.Default) {
            ordering.overFullSnapshot(overlaid(base, overlay, overlayBase), WatchClockOffsetStore.phoneNowMillis(context))
        }
    }

    /** Lays the separately saved read-aloud statuses over [base]; an overlay for another snapshot is ignored. */
    private fun overlaid(base: WatchSnapshot, overlay: String?, overlayBase: Long): WatchSnapshot {
        if (overlay == null || overlayBase != base.generatedAtMillis) return base
        val statuses = runCatching { json.decodeFromString(overlaySerializer, overlay) }.getOrNull() ?: return base
        if (statuses.size != base.threads.size) return base
        val merged = base.copy(threads = base.threads.zip(statuses) { thread, status -> thread.copy(readAloudStatus = status) })
        return merged.takeIf(WatchSnapshot::hasValidTransportShape) ?: base
    }

    private fun differsOnlyInReadAloudStatus(current: WatchSnapshot, next: WatchSnapshot): Boolean {
        if (current.generatedAtMillis != next.generatedAtMillis || current.threads.size != next.threads.size) return false
        fun WatchSnapshot.withoutStatuses() = copy(threads = threads.map { it.copy(readAloudStatus = null) })
        return current.withoutStatuses() == next.withoutStatuses()
    }

    /** The newest snapshot item found in the Data Layer, with the phone's version and node that came with it. */
    private class DataLayerSnapshotItem(val snapshot: WatchSnapshot, val version: Int, val sourceNodeId: String?)

    private suspend fun loadLatestDataLayerSnapshot(context: Context): DataLayerSnapshotItem? {
        val uri = Uri.Builder()
            .scheme("wear")
            .path(WATCH_SNAPSHOT_PATH)
            .build()
        return withContext(Dispatchers.IO) {
            runSuspendCatchingPreservingCancellation {
                val buffer = awaitDataLayerRead(
                    Wearable.getDataClient(context.applicationContext)
                        .getDataItems(uri, DataClient.FILTER_LITERAL)
                )
                try {
                    var latestSnapshot: WatchSnapshot? = null
                    var latestVersion: Int? = null
                    var latestSourceNodeId: String? = null
                    buffer.forEach { item ->
                        val rawDataSize = item.data?.size ?: 0
                        if (rawDataSize > 0 && rawDataSize <= SNAPSHOT_PAYLOAD_MAX_BYTES) {
                            val dataMap = DataMapItem.fromDataItem(item).dataMap
                            val encoded = dataMap
                                .getString(WATCH_SNAPSHOT_KEY)
                                ?.takeIf(::isValidSnapshotPayload)
                            val snapshot = encoded?.let { decodeSnapshot(it) }
                            if (
                                snapshot != null &&
                                shouldAcceptWatchSnapshot(
                                    current = latestSnapshot,
                                    incoming = snapshot,
                                    nowMillis = WatchClockOffsetStore.phoneNowMillis(context),
                                    tolerateIncomingClockSkew = !WatchClockOffsetStore.isCalibrated(context)
                                )
                            ) {
                                latestSnapshot = snapshot
                                latestVersion = readPhoneProtocolVersion(dataMap)
                                latestSourceNodeId = item.uri.host
                            }
                        }
                    }
                    val snapshot = latestSnapshot
                    val version = latestVersion
                    if (snapshot != null && version != null) DataLayerSnapshotItem(snapshot, version, latestSourceNodeId) else null
                } finally {
                    buffer.release()
                }
            }.onFailure {
                WearLog.failure(TAG, "Loading the snapshot from the Data Layer", it)
            }.getOrNull()
        }
    }

    private fun isValidSnapshotPayload(encoded: String): Boolean {
        return encoded.isNotBlank() && encoded.encodeToByteArray().size <= SNAPSHOT_PAYLOAD_MAX_BYTES
    }

    private fun isValidReadAloudStatusPayload(encoded: String): Boolean {
        return encoded.isNotBlank() &&
            encoded.encodeToByteArray().size <= READ_ALOUD_STATUS_PAYLOAD_MAX_BYTES
    }

    private const val TAG = "WatchSnapshotStore"
    /** Updates come every 5 seconds and marks by hand: 32 waiting is far past what a working watch queues. */
    private const val SNAPSHOT_QUEUE_MAX_REQUESTS = 32
}

/** How long each Data Layer read at start-up (the stored snapshot, then the connected nodes) is waited for (Phase 14 3-5). */
internal const val DATA_LAYER_LOAD_TIMEOUT_MILLIS = 3_000L

/**
 * The read's result; throws when it fails ([java.util.concurrent.ExecutionException]) or does not end within
 * [timeoutMillis] ([java.util.concurrent.TimeoutException]), as Tasks.await did. The snapshot read-back catches that
 * and reads nothing; the nodes read catches it and records the phone's version without a connected set.
 *
 * Phase 14 stage 4 (11-S2): kotlinx-coroutines-play-services' await instead of a blocked thread. A result that is not
 * handed over (it came after the limit, or the caller was cancelled as it came) is released when it arrives, so a
 * late DataItemBuffer no longer stays open.
 */
internal suspend fun <T> awaitDataLayerRead(read: Task<T>, timeoutMillis: Long = DATA_LAYER_LOAD_TIMEOUT_MILLIS): T =
    try {
        withTimeout(timeoutMillis) { read.await() }
    } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
        // Every ending, a cancel too: what the read gives later is released, and the failure goes on (rethrown below).
        read.addOnSuccessListener({ it.run() }) { result -> (result as? Releasable)?.release() }
        throw when (failure) {
            is TimeoutCancellationException -> TimeoutException("Data Layer read took over $timeoutMillis ms")
            is CancellationException -> failure
            else -> ExecutionException(failure)
        }
    }
