package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import kotlin.time.Clock

internal const val ZIP_RESUME_DIRECTORY = "private/zip-resume"
private const val ZIP_RESUME_MANIFEST = "manifest.json"
private const val ZIP_RESUME_VERSION = 1
private const val ZIP_RESUME_MAX_AGE_MILLIS = 7L * 24 * 60 * 60 * 1000

/** One media already downloaded for this ZIP, kept for a save that is cut off and started again (R-1d). */
@Serializable
internal data class ZipResumeItem(
    val url: String,
    val storedName: String,
    val byteCount: Long,
    val file: String,
    /** CRC-32 of the bytes as they were downloaded; null in a manifest written before it was recorded. */
    val crc32: Long? = null
)

/** A kept file no longer holds what was downloaded (Phase 11 audit): it is removed and downloaded again next time. */
internal class ZipKeptMediaChangedException : IllegalStateException("保存の途中のファイルが変わっています")

/** Up to this many items every one is written to the manifest; beyond, only every [ZIP_RESUME_WRITE_EVERY]th. */
private const val ZIP_RESUME_WRITE_ALL_UNTIL = 64
private const val ZIP_RESUME_WRITE_EVERY = 16
private const val ZIP_RESUME_WRITE_INTERVAL_MILLIS = 2_000L

@Serializable
internal data class ZipResumeManifest(
    val version: Int = ZIP_RESUME_VERSION,
    /** The URL list (and how names are made) this manifest belongs to; any change starts over. */
    val listHash: String,
    val updatedAtMillis: Long,
    val items: List<ZipResumeItem> = emptyList()
)

private val zipResumeJson = Json { ignoreUnknownKeys = true }

/** Saves of the same ZIP run one after another. */
internal object ZipResumeLocks {
    private val guard = Mutex()
    private val locks = mutableMapOf<String, Mutex>()
    suspend fun lock(key: String): Mutex = guard.withLock { locks.getOrPut(key) { Mutex() } }
}

internal fun zipResumeListHash(urls: List<String>, useResponseMediaType: Boolean): String =
    (urls.joinToString("\n") + "\n" + useResponseMediaType).encodeUtf8().sha256().hex()

/**
 * R-1d: the media of one ZIP save, kept until the archive is written. A save cut off (cancelled, the app killed, a
 * failure writing the destination) leaves them with a manifest; the next save of the same thread and the same list uses
 * them instead of downloading again, so it finishes sooner and makes the same archive. Items that failed are not kept,
 * so they are tried again. While storage is low nothing more is kept (the save works as before).
 */
