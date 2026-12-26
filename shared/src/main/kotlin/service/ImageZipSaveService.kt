@file:MustUseReturnValues

package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.cleanUpBestEffort
import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.awaitResult
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.service.isSupportedMediaSaveSource
import com.valoser.futacha.shared.service.withMediaSaveSource
import com.valoser.futacha.shared.media.source.OriginalMediaSource
import com.valoser.futacha.shared.media.source.originalMediaSourceOrNull
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.util.MEDIA_BATCH_CONCURRENCY
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import com.valoser.futacha.shared.media.localMediaSavePath
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY

data class ImageZipSaveResult(
    val fileName: String,
    val savedItems: Int,
    val failedItems: Int,
    val byteSize: Long,
    val failedUrls: List<String> = emptyList()
)

/**
 * Writes a streaming ZIP without holding large media in memory. Entries use the
 * DEFLATE method with uncompressed (stored) blocks: STORED entries with a data
 * descriptor cannot be read by java.util.zip.ZipInputStream, while this keeps
 * the data uncompressed and the archive streamable.
 */
class ImageZipSaveService(
    private val httpClient: FutachaHttp,
    private val fileSystem: FileSystem,
    private val originalMediaSource: OriginalMediaSource? = httpClient.originalMediaSourceOrNull()
) {
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun save(
        mediaUrls: List<String>,
        boardId: String,
        threadId: String,
        baseSaveLocation: SaveLocation? = null,
        baseDirectory: String = MANUAL_SAVE_DIRECTORY,
        fileNameSuffix: String? = null,
        useResponseMediaType: Boolean = false,
        onProgress: (
            current: Int,
            total: Int,
            currentItem: String,
            currentItemBytes: Long,
            currentItemTotalBytes: Long
        ) -> Unit = { _, _, _, _, _ -> },
        /**
         * Runs once the ZIP took its name, before anything that can be cancelled: a cancel after that point still ends
         * the call with a cancellation (the way back to the caller's thread checks for it), so a caller that would say
         * "cancelled" says what this was told instead (saved). No default: each caller decides what a saved ZIP says.
         */
        whenWritten: (ImageZipSaveResult) -> Unit,
    ): Result<ImageZipSaveResult> = withContext(AppDispatchers.io) {
        try {
            sweepStaleZipStagingFiles(fileSystem)
            sweepStaleZipResumeFolders(fileSystem)
            val urls = mediaUrls.map(String::trim)
                .filter(::isSupportedMediaSaveSource)
                .distinct()
            require(urls.isNotEmpty()) { "保存するメディアがありません" }
            val suffix = fileNameSuffix?.let(::safeSegment)?.takeIf { it.isNotBlank() }
            val fileName = buildString {
                append(safeSegment(boardId)).append('_').append(safeSegment(threadId))
                if (suffix != null) append('_').append(suffix)
                append("_media.zip")
            }
            val destination = fileSystem.resolveSavedFile(baseSaveLocation ?: SaveLocation.Path(baseDirectory), fileName).getOrNull()
            require(urls.none { com.valoser.futacha.shared.media.localMediaSavePath(it) == destination }) {
                "元のファイルとZIP保存先が同じです"
            }
            // One ZIP save of this thread at a time. Its pictures are kept by thread and address, not by the ZIP's name
            // or list: every ZIP of the thread carries on from what the ones before it have.
            val stem = fileName.removeSuffix(".zip")
            val resumeKey = safeSegment(boardId) + "_" + safeSegment(threadId)
            ZipResumeLocks.withLock(resumeKey) {
            val resume = ZipResumeSession.open(fileSystem, resumeKey)
            var savedItems = 0
            var failedItems = 0
            val failedUrls = mutableListOf<String>()
            var byteSize = 0L
            val location = baseSaveLocation ?: SaveLocation.Path(baseDirectory).also {
                fileSystem.createDirectory(baseDirectory).getOrThrow()
            }
            val place = zipPlaceKey(location)
            takeFromEarlierZips(resume, urls, useResponseMediaType, location, place, onProgress)
            // Where each picture went in this ZIP, from its last writing.
            val put = mutableListOf<ZipArchivedItem>()
            // The file name is fixed per thread. A save made after media are gone from the server (or from a page cut
            // short) took the place of an archive that still held them: only one that holds everything may replace it
            // ([writeZipKeepingEarlier]). Written again under another name, the media just downloaded are used again.
            val fill: suspend (StreamingStoredZipWriter) -> Unit = { zip ->
                savedItems = 0
                failedItems = 0
                failedUrls.clear()
                put.clear()
                val usedNames = mutableSetOf<String>()
                val completed = java.util.concurrent.atomic.AtomicInteger(0)
                // R-1a: up to MEDIA_BATCH_CONCURRENCY downloads run ahead into their own staging files while the
                // archive takes the finished ones strictly in list order. A permit is taken in list order and
                // given back only once that entry is in the archive, so at most that many staging files exist.
                val launched = java.util.Collections.synchronizedList(mutableListOf<Deferred<StagedZipItem>>())
                var consumed = 0
                try {
                    coroutineScope {
                        val permits = Semaphore(MEDIA_BATCH_CONCURRENCY)
                        val pending = Channel<Deferred<StagedZipItem>>(Channel.UNLIMITED)
                        launch {
                            urls.forEachIndexed { index, url ->
                                permits.acquire()
                                val deferred = async { stageZipItem(index, url, urls.size, useResponseMediaType, completed, resume, onProgress) }
                                launched += deferred
                                pending.send(deferred)
                            }
                            pending.close()
                        }
                        for (index in urls.indices) {
                            val staged = pending.receive().await()
                            try {
                                when (staged) {
                                    is StagedZipItem.Failed -> {
                                        failedItems += 1
                                        failedUrls += staged.url
                                    }
                                    is StagedZipItem.Ready -> {
                                        // Once a validated entry starts, any local/sink failure aborts
                                        // the replacement archive; a truncated local entry is never published.
                                        val entryName = uniqueName(staged.storedName, usedNames)
                                        var entryCrc = 0L
                                        val written = fileSystem.readByteStream(staged.stagingPath) { source ->
                                            zip.writeEntry(entryName, MAX_ZIP_ENTRY_BYTES, verify = { size, crc32 ->
                                                check(size == staged.byteCount) { "ファイルを最後まで読み込めませんでした" }
                                                // A kept file is trusted by its content, not only its length: after a
                                                // crash with unsynced data the length can be right and the bytes not.
                                                val expected = staged.resumed?.crc32
                                                if (expected != null && expected != crc32) throw ZipKeptMediaChangedException()
                                                entryCrc = crc32
                                            }) {
                                                source.read(it, 0, it.size)
                                            }
                                        }
                                        val changed = generateSequence(written.exceptionOrNull()) { it.cause }
                                            .any { it is ZipKeptMediaChangedException }
                                        if (changed) {
                                            // Removed, so the next save downloads it again instead of failing the same way.
                                            withContext(kotlinx.coroutines.NonCancellable) {
                                                fileSystem.delete(staged.stagingPath)
                                                staged.resumed?.let { resume.forget(it) }
                                            }
                                        }
                                        val _ = written.getOrThrow()
                                        savedItems += 1
                                        put += ZipArchivedItem(urls[index], staged.storedName, useResponseMediaType, place, "",
                                            entryName, staged.byteCount, entryCrc)
                                    }
                                }
                            } finally {
                                if (staged is StagedZipItem.Ready && !staged.kept) {
                                    cleanUpBestEffort("a staged archive entry") { releaseStaging(staged.stagingPath) }
                                }
                                consumed = index + 1
                                permits.release()
                            }
                        }
                    }
                } catch (failure: Throwable) {
                    // Entries staged ahead of a failed archive are not in it; remove their staging files now.
                    cleanUpAfter(failure) {
                        launched.toList().drop(consumed).forEach { deferred ->
                            // awaitResult: a download the failed scope cancelled is only one with nothing to remove, not a cancel of this save.
                            val ready = deferred.awaitResult().getOrNull() as? StagedZipItem.Ready
                            if (ready != null && !ready.kept) releaseStaging(ready.stagingPath)
                        }
                    }
                    throw failure
                }
                require(savedItems > 0) { "メディアを保存できませんでした" }
            }
            // A re-save must not destroy the previous archive when this one fails or is cancelled midway.
            val savedPath = try {
                val written = fileSystem.writeZipKeepingEarlier(location, stem, writtenAnew = emptySet(), fill)
                byteSize = written.byteSize
                written.path
            } catch (failure: Throwable) {
                // Cut off or failed: what was downloaded and not yet noted in the manifest is noted now.
                cleanUpAfter(failure) { resume.flush() }
                throw failure
            }
            // The commit: told before the first point a cancel can end the call at.
            val saved = ImageZipSaveResult(savedPath, savedItems, failedItems, byteSize, failedUrls)
            whenWritten(saved)
            withContext(kotlinx.coroutines.NonCancellable) { resume.archived(put.map { it.copy(archive = savedPath) }) }
            Result.success(saved)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Result.failure(failure)
        }
    }

    /**
     * Reads the pictures of [urls] that finished ZIPs of this thread hold back into the kept files, so they are not
     * downloaded again. Only what is still there and holds exactly what was recorded is taken; a ZIP that is gone, was
     * changed or cannot be read leaves its pictures to the download. While storage is low nothing is read back.
     */
    private suspend fun takeFromEarlierZips(
        resume: ZipResumeSession, urls: List<String>, typed: Boolean, location: SaveLocation, place: String,
        onProgress: (Int, Int, String, Long, Long) -> Unit
    ) {
        for ((archive, inIt) in resume.inEarlierZips(urls, typed, place)) {
            val wanted = inIt.associateBy { it.entryName }
            var taken = 0
            // Not read to the end: what was taken by then stays, the rest is downloaded.
            fileSystem.readByteStream(location, archive) { source ->
                forEachStoredZipEntry(source) { name, content ->
                    coroutineContext.ensureActive()
                    val item = wanted[name] ?: return@forEachStoredZipEntry true
                    val path = resume.keptPath(taken) ?: return@forEachStoredZipEntry false
                    onProgress(0, urls.size, item.storedName, 0L, item.byteCount)
                    try {
                        fileSystem.writeByteStream(path) { kept -> content.copyTo(kept) }.getOrThrow()
                        if (content.size == item.byteCount && content.crc32 == item.crc32) {
                            resume.record(ZipResumeItem(item.url, item.storedName, item.byteCount, path, item.crc32, typed))
                        } else fileSystem.delete(path).getOrThrow()
                    } catch (failure: Throwable) {
                        cleanUpAfter(failure) { val _ = fileSystem.delete(path) }
                        throw failure
                    }
                    taken += 1
                    taken < wanted.size
                }
            }.onFailure {
                if (it is CancellationException) throw it
                com.valoser.futacha.shared.util.Logger.w("ImageZipSave", "An earlier ZIP was not read to its end: ${it::class.simpleName}")
            }
        }
    }

    private sealed interface StagedZipItem {
        /** [kept]: the file stays for a later save (R-1d) instead of being removed once in the archive. */
        class Ready(
            val stagingPath: String,
            val storedName: String,
            val byteCount: Long,
            val kept: Boolean = false,
            /** A file kept by an earlier save, with what it recorded about it. */
            val resumed: ZipResumeItem? = null
        ) : StagedZipItem
        class Failed(val url: String) : StagedZipItem
    }

    private suspend fun releaseStaging(path: String) {
        fileSystem.delete(path)
        ZipStaging.release(path)
    }

    /**
     * Downloads one media into its own staging file and checks it is complete. A source failure becomes
     * [StagedZipItem.Failed]; cancellation removes the staging file and propagates.
     */
    private suspend fun stageZipItem(
        index: Int,
        url: String,
        total: Int,
        useResponseMediaType: Boolean,
        completed: java.util.concurrent.atomic.AtomicInteger,
        resume: ZipResumeSession,
        onProgress: (Int, Int, String, Long, Long) -> Unit
    ): StagedZipItem {
        coroutineContext.ensureActive()
        val requestedName = safeMediaName(url, index)
        resume.finished(url, useResponseMediaType)?.let { done ->
            // Downloaded by an earlier save, or read back from its ZIP.
            onProgress(completed.incrementAndGet(), total, requestedName, done.byteCount, done.byteCount)
            return StagedZipItem.Ready(done.file, done.storedName, done.byteCount, kept = true, resumed = done)
        }
        onProgress(completed.get(), total, requestedName, 0L, 0L)
        var storedName = requestedName
        val keptPath = resume.keptPath(index)
        val stagingPath = keptPath ?: ZipStaging.newPath(index)
        var currentBytes = 0L
        var declaredSize = 0L
        val checksum = java.util.zip.CRC32()
        return try {
            if (keptPath == null) fileSystem.createDirectory(ZIP_STAGING_DIRECTORY).getOrThrow()
            withMediaSaveSource(httpClient, fileSystem, url, originalMediaSource) { source ->
                if (useResponseMediaType) {
                    val extension = requireNotNull(resolveNewsSavedMediaExtension(url, source.contentType))
                    storedName = "${requestedName.substringBeforeLast('.', requestedName)}.$extension"
                }
                require(source.declaredSize <= MAX_ZIP_ENTRY_BYTES) { "ファイルが大きすぎます" }
                declaredSize = source.declaredSize
                fileSystem.writeByteStream(stagingPath) { staged ->
                    val buffer = ByteArray(512 * 1024)
                    while (true) {
                        // Reads that give nothing are waited through and end with a failure (they went round for ever).
                        val read = withTimeoutOrNull(READ_IDLE_TIMEOUT_MILLIS) {
                            com.valoser.futacha.shared.util.readWaitingThroughEmptyReads { source.read(buffer) }
                        } ?: error("メディアの読み込みがタイムアウトしました")
                        if (read < 0) break
                        require(read.toLong() <= MAX_ZIP_ENTRY_BYTES - currentBytes) { "ファイルが大きすぎます" }
                        staged.write(buffer, 0, read)
                        checksum.update(buffer, 0, read)
                        currentBytes += read
                        onProgress(completed.get(), total, requestedName, currentBytes, declaredSize)
                    }
                    check(currentBytes > 0) { "メディアが空です" }
                    check(declaredSize <= 0 || currentBytes == declaredSize) {
                        "ファイルを最後まで読み込めませんでした"
                    }
                }.getOrThrow()
            }
            // A manifest that cannot be written (private storage full) must not throw away a download that succeeded
            // (Phase 11 audit): the file is used for this archive and only not kept for a later one.
            val kept = keptPath != null && try {
                resume.record(ZipResumeItem(url, storedName, currentBytes, keptPath, checksum.value, useResponseMediaType))
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            }
            onProgress(completed.incrementAndGet(), total, requestedName, currentBytes, declaredSize)
            StagedZipItem.Ready(stagingPath, storedName, currentBytes, kept = kept)
        } catch (cancelled: CancellationException) {
            cleanUpAfter(cancelled) { releaseStaging(stagingPath) }
            throw cancelled
        } catch (failure: Throwable) {
            cleanUpAfter(failure) { releaseStaging(stagingPath) }
            // Report the failure's completion too: with overlapping downloads no later callback may carry it.
            onProgress(completed.incrementAndGet(), total, requestedName, currentBytes, declaredSize)
            StagedZipItem.Failed(url)
        }
    }

    private fun safeSegment(value: String): String = value.replace(UNSAFE_FILE_NAME, "_")
        .trim('_').cutText(64).ifBlank { "thread" }

    private fun safeMediaName(url: String, index: Int): String {
        val raw = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
        return raw.replace(UNSAFE_FILE_NAME, "_").trim('_').cutText(120)
            .ifBlank { "image_${index + 1}.bin" }
    }

    private fun uniqueName(name: String, used: MutableSet<String>): String {
        if (used.add(name)) return name
        val stem = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "").let { if (it.isBlank()) "" else ".$it" }
        var suffix = 1
        while (!used.add("$stem($suffix)$extension")) suffix += 1
        return "$stem($suffix)$extension"
    }

    private companion object {
        val UNSAFE_FILE_NAME = Regex("[^A-Za-z0-9._-]")
        const val MAX_ZIP_ENTRY_BYTES = 512L * 1024L * 1024L
        const val READ_IDLE_TIMEOUT_MILLIS = 30_000L
    }
}

