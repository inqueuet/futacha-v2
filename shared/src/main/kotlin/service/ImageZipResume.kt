@file:MustUseReturnValues

package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.inTurn
import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.listFilesOrNothing
import com.valoser.futacha.shared.util.getFileSizeOrUnknown
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.util.KeyedMutex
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
/**
 * One item per picture of a thread (a few thousand at most, some hundred bytes each): far below this. A larger one
 * reads as none, which only starts the download again (nothing saved is lost).
 */
private const val ZIP_RESUME_MANIFEST_MAX_BYTES = 16L * 1024L * 1024L
/** 2: one folder per thread, its items looked up by the picture's address (1 kept them for one list of one file name). */
private const val ZIP_RESUME_VERSION = 2
private const val ZIP_RESUME_MAX_AGE_MILLIS = 7L * 24 * 60 * 60 * 1000

/** One media already downloaded for this ZIP, kept for a save that is cut off and started again (R-1d). */
@Serializable
internal data class ZipResumeItem(
    val url: String,
    val storedName: String,
    val byteCount: Long,
    val file: String,
    /** CRC-32 of the bytes as they were downloaded; null in a manifest written before it was recorded. */
    val crc32: Long? = null,
    /** Whether [storedName] has the extension the answer told ("useResponseMediaType"), not the address's. */
    val typed: Boolean = false
)

/** A picture put into a ZIP that took its name: read back from there by the next ZIP of the thread, not downloaded. */
@Serializable
internal data class ZipArchivedItem(
    val url: String,
    val storedName: String,
    val typed: Boolean,
    /** Where the ZIP went ([zipPlaceKey]), and its name there. */
    val place: String,
    val archive: String,
    val entryName: String,
    val byteCount: Long,
    val crc32: Long
)

/** The folder a ZIP went into, as a key that says nothing of the folder itself. */
internal fun zipPlaceKey(location: SaveLocation): String = location.toString().encodeUtf8().sha256().hex()

/** A kept file no longer holds what was downloaded (Phase 11 audit): it is removed and downloaded again next time. */
internal class ZipKeptMediaChangedException : IllegalStateException("保存の途中のファイルが変わっています")

/** Up to this many items every one is written to the manifest; beyond, only every [ZIP_RESUME_WRITE_EVERY]th. */
private const val ZIP_RESUME_WRITE_ALL_UNTIL = 64
private const val ZIP_RESUME_WRITE_EVERY = 16
private const val ZIP_RESUME_WRITE_INTERVAL_MILLIS = 2_000L

@Serializable
internal data class ZipResumeManifest(
    val version: Int = ZIP_RESUME_VERSION,
    val updatedAtMillis: Long,
    /** Downloaded and not yet in a finished ZIP: files of this folder. */
    val items: List<ZipResumeItem> = emptyList(),
    /** In a finished ZIP of this thread. */
    val archived: List<ZipArchivedItem> = emptyList()
)

private val zipResumeJson = Json { ignoreUnknownKeys = true }

/** ZIP saves of the same thread run one after another. */
internal object ZipResumeLocks {
    private val locks = KeyedMutex<String>()
    suspend fun <T> withLock(key: String, block: suspend () -> T): T = locks.withLock(key, block)
    suspend fun <T> tryWithLock(key: String, block: suspend () -> T): KeyedMutex.TryLock<T> = locks.tryWithLock(key, block)
}

/**
 * The pictures of one thread's ZIP saves, by address. A save cut off (cancelled, the app killed, a failure writing the
 * destination) leaves what it downloaded with a manifest; a finished one leaves where in its ZIP each picture is. The next
 * ZIP of the thread takes both instead of downloading again, whatever its name and its list are: after a refresh brought
 * new pictures, after some failed, for a selection. (It was kept for the very same list under the same name, so one more
 * picture, a retry or a name with the time in it downloaded everything again.) Items that failed are not kept, so they are
 * tried again. While storage is low nothing more is kept (the save works as before).
 */
