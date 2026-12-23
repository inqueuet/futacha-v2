package com.valoser.futacha.shared.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The app cache's folder for pictures picked several at once (not backed up; swept by [PickedPicture.sweep]). */
internal const val PICKED_PICTURES_DIRECTORY = "picked_pictures"

/** A file left there longer than this belongs to no pick still running (a pick that was killed or dropped). */
internal const val PICKED_PICTURE_STALE_MILLIS: Long = 60L * 60L * 1000L

/**
 * A picture picked several at once, waiting in a temp file (owner 2026-12-07, external review 12-07: up to 10 pictures
 * of 32 MB each were held in memory together). The multiple picker writes each picture here as soon as it is read, and
 * the pick reads them back one at a time ([read]) while it attaches, prepares and uploads them, then [discard]s them.
 *
 * What it holds is what the user picked, before any strip: it is an [ImageData] again when read, and goes through a
 * [SanitizedAttachment] factory like any other pick.
 */
class PickedPicture private constructor(private val file: File, private val template: ImageData) {
    val fileName: String get() = template.fileName
    val isHandwriting: Boolean get() = template.isHandwriting

    /** Where it waits: what the pick prepares from it can wait there too ([SanitizedAttachment.Stashed]). */
    internal val directory: File get() = file.parentFile ?: file.absoluteFile.parentFile

    /** The picture's bytes, read from its file (IO). Fails if the file is gone. */
    suspend fun read(): ImageData = withContext(Dispatchers.IO) { template.copy(bytes = file.readBytes()) }

    /** Deletes its file; reading it afterwards fails. */
    @OffMainOnly
    fun discard() {
        val _ = runCatching { file.delete() }
    }

    override fun toString(): String = "PickedPicture($fileName)"

    internal companion object {
        /** Writes [image] to a new file in [directory] (IO); only the returned holder keeps the name. */
        suspend fun stage(directory: File, image: ImageData): PickedPicture = withContext(Dispatchers.IO) {
            directory.mkdirs()
            val file = File.createTempFile("pick", ".bin", directory)
            var written = false
            try {
                file.writeBytes(image.bytes)
                written = true
            } finally {
                if (!written) { val _ = file.delete() }
            }
            PickedPicture(file, image.copy(bytes = ByteArray(0)))
        }

        /** Deletes files older than [maxAgeMillis] in [directory] (left by a pick that never finished). */
        fun sweep(directory: File, nowMillis: Long = System.currentTimeMillis(), maxAgeMillis: Long = PICKED_PICTURE_STALE_MILLIS): Int {
            val stale = directory.listFiles()?.filter { it.isFile && nowMillis - it.lastModified() > maxAgeMillis }.orEmpty()
            return stale.count { runCatching { it.delete() }.getOrDefault(false) }
        }
    }
}