internal class ZipResumeSession private constructor(
    private val fileSystem: FileSystem,
    private val directory: String,
    private val listHash: String,
    done: List<ZipResumeItem>,
    private val storageLow: () -> Boolean
) {
    private val mutex = Mutex()
    private val items = done.toMutableList()
    private val byUrl = done.associateBy { it.url }

    fun finished(url: String): ZipResumeItem? = byUrl[url]

    /** A path to download [index] into that is kept for a later save, or null when storage is low. */
    fun keptPath(index: Int): String? {
        if (runCatching(storageLow).getOrDefault(true)) return null
        return "$directory/i$index-${kotlin.random.Random.nextLong().toULong()}.media"
    }

    private var unwritten = 0
    private var lastWriteMillis = 0L
    private var cleared = false

    /**
     * Notes a finished download. The whole manifest is written each time only for the first items: a thread with
     * thousands of media rewrote a growing file per item, hundreds of megabytes in all (Phase 11 audit). Later items
     * are written in groups; [flush] writes the rest when the save ends, and a killed process loses at most one
     * group, which is downloaded again. Throws when the manifest cannot be written.
     */
    suspend fun record(item: ZipResumeItem) = mutex.withLock {
        items += item
        unwritten += 1
        val now = Clock.System.now().toEpochMilliseconds()
        if (items.size <= ZIP_RESUME_WRITE_ALL_UNTIL || unwritten >= ZIP_RESUME_WRITE_EVERY ||
            now - lastWriteMillis >= ZIP_RESUME_WRITE_INTERVAL_MILLIS
        ) writeManifest().getOrThrow()
    }

    /** Takes [item] out again: its file was found changed and has been removed. */
    suspend fun forget(item: ZipResumeItem) = mutex.withLock {
        if (items.removeAll { it.url == item.url }) writeManifest()
    }

    /** Writes what [record] has not written yet. Called when the save ends without its archive. */
    suspend fun flush() = mutex.withLock {
        if (!cleared && unwritten > 0) writeManifest()
    }

    private suspend fun writeManifest(): Result<Unit> {
        val manifest = ZipResumeManifest(listHash = listHash, updatedAtMillis = Clock.System.now().toEpochMilliseconds(), items = items.toList())
        // A torn write is not a problem: an unreadable manifest only means starting over.
        return fileSystem.writeString("$directory/$ZIP_RESUME_MANIFEST", zipResumeJson.encodeToString(ZipResumeManifest.serializer(), manifest))
            .onSuccess {
                unwritten = 0
                lastWriteMillis = manifest.updatedAtMillis
            }
    }

    /** The archive is written: nothing is kept any more. */
    suspend fun clear() = mutex.withLock {
        cleared = true
        fileSystem.deleteRecursively(directory)
    }

    companion object {
        suspend fun open(
            fileSystem: FileSystem,
            key: String,
            listHash: String,
            storageLow: () -> Boolean = AutoSaveStoragePolicy::isStorageLow
        ): ZipResumeSession {
            val directory = "$ZIP_RESUME_DIRECTORY/$key"
            val manifest = runCatching {
                fileSystem.readString("$directory/$ZIP_RESUME_MANIFEST").getOrNull()
                    ?.let { zipResumeJson.decodeFromString(ZipResumeManifest.serializer(), it) }
            }.getOrNull()
            val usable = manifest?.takeIf { it.version == ZIP_RESUME_VERSION && it.listHash == listHash }
                ?.items.orEmpty()
                .filter { item ->
                    item.file.startsWith("$directory/") && fileSystem.exists(item.file) && fileSystem.getFileSize(item.file) == item.byteCount
                }
                .distinctBy { it.url }
            // Anything else in the folder (another list, a file whose manifest line was never written) goes.
            val keep = usable.map { it.file.substringAfterLast('/') }.toSet()
            fileSystem.createDirectory(directory).getOrThrow()
            fileSystem.listFiles(directory)
                .map { it.trim().trimEnd('/').substringAfterLast('/') }
                .filter { it.isNotBlank() && it !in keep && it != ZIP_RESUME_MANIFEST }
                .forEach { fileSystem.delete("$directory/$it") }
            // Always written, also for a new folder and for one whose items are all usable: the sweep tells a folder's
            // age by its manifest, so every folder a save works in has one from the start, dated now (Phase 11 audit).
            return ZipResumeSession(fileSystem, directory, listHash, usable, storageLow).also {
                it.mutex.withLock { it.writeManifest() }
            }
        }
    }
}

/**
 * Removes kept media no save will use: older than a week (a save never finished), or without a manifest that reads
 * (a save killed before its first one, or a torn write; the next save of that thread would start over anyway). Never
 * fails the caller. Run when a ZIP save starts and when the app starts, so media kept for a save that keeps failing
 * do not stay for good when no other ZIP is ever saved (Phase 11 audit B2).
 *
 * A folder a save is working in is left alone: its lock is only tried, never waited for (the sweep used to wait out
 * another thread's whole save and then delete that save's fresh progress), and the manifest is read under the lock.
 */
internal suspend fun sweepStaleZipResumeFolders(fileSystem: FileSystem, nowMillis: Long = Clock.System.now().toEpochMilliseconds()) {
    try {
        if (!fileSystem.exists(ZIP_RESUME_DIRECTORY)) return
        fileSystem.listFiles(ZIP_RESUME_DIRECTORY)
            .map { it.trim().trimEnd('/').substringAfterLast('/') }
            .filter { it.isNotBlank() }
            .forEach { key ->
                val directory = "$ZIP_RESUME_DIRECTORY/$key"
                val lock = ZipResumeLocks.lock(key)
                if (!lock.tryLock()) return@forEach
                try {
                    val updated = runCatching {
                        fileSystem.readString("$directory/$ZIP_RESUME_MANIFEST").getOrNull()
                            ?.let { zipResumeJson.decodeFromString(ZipResumeManifest.serializer(), it).updatedAtMillis }
                    }.getOrNull()
                    if (updated == null || nowMillis - updated > ZIP_RESUME_MAX_AGE_MILLIS) {
                        fileSystem.deleteRecursively(directory)
                    }
                } finally {
                    lock.unlock()
                }
            }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Logger.w("ImageZipSave", "Could not remove old resumable ZIP media: ${failure::class.simpleName}")
    }
}