internal const val ZIP_STAGING_DIRECTORY = "private/zip-staging"

/**
 * Staged entries are deleted in `finally`, but a force-killed save leaves its
 * file (up to 512MB) behind. Names carry the creation time so a later save can
 * tell leftovers of an earlier process from files this process still writes.
 */
private object ZipStaging {
    val processStartEpochMillis: Long = Clock.System.now().toEpochMilliseconds()
    val mutex = Mutex()
    val active = mutableSetOf<String>()

    suspend fun newPath(index: Int): String {
        // Never before this process started, even with the clock set back: the sweep then never takes a file of this
        // process for a leftover, whatever it read of [active].
        val now = maxOf(Clock.System.now().toEpochMilliseconds(), processStartEpochMillis)
        val path = "$ZIP_STAGING_DIRECTORY/t$now-${kotlin.random.Random.nextLong().toULong()}-$index.media"
        mutex.withLock { active += path.substringAfterLast('/') }
        return path
    }

    suspend fun release(path: String) {
        mutex.withLock { active -= path.substringAfterLast('/') }
    }
}

/**
 * Whether [name] in the staging folder is a leftover: not written by a live save
 * of this process and created before it started (or in the older unstamped format).
 */
internal fun isStaleZipStagingFile(name: String, processStartEpochMillis: Long, active: Set<String>): Boolean {
    if (name.isBlank() || name in active) return false
    if (!name.startsWith("t")) return true
    val stamp = name.substring(1).substringBefore('-').toLongOrNull() ?: return true
    return stamp < processStartEpochMillis
}

