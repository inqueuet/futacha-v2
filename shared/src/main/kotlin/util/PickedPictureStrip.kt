@file:MustUseReturnValues

package com.valoser.futacha.shared.util

/** A file name with a video extension (webm, mp4, mov, m4v). */
internal fun String.isVideoAttachmentName(): Boolean =
    substringAfterLast('.', missingDelimiterValue = "").lowercase() in setOf("webm", "mp4", "mov", "m4v")

/**
 * A picked picture with its location/EXIF data removed and its rotation applied, as futacha (its toggle on), ふたばー風
 * and ふたったー風 treat their first picture: handwriting passes as it is; a video loses only its location boxes
 * (S-2, [stripCompatVideoLocation]: MP4/MOV/M4V/3GP boxes, WebM place tags, no re-encoding); the limit is at least the file's
 * own size, so nothing is shrunk. [forceJpeg]: ふたばー風's 「JPG圧縮」.
 */
internal suspend fun stripCompatPickedPicture(image: ImageData, forceJpeg: Boolean = false): Result<ImageData> {
    // SanitizedAttachment step 2 (N3): handwriting is checked too - the app's own drawing comes back as it is.
    if (image.isHandwriting) return stripCompatLocationChecked(image)
    if (image.fileName.isVideoAttachmentName()) return stripCompatVideoChecked(image)
    return compressCompatPostImage(image, maxOf(image.bytes.size, 8 * 1024 * 1024), forceJpeg = forceJpeg, stripGifMetadata = true)
}
