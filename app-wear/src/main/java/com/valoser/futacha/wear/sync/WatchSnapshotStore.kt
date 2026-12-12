package com.valoser.futacha.wear.sync

import androidx.core.content.edit
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.common.api.Releasable
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchReadAloudStatusUpdate
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_KEY
import com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_PATH
import com.valoser.futacha.shared.watch.decodeWatchSnapshotTolerant
import com.valoser.futacha.shared.watch.hasValidTransportShape
import com.valoser.futacha.shared.watch.shouldAcceptWatchSnapshot
import com.valoser.futacha.wear.live.ReadAloudLiveUpdateNotifier
import com.valoser.futacha.wear.tile.FutachaTileService
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.valoser.futacha.wear.complication.UnreadComplicationService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.Json
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal enum class WatchSnapshotSaveResult { Saved, AlreadyCurrent, Rejected }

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
    private const val NEW_REPLY_BASELINES_KEY = "new_reply_baselines_json"
    private val baselinesSerializer = kotlinx.serialization.builtins.MapSerializer(
        String.serializer(), WatchNewReplyBaseline.serializer()
    )
    private var newReplyBaselines: Map<String, WatchNewReplyBaseline>? = null
    private val overlaySerializer = ListSerializer(WatchReadAloudStatus.serializer().nullable)
    private const val SNAPSHOT_PAYLOAD_MAX_BYTES = 128 * 1024
    private const val READ_ALOUD_STATUS_PAYLOAD_MAX_BYTES = 4 * 1024

    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val snapshotState = MutableStateFlow<WatchSnapshot?>(null)
    private val saveMutex = Mutex()
    private val readAloudUpdateOrdering = ReadAloudStatusUpdateOrdering()
    private val lastTileUpdateRequestElapsedMillis = AtomicLong(0L)
    private val trailingTileUpdateScheduled = AtomicBoolean(false)
    /** A change the unread complication shows is waiting for the next spaced request (audit 24). */
    private val complicationUpdateOwed = AtomicBoolean(false)

    fun observe(): StateFlow<WatchSnapshot?> {
        return snapshotState.asStateFlow()
    }

    suspend fun loadPersisted(context: Context) {
        if (snapshotState.value != null) return
        val loaded = load(context) ?: return
        saveMutex.withLock {
            // A fresher snapshot may have arrived via save() while load() was
            // reading disk; never overwrite it with older persisted data.
            val current = snapshotState.value
            if (shouldAcceptWatchSnapshot(
                    current = current,
                    incoming = loaded,
                    nowMillis = WatchClockOffsetStore.phoneNowMillis(context),
                    tolerateIncomingClockSkew = !WatchClockOffsetStore.isCalibrated(context)
                )
            ) {
                snapshotState.value = loaded
            }
        }
    }

    fun loadDataLayerSnapshotAsync(context: Context) {
        val appContext = context.applicationContext
        storeScope.launch {
            loadLatestDataLayerSnapshot(appContext)?.let { snapshot ->
                save(appContext, snapshot)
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
     * and the ACK).
     */
    suspend fun saveEncoded(context: Context, encoded: String): Boolean {
        if (!isValidSnapshotPayload(encoded)) return false
        val snapshot = decodeSnapshot(encoded) ?: return false
        return saveWithResult(context.applicationContext, snapshot) != WatchSnapshotSaveResult.Rejected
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
        applyReadAloudStatusUpdate(context.applicationContext, update)
    }

    suspend fun save(context: Context, snapshot: WatchSnapshot): Boolean =
        saveWithResult(context, snapshot) == WatchSnapshotSaveResult.Saved

    internal suspend fun saveWithResult(context: Context, snapshot: WatchSnapshot): WatchSnapshotSaveResult =
        saveMutex.withLock { saveLocked(context, snapshot) }

    @Suppress("UseKtx") // The overlay and baseline writes chain on commit()'s result; the KTX edit {} returns Unit.
    private suspend fun saveLocked(context: Context, incoming: WatchSnapshot): WatchSnapshotSaveResult {
        // After a listener-only cold start nothing is in memory yet: compare with what is on disk, so an older
        // snapshot that arrives late never overwrites a newer saved one (audit 02).
        val currentSnapshot = snapshotState.value ?: load(context)?.also { snapshotState.value = it }
        val counted = applyWatchNewReplyBaselines(incoming, loadBaselines(context))
        val snapshot = counted.snapshot
        if (!shouldAcceptWatchSnapshot(
                current = currentSnapshot,
                incoming = snapshot,
                // A watch clock minutes behind the phone made every snapshot look like it came
                // from the future; use the learned phone time, or skip that check without one.
                nowMillis = WatchClockOffsetStore.phoneNowMillis(context),
                tolerateIncomingClockSkew = !WatchClockOffsetStore.isCalibrated(context)
            )
        ) {
            return WatchSnapshotSaveResult.Rejected
        }
        // The phone sent a snapshot, so it is serving the watch (again).
        WatchPhoneModeStore.setUnsupported(false)
        if (snapshot == currentSnapshot) {
            return WatchSnapshotSaveResult.AlreadyCurrent
        }
        val readAloudOnly = currentSnapshot != null && differsOnlyInReadAloudStatus(currentSnapshot, snapshot)
        val encoded = withContext(Dispatchers.Default) {
            if (readAloudOnly) {
                json.encodeToString(overlaySerializer, snapshot.threads.map { it.readAloudStatus })
            } else {
                json.encodeToString(WatchSnapshot.serializer(), snapshot)
            }
        }
        val committed = withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            if (readAloudOnly) {
                val overlayCommitted = appContext.getSharedPreferences(READ_ALOUD_PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(READ_ALOUD_OVERLAY_KEY, encoded)
                    .putLong(READ_ALOUD_OVERLAY_BASE_KEY, snapshot.generatedAtMillis)
                    .commit()
                // Unchanged baselines leave the snapshot's file unwritten (a commit without changes skips the disk).
                overlayCommitted && appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(NEW_REPLY_BASELINES_KEY, json.encodeToString(baselinesSerializer, counted.baselines))
                    .commit()
            } else {
                commitFullSnapshot(appContext, encoded, json.encodeToString(baselinesSerializer, counted.baselines))
            }
        }
        if (!committed) {
            return WatchSnapshotSaveResult.Rejected
        }
        newReplyBaselines = counted.baselines
        snapshotState.value = snapshot
        ReadAloudLiveUpdateNotifier.update(context.applicationContext, snapshot)
        // A read-aloud-only change keeps the snapshot time and every count, so the unread complication shows the
        // same: the watch face is not woken for it (audit 24). The tile shows the reading and is updated.
        requestTileUpdateIfAllowed(context.applicationContext, unreadSummaryMayChange = !readAloudOnly)
        return WatchSnapshotSaveResult.Saved
    }

    suspend fun applyReadAloudStatusUpdate(
        context: Context,
        update: WatchReadAloudStatusUpdate
    ): Boolean {
        val persisted = if (snapshotState.value == null) load(context) else null
        // Read the base and write the result under one lock: two quick updates
        // must not both start from the same base and let the older one win.
        return saveMutex.withLock {
            val baseSnapshot = snapshotState.value ?: persisted ?: return@withLock false
            val updatedSnapshot = readAloudUpdateOrdering.apply(
                base = baseSnapshot,
                update = update,
                nowMillis = WatchClockOffsetStore.phoneNowMillis(context)
            ) ?: return@withLock false
            saveLocked(context, updatedSnapshot) == WatchSnapshotSaveResult.Saved
        }
    }

    /** The thread was opened on the watch: its new-reply count goes to 0 and stays there until more arrive. */
    suspend fun markThreadRead(context: Context, boardUrl: String, threadId: String) = saveMutex.withLock {
        val current = snapshotState.value ?: return@withLock
        val baselines = loadBaselines(context)
        // Called from viewModelScope (the main thread): the whole snapshot is encoded off it, as a normal save is
        // (audit 18).
        val (result, encoded, encodedBaselines) = withContext(Dispatchers.Default) {
            val marked = markWatchThreadRead(current, baselines, watchNewReplyKey(boardUrl, threadId))
            if (marked.snapshot == current) {
                null
            } else {
                Triple(
                    marked,
                    json.encodeToString(WatchSnapshot.serializer(), marked.snapshot),
                    json.encodeToString(baselinesSerializer, marked.baselines)
                )
            }
        } ?: return@withLock
        val committed = withContext(Dispatchers.IO) {
            commitFullSnapshot(context.applicationContext, encoded, encodedBaselines)
        }
        if (!committed) return@withLock
        newReplyBaselines = result.baselines
        snapshotState.value = result.snapshot
        requestTileUpdateIfAllowed(context.applicationContext)
    }

    private suspend fun loadBaselines(context: Context): Map<String, WatchNewReplyBaseline> {
        newReplyBaselines?.let { return it }
        val text = withContext(Dispatchers.IO) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(NEW_REPLY_BASELINES_KEY, null)
        }
        return (text?.let { runCatching { json.decodeFromString(baselinesSerializer, it) }.getOrNull() } ?: emptyMap())
            .also { newReplyBaselines = it }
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

    /**
     * Writes a full snapshot, then clears the read-aloud statuses saved for the previous one. Should the second commit
     * not happen, the statuses left name the previous snapshot's time and are not laid over this one.
     */
    private fun commitFullSnapshot(appContext: Context, encoded: String, encodedBaselines: String): Boolean {
        val committed = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(SNAPSHOT_JSON_KEY, encoded)
            .remove(READ_ALOUD_OVERLAY_KEY)
            .remove(READ_ALOUD_OVERLAY_BASE_KEY)
            .putString(NEW_REPLY_BASELINES_KEY, encodedBaselines)
            .commit()
        if (committed) {
            appContext.getSharedPreferences(READ_ALOUD_PREFS_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }
        }
        return committed
    }

    private suspend fun load(context: Context): WatchSnapshot? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val readAloudPrefs = context.applicationContext.getSharedPreferences(READ_ALOUD_PREFS_NAME, Context.MODE_PRIVATE)
        val (encoded, overlay, overlayBase) = withContext(Dispatchers.IO) {
            // Statuses saved by an older build are in the snapshot's file.
            val source = if (readAloudPrefs.contains(READ_ALOUD_OVERLAY_KEY)) readAloudPrefs else prefs
            Triple(
                prefs.getString(SNAPSHOT_JSON_KEY, null),
                source.getString(READ_ALOUD_OVERLAY_KEY, null),
                source.getLong(READ_ALOUD_OVERLAY_BASE_KEY, Long.MIN_VALUE)
            )
        }
        if (encoded == null || !isValidSnapshotPayload(encoded)) return null
        val base = decodeSnapshot(encoded) ?: return null
        return withReadAloudOverlay(base, overlay, overlayBase)
    }

    /** Lays the separately saved read-aloud statuses over [base]; an overlay for another snapshot is ignored. */
    private suspend fun withReadAloudOverlay(base: WatchSnapshot, overlay: String?, overlayBase: Long): WatchSnapshot {
        if (overlay == null || overlayBase != base.generatedAtMillis) return base
        val statuses = withContext(Dispatchers.Default) {
            runCatching { json.decodeFromString(overlaySerializer, overlay) }.getOrNull()
        } ?: return base
        if (statuses.size != base.threads.size) return base
        val merged = base.copy(threads = base.threads.zip(statuses) { thread, status -> thread.copy(readAloudStatus = status) })
        return merged.takeIf(WatchSnapshot::hasValidTransportShape) ?: base
    }

    private fun differsOnlyInReadAloudStatus(current: WatchSnapshot, next: WatchSnapshot): Boolean {
        if (current.generatedAtMillis != next.generatedAtMillis || current.threads.size != next.threads.size) return false
        fun WatchSnapshot.withoutStatuses() = copy(threads = threads.map { it.copy(readAloudStatus = null) })
        return current.withoutStatuses() == next.withoutStatuses()
    }

    private suspend fun loadLatestDataLayerSnapshot(context: Context): WatchSnapshot? {
        val uri = Uri.Builder()
            .scheme("wear")
            .path(WATCH_SNAPSHOT_PATH)
            .build()
        return withContext(Dispatchers.IO) {
            runCatching {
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
                    latestVersion?.let { version ->
                        val connected = runCatching {
                            awaitDataLayerRead(Wearable.getNodeClient(context.applicationContext).connectedNodes)
                                .mapTo(mutableSetOf()) { it.id }
                        }.getOrNull()
                        WatchPhoneModeStore.recordReadBackPhoneProtocolVersion(version, latestSourceNodeId, connected)
                    }
                    latestSnapshot
                } finally {
                    buffer.release()
                }
            }.onFailure {
                Log.w(TAG, "Failed to load snapshot from Data Layer", it)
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

    private fun requestTileUpdateIfAllowed(context: Context, unreadSummaryMayChange: Boolean = true) {
        if (unreadSummaryMayChange) complicationUpdateOwed.set(true)
        val nowElapsedMillis = SystemClock.elapsedRealtime()
        val previousElapsedMillis = lastTileUpdateRequestElapsedMillis.get()
        if (
            previousElapsedMillis > 0L &&
            nowElapsedMillis - previousElapsedMillis in 0 until TILE_UPDATE_REQUEST_MIN_INTERVAL_MILLIS
        ) {
            // A dropped request left the tile on the older snapshot until the
            // next one arrived. Request once more when the interval has passed;
            // the tile reads the latest snapshot then.
            if (trailingTileUpdateScheduled.compareAndSet(false, true)) {
                val appContext = context.applicationContext
                val waitMillis = TILE_UPDATE_REQUEST_MIN_INTERVAL_MILLIS - (nowElapsedMillis - previousElapsedMillis)
                storeScope.launch {
                    delay(waitMillis)
                    trailingTileUpdateScheduled.set(false)
                    requestTileUpdateIfAllowed(appContext, unreadSummaryMayChange = false)
                }
            }
            return
        }
        if (!lastTileUpdateRequestElapsedMillis.compareAndSet(previousElapsedMillis, nowElapsedMillis)) {
            return
        }
        TileService.getUpdater(context.applicationContext)
            .requestUpdate(FutachaTileService::class.java)
        // The unread complication shows the same count (Phase 9, 9-3); same 60-second spacing, and only when a change
        // it shows is owed.
        if (!complicationUpdateOwed.getAndSet(false)) return
        runCatching {
            ComplicationDataSourceUpdateRequester.create(
                context.applicationContext,
                ComponentName(context.applicationContext, UnreadComplicationService::class.java)
            ).requestUpdateAll()
        }.onFailure { Log.w(TAG, "Complication update request failed", it) }
    }

    private const val TAG = "WatchSnapshotStore"
    private const val TILE_UPDATE_REQUEST_MIN_INTERVAL_MILLIS = 60_000L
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
    runCatching { withTimeout(timeoutMillis) { read.await() } }.getOrElse { failure ->
        read.addOnSuccessListener({ it.run() }) { result -> (result as? Releasable)?.release() }
        throw when (failure) {
            is TimeoutCancellationException -> TimeoutException("Data Layer read took over $timeoutMillis ms")
            is CancellationException -> failure
            else -> ExecutionException(failure)
        }
    }
