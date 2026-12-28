package com.valoser.futacha.shared.media.source

import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.util.keepOpened
import com.valoser.futacha.shared.util.awaitResult
import coil3.disk.DiskCache
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.BufferedSink
import okio.Buffer
import okio.FileHandle
import okio.Sink
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.buffer
import okio.use
import kotlin.random.Random

/** A request for original bytes, independent of decoding size and metadata parsing. */
data class OriginalMediaRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** A nonzero token identifies one explicit reload operation. */
    val reloadToken: Long = 0,
    val allowNetwork: Boolean = true,
    /** False retains a file only while it has consumers. */
    val persist: Boolean = true,
    /**
     * A download asked for a thumbnail's place stops above this many bytes ([OriginalMediaOverLimit]); a stored original of
     * any size is still given. Such a request has a transfer of its own: the viewer never waits on one that may be refused.
     */
    val downloadLimitBytes: Long? = null
) {
    init {
        require(downloadLimitBytes == null || downloadLimitBytes > 0) { "Original media limit" }
        require(headers.keys.map { it.lowercase() }.distinct().size == headers.size) {
            "Duplicate original media header names"
        }
    }
    internal fun cacheKey(): String = buildString {
        append(url.length).append(':').append(url)
        headers.entries.sortedBy { it.key.lowercase() }.forEach { (name, value) ->
            append('|').append(name.lowercase()).append(':').append(value.length).append(':').append(value)
        }
    }.encodeUtf8().sha256().hex()
}

@Serializable
data class OriginalMediaInfo(
    val mimeType: String? = null,
    val sizeBytes: Long,
    val etag: String? = null,
    val resolvedUrl: String,
    val cacheable: Boolean = true
)

/** Streams one successful original into the supplied sink; it never owns that sink. */
fun interface OriginalMediaDownloader {
    suspend fun download(request: OriginalMediaRequest, sink: BufferedSink): OriginalMediaInfo
    /** Called only after successful response/header validation; unknown length is -1. */
    suspend fun download(request: OriginalMediaRequest, sink: BufferedSink, onHeaders: (OriginalMediaInfo) -> Unit): OriginalMediaInfo =
        download(request, sink).also(onHeaders)
    /** Optional migration of verified legacy original bytes, without any network request. */
    suspend fun downloadCached(request: OriginalMediaRequest, sink: BufferedSink): OriginalMediaInfo? = null

    /**
     * False only when [downloadCached] certainly has nothing for [request]. A
     * cache-only miss then ends without creating (and journaling) a cache entry.
     */
    suspend fun mayHaveCached(request: OriginalMediaRequest): Boolean = true

    /** Called after the failed file is discarded. At most two retries are allowed. */
    suspend fun retryAfter(retry: Int, failure: Throwable): Boolean = false
}

/**
 * Every call throws a [CancellationException] only when its own caller was cancelled. What the source itself dropped
 * (a clear, a close) is [OriginalMediaInvalidated].
 */
interface OriginalMediaSource {
    val cacheIdentity: String
    fun registerCacheImporter(importer: OriginalMediaCacheImporter): AutoCloseable? = null
    suspend fun acquire(request: OriginalMediaRequest): OriginalMediaStore.Lease
    suspend fun acquireForPlayback(request: OriginalMediaRequest): OriginalMediaPlayback =
        acquire(request).asPlayback(AppDispatchers.io)
    /** Byte-only consumers must not start metadata analysis as a side effect. */
    suspend fun acquireForExport(request: OriginalMediaRequest): OriginalMediaStore.Lease = acquire(request)
    suspend fun clear()
    suspend fun sizeBytes(): Long

    /**
     * Request URLs whose original was just stored persistently. A consumer that
     * asked cache-only and missed can wait for its URL instead of polling.
     */
    val persistedUrls: Flow<String> get() = emptyFlow()
}

/** Leases still open while a store waits to shut down. */
data class OriginalMediaShutdownReport(
    val liveEntries: Int,
    val playbackEntries: Int,
    val oldestAgeMillis: Long
)

