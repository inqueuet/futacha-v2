@file:MustUseReturnValues

package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.ContentDigest
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.ProvenContent
import com.valoser.futacha.shared.util.ProvenContent.Companion.proveContent
import com.valoser.futacha.shared.util.getFileSizeOrUnknown
import com.valoser.futacha.shared.util.listFilesOrNothing
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import okio.ByteString.Companion.encodeUtf8

/** The records of the folder saves, one text file per folder saved into. */
internal const val SAVED_MEDIA_RECORDS_DIRECTORY = "private/saved-media"

/** Folders remembered; a forgotten one costs its next save a download of each picture, which is then compared. */
private const val SAVED_MEDIA_RECORDS_MAX_FOLDERS = 100

/** Some 170 bytes a picture, so far more than one thread has; a longer file starts over. */
private const val SAVED_MEDIA_RECORDS_MAX_BYTES = 1024L * 1024

/**
 * What the folder saves wrote for each picture's address: under which name, and the size and SHA-256 of what was
 * written. The next save of the folder skips a download only for a file it has read to its end and found to hold
 * exactly that ([provenCopy]). A file of the right name was taken for the picture before, whatever it held: another
 * picture whose address ends in the same name, a file cut off on the way, the person's own.
 *
 * One line is added for each picture saved, never a rewrite, so pictures saved at the same time do not wait for each
 * other; a line cut off by a kill names nothing that can be proven, and is passed over. The addresses are kept as
 * hashes only. Losing a record loses no file.
 */
internal class SavedMediaRecords(private val fileSystem: FileSystem, place: String) {
    private val path = "$SAVED_MEDIA_RECORDS_DIRECTORY/${hashOf(place)}.txt"

    /** The file an earlier save wrote for [mediaUrl], when it is still there and holds what was written; null otherwise. */
    suspend fun provenCopy(location: SaveLocation, mediaUrl: String): ProvenContent? {
        val key = hashOf(mediaUrl)
        // None yet, or not read now: the picture is downloaded and compared.
        val text = fileSystem.readStringWithin(path, SAVED_MEDIA_RECORDS_MAX_BYTES).getOrNull() ?: return null
        val fields = text.lineSequence().filter { it.startsWith("$key ") }.lastOrNull()?.split(' ', limit = 4) ?: return null
        val size = fields.getOrNull(1)?.toLongOrNull() ?: return null
        val sha256 = fields.getOrNull(2)?.takeIf { it.length == SHA256_HEX_LENGTH } ?: return null
        val savedAs = fields.getOrNull(3)?.takeIf { it.isNotEmpty() } ?: return null
        return fileSystem.proveContent(location, savedAs, ContentDigest.recorded(size, sha256))
    }

    /** Remembers [saved] as what [mediaUrl] was saved as. Never fails: without it the next save downloads it again. */
    suspend fun remember(mediaUrl: String, relativePath: String, saved: ContentDigest) {
        if ('\n' in relativePath || '\r' in relativePath) return
        runSuspendCatchingPreservingCancellation {
            val size = fileSystem.getFileSizeOrUnknown(path)
            if (size <= 0L) sweepOldSavedMediaRecords(fileSystem)
            if (size > SAVED_MEDIA_RECORDS_MAX_BYTES - 4096) fileSystem.delete(path).getOrThrow()
            // On a line of its own also after one that was cut off.
            fileSystem.appendBytes(path, "\n${hashOf(mediaUrl)} ${saved.size} ${saved.sha256} $relativePath\n".encodeToByteArray()).getOrThrow()
        }.onFailure { Logger.w("SavedMediaRecords", "A saved picture was not remembered: ${it.message}") }
    }

    private companion object {
        const val SHA256_HEX_LENGTH = 64
        fun hashOf(text: String): String = text.encodeUtf8().sha256().hex()
    }
}

/** Before a folder is remembered for the first time: the folders saved into longest ago go. */
internal suspend fun sweepOldSavedMediaRecords(fileSystem: FileSystem) {
    val paths = fileSystem.listFilesOrNothing(SAVED_MEDIA_RECORDS_DIRECTORY)
        .map { "$SAVED_MEDIA_RECORDS_DIRECTORY/${it.trim().trimEnd('/').substringAfterLast('/')}" }
    if (paths.size < SAVED_MEDIA_RECORDS_MAX_FOLDERS) return
    paths.map { it to (fileSystem.lastModifiedMillis(it) ?: 0L) }
        .sortedByDescending { it.second }
        .drop(SAVED_MEDIA_RECORDS_MAX_FOLDERS - 1)
        .forEach { (path, _) -> val _ = fileSystem.delete(path) } // one not removed goes at the next sweep
}
