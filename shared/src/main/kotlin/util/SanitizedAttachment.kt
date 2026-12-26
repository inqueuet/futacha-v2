@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.util.isVideoAttachmentName
import com.valoser.futacha.shared.util.compressCompatPostImage
import com.valoser.futacha.shared.util.ensureNoCompatLocationReporting
import com.valoser.futacha.shared.util.stripCompatLocationOnly
import com.valoser.futacha.shared.util.stripCompatPickedPicture
import com.valoser.futacha.shared.util.stripCompatVideoLocation

/** How a [SanitizedAttachment] was made (design 2: for logs and tests; the bytes say the rest). */
enum class AttachmentPolicy { LOCATION_ONLY, METADATA_DROPPED, VIDEO_LOCATION, REDRAWN_FOR_LOCATION, TEST_ONLY }

/**
 * SanitizedAttachment (docs/archive/v2-phase13-design-SanitizedAttachment.md 2): an attachment that went through a strip and
 * then the location check (owner 2026-12-07: no mode sends the place a picture or video was taken). Only the factories
 * below make one, and every factory but [forTest] ends with that check: what is left is stripped again in place,
 * redrawn, or the factory fails (the caller shows its path's existing message).
 *
 * What the type promises: no place the check finds (design 1-5 lists what it cannot find). What it does not: the bytes
 * array can still be written to, and a sender could build a request body by itself (design 2-3; Konsist watches that).
 *
 * equals/hashCode follow the [image] and the [policy], so data classes holding one compare as before (audit 10).
 */
class SanitizedAttachment private constructor(val image: ImageData, val policy: AttachmentPolicy) {
    val bytes: ByteArray get() = image.bytes
    val fileName: String get() = image.fileName
    val isHandwriting: Boolean get() = image.isHandwriting

    override fun equals(other: Any?): Boolean = other is SanitizedAttachment && image == other.image && policy == other.policy
    override fun hashCode(): Int = 31 * image.hashCode() + policy.hashCode()
    override fun toString(): String = "SanitizedAttachment(${image.fileName}, ${image.bytes.size} bytes, $policy)"

    /**
     * A [SanitizedAttachment] waiting in a temp file (owner 2026-12-07, external review 12-07: a multiple pick no longer
     * holds every picture in memory). Made only from a SanitizedAttachment ([of]); [read] gives back the same bytes,
     * name, handwriting flag and policy. The bytes are not checked again: they are the ones the factory checked, in the
     * app's own cache.
     */
    class Stashed private constructor(private val file: java.io.File, private val template: ImageData, private val policy: AttachmentPolicy) {
        val fileName: String get() = template.fileName
        val isHandwriting: Boolean get() = template.isHandwriting

        suspend fun read(): SanitizedAttachment = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            SanitizedAttachment(template.copy(bytes = file.readBytes()), policy)
        }

        @OffMainOnly
        fun discard() {
            val _ = runCatching { file.delete() }
        }

        override fun toString(): String = "SanitizedAttachment.Stashed($fileName, $policy)"