/**
 * The store's own files cannot be used: the cache does not open, or a download cannot be written to it (a full disk).
 * The network was not at fault, so a consumer shows or saves the original without the cache. Told as a plain failure, no
 * picture could be shown on a full disk.
 */
class OriginalMediaCacheUnavailable(cause: Throwable) : IOException("Original media cache is unavailable", cause)

/**
 * A cache-only request (allowNetwork = false) found nothing. This is a normal
 * answer, not a transient network failure: it must never be retried or waited
 * on, and must not create a network client.
 */
class OriginalMediaNotCached : IOException("Original media is not cached")

/** The original is larger than its request allows ([OriginalMediaRequest.downloadLimitBytes]): asked again, it is the same. */
class OriginalMediaOverLimit : IOException("Original media is larger than this request allows")

/**
 * The original asked for was dropped while it was fetched (the image cache was cleared, or the store closed). The caller
 * was not cancelled, so this is a failure and never a [CancellationException]: told as a cancel, a save under way ended
 * without a word, as if the person had stopped it, and a ZIP or a whole thread stopped at the first such file.
 */
class OriginalMediaInvalidated(cause: Throwable? = null) :
    IOException("画像のキャッシュが消されたため、取得が途中で終わりました", cause)

/**
 * One owner for original downloads and files. Consumers share an in-flight job and obtain
 * independent leases on its bytes. A metadata consumer has no network client of its own.
 * The caller owns this store for the lifetime of its HTTP/cookie session.
 */