/** Removes staged entries left by a save that was killed; never fails the caller. */
internal suspend fun sweepStaleZipStagingFiles(fileSystem: FileSystem) {
    try {
        // The live names are copied under the lock (memory only); the folder is listed and cleaned outside it (no disk
        // under a lock: LockIoArchitectureTest). A name made after the copy is stamped after this process started, so
        // it is never a leftover.
        val active = ZipStaging.mutex.withLock { ZipStaging.active.toSet() }
        fileSystem.listFiles(ZIP_STAGING_DIRECTORY)
            .map { it.trim().trimEnd('/').substringAfterLast('/') }
            .filter { isStaleZipStagingFile(it, ZipStaging.processStartEpochMillis, active) }
            .forEach { val _ = fileSystem.delete("$ZIP_STAGING_DIRECTORY/$it") } // one not removed goes at the next sweep
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        // A failed sweep only delays reclaiming space; the save itself proceeds.
        com.valoser.futacha.shared.util.Logger.w("ImageZipSave", "Could not remove stale staging files: ${failure.message}")
    }
}

private data class StoredZipEntry(
    val name: ByteArray,
    val crc: Long,
    val compressedSize: Long,
    val size: Long,
    val localOffset: Long
)

/** The entry's source failed; its bytes were closed off but it is not listed in the archive. */
internal class ZipEntrySkippedException(cause: Throwable) : Exception(cause.message, cause)