        internal companion object {
            /** Writes [attachment] to a new file in [directory] (IO). */
            suspend fun of(attachment: SanitizedAttachment, directory: java.io.File): Stashed =
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    directory.mkdirs()
                    val file = java.io.File.createTempFile("ready", ".bin", directory)
                    var written = false
                    try {
                        file.writeBytes(attachment.bytes)
                        written = true
                    } finally {
                        if (!written) { val _ = file.delete() }
                    }
                    Stashed(file, attachment.image.copy(bytes = ByteArray(0)), attachment.policy)
                }
        }
    }

    internal companion object {
        /** The location-only strip (としあき(仮), futacha's restored draft and its あいもげ pictures, handwriting). */
        suspend fun locationOnly(image: ImageData): Result<SanitizedAttachment> = resultCatching {
            compatStripHeadroomFailure(image.bytes)?.let { Result.failure(it) } ?: checked(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { stripCompatLocationOnly(image) }, AttachmentPolicy.LOCATION_ONLY, image)
        }

        /** A picked picture or video (futacha, ふたばー風, ふたったー風: the 2nd and 3rd pictures and あぷ小). */
        suspend fun picked(image: ImageData, forceJpeg: Boolean = false): Result<SanitizedAttachment> {
            val policy = when {
                image.isHandwriting -> AttachmentPolicy.LOCATION_ONLY
                image.fileName.isVideoAttachmentName() -> AttachmentPolicy.VIDEO_LOCATION
                else -> AttachmentPolicy.METADATA_DROPPED
            }
            return stripCompatPickedPicture(image, forceJpeg).fold({ checked(it, policy, image) }, { Result.failure(it) })
        }

        /** A video's location boxes (a picture named like a video loses its GPS in place). */
        suspend fun video(image: ImageData): Result<SanitizedAttachment> = resultCatching {
            compatStripHeadroomFailure(image.bytes)?.let { Result.failure(it) } ?: checked(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { stripCompatVideoLocation(image) }, AttachmentPolicy.VIDEO_LOCATION, image)
        }

        /**
         * [compressCompatPostImage]'s output (a redraw, or a PNG/WebP/GIF that fits with its extra chunks dropped). It
         * drops the handwriting flag as it does today (version 3's N6).
         */
        suspend fun metadataDropped(
            image: ImageData,
            maxBytes: Int,
            forceJpeg: Boolean = false,
            stripGifMetadata: Boolean = true,
        ): Result<SanitizedAttachment> =
            compressCompatPostImage(image, maxBytes, forceJpeg = forceJpeg, stripGifMetadata = stripGifMetadata)
                .fold({ checked(it, AttachmentPolicy.METADATA_DROPPED, image) }, { Result.failure(it) })

        /** Tests only: no strip, no check. Konsist fails a call from src/main (design 6). */
        fun forTest(image: ImageData, madeFrom: ImageData? = null): SanitizedAttachment =
            SanitizedAttachment(image, AttachmentPolicy.TEST_ONLY).also { if (madeFrom != null) rememberMadeFrom(image, madeFrom) }

        private suspend fun checked(image: ImageData, policy: AttachmentPolicy, from: ImageData): Result<SanitizedAttachment> =
            ensureNoCompatLocationReporting(image).map { (clean, redrawn) ->
                SanitizedAttachment(clean, if (redrawn) AttachmentPolicy.REDRAWN_FOR_LOCATION else policy).also { rememberMadeFrom(clean, from) }
            }

        private fun rememberMadeFrom(made: ImageData, from: ImageData) {
            if (made !== from) synchronized(pictureOrigins) { pictureOrigins[made] = originOfPicture(from) }
        }
    }
}

/**
 * Which picture each one the factories made came from, first in its line of copies: a stripped, compressed or converted
 * copy of a picked picture has new bytes and often the same name, and only this tells it from another picture of the
 * same name (あいもげ's 2nd and 3rd pictures go only with a copy of the first one they were picked with). Weak keys: an
 * entry goes with the picture it describes. The value is a mark, not the first picture itself: held here, its bytes (with
 * the place it was taken still in them) stayed in memory as long as any copy made from it.
 */
private val pictureOrigins = java.util.WeakHashMap<ImageData, PictureOrigin>()

/** Names one picked picture and every copy made of it; it holds nothing of the picture. Compared by identity. */
internal class PictureOrigin {
    /** [markOfPicture] of the kept file this picture was read back from, when a draft brought it back ([rememberReadBack]). */
    @Volatile var readBackAs: String? = null
}

/** The one mark of [image] and of what it was made from by [SanitizedAttachment]'s factories, through any number of copies. */
internal fun originOfPicture(image: ImageData): PictureOrigin =
    synchronized(pictureOrigins) { pictureOrigins.getOrPut(image) { PictureOrigin() } }

/**
 * A picture the app kept in a private file, back as an attachment: through the location check again. The kept bytes are
 * the checked ones, so it changes nothing, and the type's promise holds for what is brought back.
 */
internal suspend fun attachmentFromKeptFile(kept: ImageData): Result<SanitizedAttachment> =
    if (kept.fileName.isVideoAttachmentName()) SanitizedAttachment.video(kept) else SanitizedAttachment.locationOnly(kept)

/** Names a picture by its bytes (their number and SHA-256), the same in every process. Reads them all: not on the main thread. */
@OffMainOnly
internal fun markOfPicture(image: ImageData): String =
    "${image.bytes.size}-" + java.security.MessageDigest.getInstance("SHA-256").digest(image.bytes).joinToString("") { "%02x".format(it) }

/**
 * [image] was read back from a kept file: a form that draws it again (ふたばー風's 「JPG圧縮」) still shows the picture that was
 * kept, and the pictures kept beside it come back with it.
 */
internal suspend fun rememberReadBack(image: ImageData) {
    val mark = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { markOfPicture(image) }
    originOfPicture(image).readBackAs = mark
}