internal class ZipResumeSession private constructor(
    private val fileSystem: FileSystem,
    private val directory: String,
    done: List<ZipResumeItem>,
    earlier: List<ZipArchivedItem>,
    private val storageLow: () -> Boolean
) {
    // One read-change-write of the store at a time, on a queue: no lock is held over the disk (LockIoArchitectureTest).
    private val mutex = com.valoser.futacha.shared.util.WorkQueue("zip-resume", maxRequests = 1024) // one record per picture of a thread being saved
    private val items = done.toMutableList()
    // Live: a ZIP written a second time under another name uses what its first pass just downloaded.
    private val byUrl = java.util.concurrent.ConcurrentHashMap(done.associateBy { it.url })

    // Changed only in the queue; read once, before the downloads begin.
    private var archived = earlier

    /** The file kept for [url], when its name was made the way this save makes names. */
    fun finished(url: String, typed: Boolean): ZipResumeItem? = byUrl[url]?.takeIf { it.typed == typed }

    /** Where in the finished ZIPs of [place] the pictures of [urls] are that are not kept as files, by ZIP. */
    fun inEarlierZips(urls: Collection<String>, typed: Boolean, place: String): Map<String, List<ZipArchivedItem>> {
        val wanted = urls.filterTo(HashSet()) { finished(it, typed) == null }
        return archived.filter { it.url in wanted && it.typed == typed && it.place == place }.groupBy { it.archive }
    }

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
    suspend fun record(item: ZipResumeItem) = mutex.inTurn {
        // One line per picture: a picture kept with the other kind of name is taken over by this one.
        items.removeAll { it.url == item.url }
        items += item
        unwritten += 1
        val now = Clock.System.now().toEpochMilliseconds()
        if (items.size <= ZIP_RESUME_WRITE_ALL_UNTIL || unwritten >= ZIP_RESUME_WRITE_EVERY ||
            now - lastWriteMillis >= ZIP_RESUME_WRITE_INTERVAL_MILLIS
        ) writeManifest().getOrThrow()
        byUrl[item.url] = item
    }

    /** Takes [item] out again: its file was found changed and has been removed. */
    suspend fun forget(item: ZipResumeItem) = mutex.inTurn {
        byUrl.remove(item.url, item)
        // Not written: the next save reads the item, finds its file gone or changed, and fetches it again.
        if (items.removeAll { it.url == item.url }) writeManifest().onFailure { Logger.w("ImageZipResume", "Manifest not written: ${it.message}") }
    }

    /** Writes what [record] has not written yet. Called when the save ends without its archive. */
    suspend fun flush() = mutex.inTurn {
        // Not written: the next save fetches again what this one did not record (nothing is lost).
        if (!cleared && unwritten > 0) writeManifest().onFailure { Logger.w("ImageZipResume", "Manifest not written: ${it.message}") }
    }

    private suspend fun writeManifest(): Result<Unit> {
        val manifest = ZipResumeManifest(updatedAtMillis = Clock.System.now().toEpochMilliseconds(), items = items.toList(), archived = archived)
        // A torn write is not a problem: an unreadable manifest only means starting over.
        return fileSystem.writeString("$directory/$ZIP_RESUME_MANIFEST", zipResumeJson.encodeToString(ZipResumeManifest.serializer(), manifest))
            .onSuccess {
                unwritten = 0
                lastWriteMillis = manifest.updatedAtMillis
            }
    }

    /**
     * The ZIP is written: [put] says where each picture is in it, and their files here go (the ZIP holds them). Those of
     * other pictures of the thread stay for the save that wants them. The manifest is written first: a kill between the
     * two leaves files no line names, which the next [open] removes.
     */
    suspend fun archived(put: List<ZipArchivedItem>) = mutex.inTurn {
        cleared = true
        val urls = put.mapTo(HashSet()) { it.url }
        val done = items.filter { it.url in urls }
        items.removeAll(done.toSet())
        val replaced = put.mapTo(HashSet()) { it.place to it.archive }
        archived = archived.filter { it.url !in urls && (it.place to it.archive) !in replaced } + put
        // Not written: the old lines name files that are gone, which the next save passes over and downloads again.
        writeManifest().onFailure { Logger.w("ImageZipResume", "Manifest not written: ${it.message}") }
        done.forEach { item ->
            byUrl.remove(item.url, item)
            val _ = fileSystem.delete(item.file) // one not removed goes when the thread's next ZIP save begins
        }
    }

    companion object {
        suspend fun open(
            fileSystem: FileSystem,
            key: String,
            storageLow: () -> Boolean = AutoSaveStoragePolicy::isStorageLow
        ): ZipResumeSession {
            val directory = "$ZIP_RESUME_DIRECTORY/$key"
            val manifest = runSuspendCatchingPreservingCancellation {
                fileSystem.readStringWithin("$directory/$ZIP_RESUME_MANIFEST", ZIP_RESUME_MANIFEST_MAX_BYTES).getOrNull()
                    ?.let { zipResumeJson.decodeStored(ZipResumeManifest.serializer(), it) }
            }.getOrNull()
            val known = manifest?.takeIf { it.version == ZIP_RESUME_VERSION }
            val usable = known?.items.orEmpty()
                .filter { item ->
                    item.file.startsWith("$directory/") && fileSystem.exists(item.file) && fileSystem.getFileSizeOrUnknown(item.file) == item.byteCount
                }
                .distinctBy { it.url }
            // Anything else in the folder (a file whose manifest line was never written) goes.
            val keep = usable.map { it.file.substringAfterLast('/') }.toSet()
            fileSystem.createDirectory(directory).getOrThrow()
            // A sweep: a folder that cannot be listed removes nothing.
            fileSystem.listFilesOrNothing(directory)
                .map { it.trim().trimEnd('/').substringAfterLast('/') }
                .filter { it.isNotBlank() && it !in keep && it != ZIP_RESUME_MANIFEST }
                .forEach { fileSystem.delete("$directory/$it") }
            // Always written, also for a new folder and for one whose items are all usable: the sweep tells a folder's
            // age by its manifest, so every folder a save works in has one from the start, dated now (Phase 11 audit).
            return ZipResumeSession(fileSystem, directory, usable, known?.archived.orEmpty(), storageLow).also {
                // Not written: the sweep finds no manifest and removes the folder after its week (only progress is lost).
                it.mutex.inTurn { it.writeManifest() }.onFailure { failure -> Logger.w("ImageZipResume", "Manifest not written: ${failure.message}") }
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
                // A folder in use (Busy) is left for the next sweep.
                val _ = ZipResumeLocks.tryWithLock(key) {
                    val updated = runSuspendCatchingPreservingCancellation {
                        fileSystem.readStringWithin("$directory/$ZIP_RESUME_MANIFEST", ZIP_RESUME_MANIFEST_MAX_BYTES).getOrNull()
                            ?.let { zipResumeJson.decodeStored(ZipResumeManifest.serializer(), it).updatedAtMillis }
                    }.getOrNull()
                    if (updated == null || nowMillis - updated > ZIP_RESUME_MAX_AGE_MILLIS) {
                        fileSystem.deleteRecursively(directory)
                    }
                }
            }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Logger.w("ImageZipSave", "Could not remove old resumable ZIP media: ${failure::class.simpleName}")
    }
}