internal class StreamingStoredZipWriter(
    private val sink: com.valoser.futacha.shared.util.FileWriteSink
) {
    private val entries = mutableListOf<StoredZipEntry>()
    private var written = 0L
    private val block = ByteArray(MAX_STORED_BLOCK_BYTES)
    private var blockLength = 0

    /**
     * Streams one entry. When [read] or [verify] fails, the deflate stream and
     * data descriptor are still completed (so streaming readers can step over
     * it) but the entry is left out of the central directory and
     * [ZipEntrySkippedException] is thrown. Sink failures propagate as is.
     * [verify] has no default: a source that ends early reads as a whole one, so
     * each caller says what the file must hold.
     */
    suspend fun writeEntry(
        name: String,
        maxEntryBytes: Long,
        verify: (size: Long, crc32: Long) -> Unit,
        read: suspend (ByteArray) -> Int
    ): Long {
        val nameBytes = name.encodeToByteArray()
        require(nameBytes.size <= 0xffff) { "ファイル名が長すぎます" }
        require(written <= UINT_MAX) { "ZIPサイズが4GBを超えています" }
        val offset = written
        writeInt(LOCAL_HEADER_SIGNATURE)
        writeShort(20)
        writeShort(DATA_DESCRIPTOR_FLAG)
        writeShort(DEFLATED_METHOD)
        writeShort(0); writeShort(0)
        writeInt(0); writeInt(0); writeInt(0)
        writeShort(nameBytes.size); writeShort(0)
        write(nameBytes)

        val dataStart = written
        val buffer = ByteArray(512 * 1024)
        var size = 0L
        val crc = java.util.zip.CRC32()
        var failure: Throwable? = null
        blockLength = 0
        while (true) {
            val count = try {
                // Reads that give nothing are waited through and end with a failure (they went round for ever).
                com.valoser.futacha.shared.util.readWaitingThroughEmptyReads { read(buffer) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (sourceFailure: Throwable) {
                failure = sourceFailure
                break
            }
            if (count == -1) break
            if (size + count > maxEntryBytes.coerceAtMost(UINT_MAX)) {
                failure = IllegalArgumentException("ZIP内のファイルが上限を超えています")
                break
            }
            size += count
            crc.update(buffer, 0, count)
            appendToBlocks(buffer, count)
        }
        writeStoredBlock(final = true)
        val compressedSize = written - dataStart
        val finalCrc = crc.value
        writeInt(DATA_DESCRIPTOR_SIGNATURE)
        writeInt(finalCrc)
        writeInt(compressedSize)
        writeInt(size)
        if (failure == null) {
            failure = runCatching { verify(size, finalCrc) }.exceptionOrNull()
        }
        failure?.let { throw ZipEntrySkippedException(it) }
        entries += StoredZipEntry(nameBytes, finalCrc, compressedSize, size, offset)
        return size
    }

    /** The files put in so far and what each holds. */
    fun contents(): Map<String, ZipEntryContent> = entries.associate { it.name.decodeToString() to ZipEntryContent(it.size, it.crc) }

    private suspend fun appendToBlocks(bytes: ByteArray, length: Int) {
        var position = 0
        while (position < length) {
            val chunk = minOf(length - position, MAX_STORED_BLOCK_BYTES - blockLength)
            bytes.copyInto(block, blockLength, position, position + chunk)
            blockLength += chunk
            position += chunk
            if (blockLength == MAX_STORED_BLOCK_BYTES) writeStoredBlock(final = false)
        }
    }

    /** RFC 1951 non-compressed block: BFINAL/BTYPE=00 byte, LEN, NLEN, data. */
    private suspend fun writeStoredBlock(final: Boolean) {
        write(byteArrayOf(if (final) 1 else 0))
        writeShort(blockLength)
        writeShort(blockLength.inv() and 0xffff)
        if (blockLength > 0) {
            sink.write(block, 0, blockLength)
            written += blockLength
        }
        blockLength = 0
    }

    suspend fun finish(): Long {
        require(entries.size <= 0xffff) { "ZIP内のファイル数が多すぎます" }
        val centralOffset = written
        entries.forEach { entry ->
            writeInt(CENTRAL_HEADER_SIGNATURE)
            writeShort(20); writeShort(20)
            writeShort(DATA_DESCRIPTOR_FLAG); writeShort(DEFLATED_METHOD)
            writeShort(0); writeShort(0)
            writeInt(entry.crc); writeInt(entry.compressedSize); writeInt(entry.size)
            writeShort(entry.name.size); writeShort(0); writeShort(0)
            writeShort(0); writeShort(0); writeInt(0)
            writeInt(entry.localOffset)
            write(entry.name)
        }
        val centralSize = written - centralOffset
        require(written <= UINT_MAX && centralSize <= UINT_MAX && centralOffset <= UINT_MAX) {
            "ZIPサイズが4GBを超えています"
        }
        writeInt(END_SIGNATURE)
        writeShort(0); writeShort(0)
        writeShort(entries.size); writeShort(entries.size)
        writeInt(centralSize); writeInt(centralOffset); writeShort(0)
        return written
    }

    private suspend fun write(bytes: ByteArray) {
        sink.write(bytes)
        written += bytes.size
    }

    private suspend fun writeShort(value: Int) = write(
        byteArrayOf((value and 0xff).toByte(), ((value ushr 8) and 0xff).toByte())
    )

    private suspend fun writeInt(value: Long) = write(
        byteArrayOf(
            (value and 0xff).toByte(),
            ((value ushr 8) and 0xff).toByte(),
            ((value ushr 16) and 0xff).toByte(),
            ((value ushr 24) and 0xff).toByte()
        )
    )

    private companion object {
        const val LOCAL_HEADER_SIGNATURE = 0x04034b50L
        const val CENTRAL_HEADER_SIGNATURE = 0x02014b50L
        const val DATA_DESCRIPTOR_SIGNATURE = 0x08074b50L
        const val END_SIGNATURE = 0x06054b50L
        const val DATA_DESCRIPTOR_FLAG = 0x0008
        const val DEFLATED_METHOD = 8
        const val MAX_STORED_BLOCK_BYTES = 0xffff
        const val UINT_MAX = 0xffffffffL
    }
}