class OriginalMediaStore(
    /** A stable, non-secret credential/profile generation; do not reuse across sessions. */
    private val cacheNamespace: String,
    /** A dedicated cache owned exclusively by this store, opened off the UI thread. */
    private val createCache: suspend () -> DiskCache,
    private val downloader: OriginalMediaDownloader,
    private val dispatcher: CoroutineDispatcher = AppDispatchers.io,
    /**
     * How long an unfinished playback download keeps running after its last player let go.
     * A player that gave up (stall, error screen) and is retried joins the same transfer
     * instead of restarting from byte 0. Explicit reloads (a new token) still restart.
     */
    private val playbackLingerMillis: Long = DEFAULT_PLAYBACK_LINGER_MILLIS,
    /** Also told about each persisted URL; a session forwards it across store generations. */
    private val onPersisted: (String) -> Unit = {}
) : OriginalMediaSource, AutoCloseable {
    init { require(cacheNamespace.isNotBlank()) }
    override val cacheIdentity = cacheNamespace.encodeUtf8().sha256().hex()
    private val persistedUrlEvents = MutableSharedFlow<String>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val persistedUrls: Flow<String> = persistedUrlEvents.asSharedFlow()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val cleanupScope = CoroutineScope(NonCancellable + dispatcher)
    private val mutex = Mutex()
    private val closed = MutableStateFlow(false)
    private val shutdown = CompletableDeferred<Unit>()
    private val cache = scope.async(start = CoroutineStart.LAZY) {
        try { createCache() }
        catch (failure: CancellationException) { throw failure }
        catch (failure: Exception) { throw OriginalMediaCacheUnavailable(failure) }
    }
    private val active = mutableMapOf<String, Entry>()
    private val live = mutableSetOf<Entry>()
    private var generation = 0L
    private var cacheClosed = false
    private val json = Json { ignoreUnknownKeys = true }

    private class Entry(val key: String, val diskKey: String, val request: OriginalMediaRequest, val generation: Long) {
        val createdAt = kotlin.time.TimeSource.Monotonic.markNow()
        lateinit var job: Deferred<Asset>
        var users = 0
        var retired = false
        /** Retired because a reload with another token replaced it (not clear/close). */
        var superseded = false
        var finished = false
        var asset: Asset? = null
        val progress = MutableStateFlow(OriginalMediaReadState())
        var readHandle: FileHandle? = null
        val playbackRequested = MutableStateFlow(false)
        /** No users, but the download continues for [playbackLingerMillis] so a retry can join. */
        var lingering = false
        var lingerSerial = 0L
    }

    private class Asset(
        val snapshot: DiskCache.Snapshot,
        val disk: DiskCache,
        val info: OriginalMediaInfo,
        val identity: String,
        val fromCache: Boolean
    )

    @Serializable
    private data class Pointer(val revision: String, val reloadToken: Long, val info: OriginalMediaInfo)

    /** File handles must be released even when the caller's own coroutine is cancelled. */
    class Lease internal constructor(
        val file: Path,
        val fileSystem: FileSystem,
        val info: OriginalMediaInfo,
        /** Changes whenever a fresh response replaces the original. */
        val identity: String,
        val fromCache: Boolean,
        private val dispatcher: CoroutineDispatcher,
        private val release: () -> Unit,
        private val references: LeaseReferences = LeaseReferences(release)
    ) : AutoCloseable {
        private val closed = MutableStateFlow(false)

        /** Pin this exact revision for another consumer, without consulting URL/cache/network. */
        fun retain(): Lease {
            check(!closed.value) { "Original media lease is closed" }
            references.retain()
            return Lease(file, fileSystem, info, identity, fromCache, dispatcher, release, references)
        }

        /**
         * The whole file, or null when it is empty or over [maxBytes]. One array of the exact size, filled in pieces
         * through one open file, so its peak is the file's own size once. The one way to read a whole original:
         * [readAt] refuses more than [MAX_READ_BYTES] at once (OriginalWholeReadArchitectureTest).
         */
        suspend fun readWhole(maxBytes: Int): ByteArray? {
            if (info.sizeBytes !in 1..maxBytes.toLong()) return null
            return withContext(dispatcher) {
                check(!closed.value) { "Original media lease is closed" }
                val whole = ByteArray(info.sizeBytes.toInt())
                fileSystem.openReadOnly(file).use { handle -> fill(handle, 0L, whole) }
                whole
            }
        }

        /** Opens the file for this one read of a part, at most 2 MiB; a parser should use [withReader], a reader of the whole [readWhole]. */
        suspend fun readAt(offset: Long, length: Int): ByteArray = withContext(dispatcher) {
            check(!closed.value) { "Original media lease is closed" }
            fileSystem.openReadOnly(file).use { handle -> readFrom(handle, offset, length) }
        }

        /**
         * Runs [block] with a positional reader over one file handle opened for the
         * whole session. Metadata parsing issues thousands of small reads; opening
         * and closing the file for each one used up the parse's time budget.
         */
        suspend fun <T> withReader(block: suspend (readAt: suspend (Long, Int) -> ByteArray) -> T): T {
            check(!closed.value) { "Original media lease is closed" }
            val handle = checkNotNull(keepOpened<FileHandle>(close = { opened -> withContext(dispatcher) { closeReader(opened) } }) {
                withContext(dispatcher) { keep(fileSystem.openReadOnly(file)) }
            })
            try {
                return block { offset, length ->
                    check(!closed.value) { "Original media lease is closed" }
                    withContext(dispatcher) { readFrom(handle, offset, length) }
                }
            } finally {
                withContext(NonCancellable + dispatcher) { closeReader(handle) }
            }
        }

        private fun closeReader(handle: FileHandle) {
            try { handle.close() } catch (failure: IOException) {
                Logger.w("OriginalMediaStore", "Failed to close original media reader: ${failure.message}")
            }
        }

        private suspend fun readFrom(handle: FileHandle, offset: Long, length: Int): ByteArray {
            require(offset >= 0 && length in 0..MAX_READ_BYTES && offset <= Long.MAX_VALUE - length)
            if (offset >= info.sizeBytes || length == 0) return ByteArray(0)
            val result = ByteArray(minOf(length.toLong(), info.sizeBytes - offset).toInt())
            fill(handle, offset, result)
            return result
        }

        /** Fills [into] from [offset], looking for a cancel between pieces of at most [MAX_READ_BYTES]. */
        private suspend fun fill(handle: FileHandle, offset: Long, into: ByteArray) {
            var count = 0
            while (count < into.size) {
                currentCoroutineContext().ensureActive()
                val read = handle.read(offset + count, into, count, minOf(MAX_READ_BYTES, into.size - count))
                if (read <= 0) throw IOException("Original media ended before its recorded size")
                count += read
            }
        }

        override fun close() {
            if (closed.compareAndSet(expect = false, update = true)) references.close()
        }
    }

    internal class LeaseReferences(private val release: () -> Unit) {
        private val count = MutableStateFlow(1)
        fun retain() {
            while (true) {
                val previous = count.value
                check(previous > 0) { "Original media lease is closed" }
                if (count.compareAndSet(previous, previous + 1)) return
            }
        }
        fun close() {
            while (true) {
                val previous = count.value
                check(previous > 0)
                if (count.compareAndSet(previous, previous - 1)) {
                    if (previous == 1) release()
                    return
                }
            }
        }
    }

    private suspend fun join(request: OriginalMediaRequest, playback: Boolean): Entry {
        // Snapshot mutable caller-owned maps before computing the key or starting a job.
        val frozen = request.copy(headers = request.headers.toMap())
        val diskKey = frozen.cacheKey()
        // A cache-only metadata miss must never become the job an online display joins.
        val key = "$diskKey:${frozen.persist}:${frozen.allowNetwork}:${frozen.downloadLimitBytes}"
        val entry = mutex.withLock {
            check(!closed.value) { "Original media store is closed" }
            var current = active[key]
            if (current != null && frozen.reloadToken != 0L && current.request.reloadToken != frozen.reloadToken) {
                current.superseded = true
                retireLocked(current)
                current = null
            }
            // Cache-only consumers cannot join an operation that would start network traffic.
            // The key separates them already; another cache-only reader is safe to join,
            // since it only reads the disk (two of them used to fail each other).
            if (current != null && !frozen.allowNetwork && current.request.allowNetwork && current.asset == null) {
                throw IOException("Original media is not yet available offline")
            }
            (current ?: Entry(key, diskKey, frozen, generation).also { created ->
                created.job = scope.async(start = CoroutineStart.LAZY) { load(created) }
                // A lazy job cancelled before its body starts never enters load's finally.
                created.job.invokeOnCompletion { failure ->
                    // Told to players that were not cancelled themselves: a dropped download is a failure to them.
                    if (failure != null) created.progress.update { it.copy(failure = droppedOr(failure)) }
                    cleanupScope.launch {
                        mutex.withLock {
                            created.finished = true
                            disposeIfUnusedLocked(created)
                        }
                    }
                }
                active[key] = created
                live += created
            }).also { it.users++; it.lingering = false; if (playback) it.playbackRequested.value = true }
        }
        entry.job.start()
        return entry
    }

    override suspend fun acquireForPlayback(request: OriginalMediaRequest): OriginalMediaPlayback {
        val entry = join(request, playback = true)
        val allowPlaybackLinger = MutableStateFlow(true)
        val references = LeaseReferences { cleanupScope.launch { release(entry, allowPlaybackLinger.value) } }
        // No suspending return after ownership transfer: cancellation must not discard the lease.
        return SharedOriginalMediaPlayback(entry.progress, dispatcher, completedLease = {
            val asset = entry.job.awaitResult().getOrElse { throw droppedOr(it) }
            currentCoroutineContext().ensureActive()
            references.retain()
            Lease(asset.snapshot.data, asset.disk.fileSystem, asset.info, asset.identity, asset.fromCache,
                dispatcher, release = {}, references = references)
        }, references = references, onUnsupported = { allowPlaybackLinger.value = false })
    }

    override suspend fun acquire(request: OriginalMediaRequest): Lease {
        var attempt = request
        repeat(MAX_SUPERSEDED_REJOINS + 1) {
            acquireOnce(attempt)?.let { return it }
            // Another screen reloaded the same original while this caller waited.
            // Wait for that newer download instead of failing with its
            // cancellation, which Coil would leave as a permanent loading state.
            // Token 0 joins the running entry without retiring it again.
            attempt = attempt.copy(reloadToken = 0L)
        }
        throw IOException("Original media reload was superseded repeatedly")
    }

    /** Returns null when the joined entry was superseded by another reload. */
    private suspend fun acquireOnce(request: OriginalMediaRequest): Lease? {
        val entry = join(request, playback = false)
        try {
            val asset = entry.job.awaitResult().getOrElse { throw droppedOr(it) }
            currentCoroutineContext().ensureActive()
            mutex.withLock {
                if (entry.retired || closed.value) throw OriginalMediaInvalidated()
            }
            // Do not wrap this return in withContext: prompt cancellation on its return
            // could discard a newly created lease before the caller can close it.
            return Lease(asset.snapshot.data, asset.disk.fileSystem, asset.info, asset.identity, asset.fromCache, dispatcher, release = {
                cleanupScope.launch { release(entry) }
            })
        } catch (failure: Throwable) {
            cleanUpAfter(failure) { withContext(dispatcher) { release(entry) } }
            if (failure is OriginalMediaInvalidated && currentCoroutineContext().isActive && entry.superseded && !closed.value) {
                return null
            }
            throw failure
        }
    }

    private suspend fun load(entry: Entry): Asset {
        var pending: Asset? = null
        // Only a revision this load created and no pointer references may be deleted
        // on failure. A cached or committed original belongs to the cache: removing it
        // when a scrolled-away request was cancelled erased the user's stored original.
        var pendingOwned = false
        try {
            val disk = cache.await()
            mutex.withLock { ensureCurrentLocked(entry) }
            // Read with no lock, so one slow original does not hold up every other. A clear meanwhile is seen below, and what
            // was opened is let go there. The cache's own files are first opened here (its journal is made): a full disk
            // fails at this step.
            val cached = localWrite { readCached(disk, entry) }
            pending = (cached as? Cached.Found)?.asset
            pending = mutex.withLock {
                ensureCurrentLocked(entry)
                // Broken files are removed under the lock, looked at again there: another request may have replaced them.
                if (cached != Cached.Broken) pending else localWrite {
                    when (val again = readCached(disk, entry)) {
                        is Cached.Found -> again.asset
                        Cached.Missing -> null
                        Cached.Broken -> { disk.remove(pointerKey(entry.diskKey)); null }
                    }
                }
            }
            if (pending == null && !entry.request.allowNetwork && !downloader.mayHaveCached(entry.request)) {
                throw OriginalMediaNotCached()
            }
            if (pending == null) {
                var retries = 0
                while (pending == null) {
                    val revision = "asset-${Random.nextLong().toULong().toString(16)}-${Random.nextLong().toULong().toString(16)}"
                    val editor = localWrite { disk.openEditor(revision) ?: throw IOException("Cannot create original media cache entry") }
                    var downloading = true
                    try {
                        var fromLegacyCache = false
                        val rawSink = localWrite { disk.fileSystem.sink(editor.data) }
                        val readHandle = try { localWrite { disk.fileSystem.openOriginalMediaReadHandle(editor.data) } }
                        catch (failure: Throwable) { rawSink.close(); throw failure }
                        entry.readHandle = readHandle
                        entry.progress.value = OriginalMediaReadState(
                            read = readHandle::readOriginalMediaPrefix,
                            readInto = readHandle::readOriginalMediaPrefixInto
                        )
                        val streamingSink = object : Sink by rawSink {
                            override fun write(source: Buffer, byteCount: Long) {
                                localWrite {
                                    rawSink.write(source, byteCount)
                                    // Native Okio uses stdio buffering underneath Sink. Publish only
                                    // after fflush exposes bytes to the independently opened reader.
                                    rawSink.flush()
                                }
                                entry.progress.update { it.copy(availableBytes = it.availableBytes + byteCount) }
                            }
                        }
                        val downloaded = streamingSink.buffer().use {
                            (downloader.downloadCached(entry.request, it)?.also { fromLegacyCache = true } ?: run {
                                if (!entry.request.allowNetwork) throw OriginalMediaNotCached()
                                downloader.download(entry.request, it) { info -> entry.progress.update { state -> state.copy(info = info) } }
                            }).also { downloading = false }
                        }
                        val result = downloaded.copy(cacheable = downloaded.cacheable && entry.request.persist)
                        if (disk.fileSystem.metadata(editor.data).size != result.sizeBytes || result.sizeBytes <= 0) {
                            throw IOException("Original media size does not match the downloaded body")
                        }
                        disk.fileSystem.write(editor.metadata) { writeUtf8(json.encodeToString(result)) }
                        currentCoroutineContext().ensureActive()
                        val snapshot = editor.commitAndOpenSnapshot()
                            ?: throw IOException("Cannot retain the downloaded original")
                        pending = Asset(snapshot, disk, result, revision, fromCache = fromLegacyCache)
                        pendingOwned = true
                        mutex.withLock {
                            ensureCurrentLocked(entry)
                            if (!result.cacheable) {
                                // A caller disabling writes must not erase another
                                // consumer's persistent cache entry. Server no-store can.
                                if (!downloaded.cacheable) disk.remove(pointerKey(entry.diskKey))
                                return@withLock
                            }
                            val pointer = disk.openEditor(pointerKey(entry.diskKey))
                                ?: throw IOException("Cannot update the original media cache index")
                            try {
                                disk.fileSystem.write(pointer.data) {
                                    writeUtf8(json.encodeToString(Pointer(revision, entry.request.reloadToken, result)))
                                }
                                disk.fileSystem.write(pointer.metadata) { writeUtf8("original-media-v1") }
                                pointer.commit()
                                pendingOwned = false
                                persistedUrlEvents.tryEmit(entry.request.url)
                                onPersisted(entry.request.url)
                            } catch (failure: Throwable) {
                                pointer.abort()
                                throw failure
                            }
                        }
                    } catch (failure: Throwable) {
                        val _ = runCatching { editor.abort() }
                        val failedAsset = pending
                        val ownedRevision = failedAsset == null || pendingOwned
                        pending = null
                        pendingOwned = false
                        if (failedAsset != null) {
                            cleanupIo("close failed original media snapshot") { failedAsset.snapshot.close() }
                        }
                        // A revision already referenced by the committed pointer stays.
                        val discarded = !ownedRevision || cleanupIo("remove failed original media") { disk.remove(revision) }
                        // Keep the original failure and do not retry if its file could not be discarded.
                        if (!discarded || !downloading || failure is CancellationException || failure is OriginalMediaNotCached ||
                            failure is OriginalMediaCacheUnavailable ||
                            entry.playbackRequested.value || retries >= 2 || !downloader.retryAfter(retries++, failure)
                        ) {
                            // The body came whole and only its keeping failed: the store's files again, not the network.
                            if (!downloading && failure is IOException && failure !is OriginalMediaCacheUnavailable) {
                                throw OriginalMediaCacheUnavailable(failure)
                            }
                            throw failure
                        }
                        mutex.withLock {
                            // A player may have joined while retryAfter was suspended. Never splice a
                            // replacement HTTP response into bytes a decoder has already consumed.
                            if (entry.playbackRequested.value) throw failure
                            closeReadHandleLocked(entry)
                            entry.progress.value = OriginalMediaReadState()
                        }
                    }
                }
            }
            return mutex.withLock {
                ensureCurrentLocked(entry)
                requireNotNull(pending).also { asset ->
                    if (entry.readHandle == null) entry.readHandle = asset.disk.fileSystem.openOriginalMediaReadHandle(asset.snapshot.data)
                    val reader = requireNotNull(entry.readHandle)
                    entry.asset = asset
                    entry.progress.value = OriginalMediaReadState(
                        asset.info, asset.info.sizeBytes, true,
                        read = reader::readOriginalMediaPrefix,
                        readInto = reader::readOriginalMediaPrefixInto
                    )
                    pending = null
                    pendingOwned = false
                }
            }
        } finally {
            withContext(NonCancellable) {
                pending?.let {
                    cleanupIo("close pending original media snapshot") { it.snapshot.close() }
                    if (pendingOwned) cleanupIo("remove pending original media") { it.disk.remove(it.identity) }
                }
            }
        }
    }

    private sealed interface Cached {
        class Found(val asset: Asset) : Cached
        data object Missing : Cached

        /** The index names a file that is not the original it says. */
        data object Broken : Cached
    }

    private fun readCached(disk: DiskCache, entry: Entry): Cached {
        val pointer = disk.openSnapshot(pointerKey(entry.diskKey))?.use { snapshot ->
            runCatching {
                if ((disk.fileSystem.metadata(snapshot.data).size ?: Long.MAX_VALUE) > MAX_INDEX_BYTES) return@runCatching null
                json.decodeFromString<Pointer>(disk.fileSystem.read(snapshot.data) { readUtf8() })
            }.getOrNull()
        } ?: return Cached.Missing
        if (entry.request.reloadToken != 0L && pointer.reloadToken != entry.request.reloadToken) return Cached.Missing
        val snapshot = disk.openSnapshot(pointer.revision) ?: return Cached.Missing
        val valid = runCatching {
            pointer.info.cacheable && pointer.info.sizeBytes > 0 &&
                disk.fileSystem.metadata(snapshot.data).size == pointer.info.sizeBytes
        }.getOrDefault(false)
        if (!valid) {
            snapshot.close()
            disk.remove(pointer.revision) // this revision's own name: no other original has it
            return Cached.Broken
        }
        return Cached.Found(Asset(snapshot, disk, pointer.info, pointer.revision, fromCache = true))
    }

    /** [write] to the store's own files: its failure is the store's, never the network's. */
    private inline fun <T> localWrite(write: () -> T): T =
        try { write() } catch (failure: OriginalMediaCacheUnavailable) { throw failure } catch (failure: IOException) {
            throw OriginalMediaCacheUnavailable(failure)
        }

    /** What a caller that was not cancelled is told of [failure], the end of a download this store may have stopped. */
    private fun droppedOr(failure: Throwable): Throwable =
        if (failure is CancellationException) OriginalMediaInvalidated(failure) else failure

    /** Inside the download's own job only: a cancel there ends that job, and its waiters are told by [droppedOr]. */
    private fun ensureCurrentLocked(entry: Entry) {
        if (closed.value || entry.retired || entry.generation != generation || (entry.users == 0 && !entry.lingering)) {
            throw CancellationException("Original media request invalidated")
        }
    }

    private fun retireLocked(entry: Entry) {
        entry.retired = true
        entry.lingering = false
        if (active[entry.key] === entry) active.remove(entry.key)
        if (entry.asset == null) entry.job.cancel()
    }

    private suspend fun release(entry: Entry, allowPlaybackLinger: Boolean = true) = mutex.withLock {
        check(entry.users > 0)
        entry.users--
        if (entry.users == 0) {
            if (allowPlaybackLinger && shouldLingerLocked(entry)) lingerLocked(entry)
            else {
                retireLocked(entry)
                disposeIfUnusedLocked(entry)
            }
        }
    }

    private fun shouldLingerLocked(entry: Entry) = playbackLingerMillis > 0 && entry.playbackRequested.value &&
        entry.asset == null && !entry.finished && !entry.retired && !closed.value &&
        entry.generation == generation && active[entry.key] === entry

    private fun lingerLocked(entry: Entry) {
        entry.lingering = true
        val serial = ++entry.lingerSerial
        scope.launch {
            kotlinx.coroutines.delay(playbackLingerMillis)
            mutex.withLock {
                if (entry.lingering && entry.lingerSerial == serial && entry.users == 0) {
                    retireLocked(entry)
                    disposeIfUnusedLocked(entry)
                }
            }
        }
    }

    private fun disposeIfUnusedLocked(entry: Entry) {
        if (entry.users == 0 && entry.finished) {
            // A lingering download ended with nobody attached; later requests start afresh
            // (a committed original is then read back from the disk cache).
            if (entry.lingering) retireLocked(entry)
            closeReadHandleLocked(entry)
            val asset = entry.asset
            entry.asset = null
            if (asset != null) {
                cleanupIo("close original media snapshot") { asset.snapshot.close() }
                if (!asset.info.cacheable) {
                    cleanupIo("remove transient original media") { asset.disk.remove(asset.identity) }
                }
            }
            live.remove(entry)
        }
        finishShutdownLocked()
    }

    private fun closeReadHandleLocked(entry: Entry) {
        val handle = entry.readHandle ?: return
        // Detach before closing: a failed close must not leave an owned handle or be retried.
        entry.readHandle = null
        cleanupIo("close original media reader") { handle.close() }
    }

    private inline fun cleanupIo(operation: String, block: () -> Unit): Boolean =
        try {
            block()
            true
        } catch (failure: IOException) {
            // Cleanup runs in standalone coroutines; an I/O error must not crash the app
            // or prevent releasing the remaining resources and completing shutdown.
            Logger.e("OriginalMediaStore", "Failed to $operation", failure)
            false
        }

    /** Does not delete files pinned by a decoder until its lease is released. */
    override suspend fun clear() = withContext(dispatcher) {
        val disk = cache.await()
        mutex.withLock {
            check(!closed.value)
            generation++
            active.values.toList().forEach(::retireLocked)
            disk.clear()
        }
    }

    override suspend fun sizeBytes(): Long = withContext(dispatcher) { cache.await().size }

    override fun close() {
        if (!closed.compareAndSet(expect = false, update = true)) return
        cleanupScope.launch {
            mutex.withLock {
                generation++
                active.values.toList().forEach(::retireLocked)
                finishShutdownLocked()
            }
        }
    }

    /**
     * Closes and waits until every lease is returned. The wait is required: a
     * decoder may still read the files. [onStillWaiting] runs every
     * [reportIntervalMillis] so a long playback or export can be told apart
     * from a lease that is never returned.
     */
    suspend fun closeAndAwait(
        reportIntervalMillis: Long = DEFAULT_SHUTDOWN_REPORT_INTERVAL_MILLIS,
        onStillWaiting: suspend (OriginalMediaShutdownReport) -> Unit = {}
    ) {
        close()
        while (withTimeoutOrNull(reportIntervalMillis) { shutdown.await() } == null) {
            onStillWaiting(pendingShutdownReport())
        }
    }

    internal suspend fun pendingShutdownReport(): OriginalMediaShutdownReport = mutex.withLock {
        OriginalMediaShutdownReport(
            liveEntries = live.size,
            playbackEntries = live.count { it.playbackRequested.value },
            oldestAgeMillis = live.maxOfOrNull { it.createdAt.elapsedNow().inWholeMilliseconds } ?: 0L
        )
    }

    private fun finishShutdownLocked() {
        if (!closed.value || live.isNotEmpty() || cacheClosed) return
        cacheClosed = true
        cleanupScope.launch {
            try {
                // A cache whose start was cancelled has nothing to shut down (its cancel is not this clean-up's).
                // A cache that cannot shut down is left as it is: the store is closing either way (as before).
                // A cache that failed to start has nothing to shut down: its failure was the start's to tell.
                if (cache.isActive || cache.isCompleted) { val _ = cache.awaitResult().onSuccess { val _ = runCatching { it.shutdown() } } }
            } finally {
                scope.cancel()
                shutdown.complete(Unit)
            }
        }
    }

    private fun pointerKey(key: String) = "original-media-v1-$cacheIdentity-$key"

    companion object {
        internal const val DEFAULT_SHUTDOWN_REPORT_INTERVAL_MILLIS = 30_000L
        internal const val DEFAULT_PLAYBACK_LINGER_MILLIS = 60_000L
        private const val MAX_SUPERSEDED_REJOINS = 3
        private const val MAX_INDEX_BYTES = 32 * 1024
        private const val MAX_READ_BYTES = 2 * 1024 * 1024
    }
}
