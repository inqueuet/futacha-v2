@file:MustUseReturnValues

package com.valoser.futacha.shared.state.classicstore

import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.readBytesWithin
import kotlinx.datetime.format
import com.valoser.futacha.shared.util.DateText
import com.valoser.futacha.shared.util.fnv1a64
import com.valoser.futacha.shared.util.hex16
import com.valoser.futacha.shared.site.stableCompatHash
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant
import com.valoser.futacha.shared.util.POST_ATTACHMENT_MAX_BYTES
import com.valoser.futacha.shared.util.writeNewFile


internal fun classicDrawingFileName(
    timestampEpochMillis: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    val local = Instant.fromEpochMilliseconds(timestampEpochMillis)
        .toLocalDateTime(timeZone)
    return "drawing_" + local.format(DateText.COMPACT_SECOND) + ".png"
}

internal const val CLASSIC_POST_ATTACHMENT_DIRECTORY = "private/compat_post_attachments"
private val CLASSIC_POST_ATTACHMENT_FILE_NAME_REGEX = Regex("[^A-Za-z0-9._-]")
private val CLASSIC_POST_ATTACHMENT_EXTENSION_REGEX = Regex("[^A-Za-z0-9]")
private val CLASSIC_POST_ATTACHMENT_CONTAINER_REGEX = Regex("[0-9a-f]{16}(?:-[0-9a-f]{1,16})?")
private val CLASSIC_POST_ATTACHMENT_DOT_RUN_REGEX = Regex("\\.{2,}")

internal fun classicPostAttachmentLocator(
    tabKey: String,
    fileName: String,
    payloadHash: String = stableCompatHash(fileName)
): String {
    val sourceFileName = fileName
        .replace('\\', '/')
        .substringAfterLast('/')
    val extension = sourceFileName
        .substringAfterLast('.', missingDelimiterValue = "")
        .takeIf { sourceFileName.lastIndexOf('.') > 0 }
        ?.replace(CLASSIC_POST_ATTACHMENT_EXTENSION_REGEX, "")
        ?.cutText(12)
        .orEmpty()
    val sourceStem = if (extension.isNotEmpty()) sourceFileName.substringBeforeLast('.') else sourceFileName
    val sanitizedStem = sourceStem
        .replace(CLASSIC_POST_ATTACHMENT_FILE_NAME_REGEX, "_")
        .replace(CLASSIC_POST_ATTACHMENT_DOT_RUN_REGEX, "_")
        .trim('.', '_', '-')
        .ifBlank { "attachment" }
    val suffix = extension.takeIf { it.isNotEmpty() }?.let { ".$it" }.orEmpty()
    val hashPrefix = payloadHash.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }
        .cutText(16)
        .ifBlank { stableCompatHash(fileName) }
    val sanitizedFileName = sanitizedStem.cutText(96 - suffix.length) + suffix
    val container = "${stableCompatHash(tabKey)}-$hashPrefix"
    return "$CLASSIC_POST_ATTACHMENT_DIRECTORY/$container/$sanitizedFileName"
}

fun classicPostAttachmentContainer(locator: String): String? {
    val normalized = locator.replace('\\', '/')
    val parts = normalized.split('/')
    if (
        parts.size != 4 ||
        parts[0] != "private" ||
        parts[1] != "compat_post_attachments" ||
        !CLASSIC_POST_ATTACHMENT_CONTAINER_REGEX.matches(parts[2]) ||
        parts[3].isBlank() ||
        parts[3] == "." ||
        parts[3] == ".."
    ) return null
    return parts.take(3).joinToString("/")
}

internal fun isCompatPostAttachmentLocator(locator: String): Boolean =
    classicPostAttachmentContainer(locator) != null

internal fun classicPostAttachmentPayloadHash(bytes: ByteArray): String = fnv1a64(bytes).hex16()

internal suspend fun persistCompatPostAttachment(
    fileSystem: FileSystem,
    tabKey: String,
    attachment: ImageData,
    payloadHash: (ByteArray) -> String = ::classicPostAttachmentPayloadHash
): Result<String> = com.valoser.futacha.shared.util.resultCatching {
    val savedAt = Clock.System.now().toEpochMilliseconds()
    // The hash reads the whole attachment (up to about 8 MB) on every save: away from the caller, the screen's
    // thread (L54). [payloadHash] is replaced only by tests.
    val digest = withContext(AppDispatchers.parsing) { payloadHash(attachment.bytes) }
    val locator = classicPostAttachmentLocator(
        tabKey = tabKey,
        fileName = attachment.fileName,
        payloadHash = stableCompatHash("$savedAt:$digest")
    )
    return fileSystem.writeBytes(locator, attachment.bytes).map { locator }
}

/**
 * The reference drawing activity writes an additional PNG copy to the user
 * selected tree/path.  The draft still keeps the private attachment locator;
 * this copy is the visible file users expect from the "手書きファイルの保存先"
 * preference.  A failed external write must not discard the draft attachment.
 */
internal suspend fun persistCompatDrawingCopy(
    fileSystem: FileSystem,
    location: SaveLocation?,
    drawing: ImageData,
    timestampEpochMillis: Long
): Result<String>? {
    if (location == null) return null
    val fileName = classicDrawingFileName(timestampEpochMillis)
    val stem = fileName.removeSuffix(".png")
    // A new file, never over one that is there: two drawings of the same second (or an hour that repeats when the clock
    // goes back) used to share the name, and the later one took the earlier one's place.
    return com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
        fileSystem.writeNewFile(location, "", stem, "png", listOf(fileName) + (2..CLASSIC_DRAWING_NAME_TRIES).map { "$stem-$it.png" }) { sink ->
            sink.write(drawing.bytes, 0, drawing.bytes.size)
        }
    }
}

private const val CLASSIC_DRAWING_NAME_TRIES = 50

/**
 * A draft's kept attachment, read back for the post screen, or null. Gemini 12-07 M-06: it loses its place as a newly
 * picked one does - a draft kept by a version before S-1 still holds it, and the restored attachment is sent as read.
 */
internal suspend fun restoreCompatDraftAttachment(fileSystem: FileSystem, locator: String, isHandwriting: Boolean): com.valoser.futacha.shared.util.SanitizedAttachment? {
    val kept = loadCompatPostAttachment(fileSystem, locator).getOrNull()?.copy(isHandwriting = isHandwriting) ?: return null
    // SanitizedAttachment step 2: one whose place cannot be removed (not even by redrawing) is not restored, as one that
    // cannot be read.
    return com.valoser.futacha.shared.util.SanitizedAttachment.locationOnly(kept).getOrNull()
}

/** A draft's picture as read back. Only [Gone] lets go of it: one not read this time is still the person's picture. */
internal sealed interface KeptDraftPicture {
    data class Whole(val image: ImageData) : KeptDraftPicture
    /** No file is there (cleared with the temporary files). */
    data object Gone : KeptDraftPicture
    /** The file is there, or whether it is could not be told: the draft keeps it. */
    data class NotRead(val cause: Throwable) : KeptDraftPicture
}

internal suspend fun readKeptDraftPicture(fileSystem: FileSystem, locator: String): KeptDraftPicture =
    loadCompatPostAttachment(fileSystem, locator).fold(
        onSuccess = { KeptDraftPicture.Whole(it) },
        onFailure = { failure ->
            if (isCompatPostAttachmentLocator(locator) && fileSystem.presence(locator) == FilePresence.Missing) KeptDraftPicture.Gone
            else KeptDraftPicture.NotRead(failure)
        }
    )

internal suspend fun loadCompatPostAttachment(
    fileSystem: FileSystem,
    locator: String
): Result<ImageData> {
    if (!isCompatPostAttachmentLocator(locator)) {
        return Result.failure(IllegalArgumentException("Invalid compatibility attachment locator"))
    }
    // The read itself stops past the limit (ReadLimitExceededException). The size looked up first, and checked again
    // after, came from before the shared limited read; the look-up also turned a size that could not be read into a
    // failure to read the attachment.
    return fileSystem.readBytesWithin(locator, POST_ATTACHMENT_MAX_BYTES).map { bytes ->
        // The draft's row says whether it is a drawing; its reader sets it.
        ImageData(bytes = bytes, fileName = locator.substringAfterLast('/'), isHandwriting = false)
    }
}

@IgnorableReturnValue // clean-up of a file nothing points at any more; one left behind is swept with the drafts
internal suspend fun deleteCompatPostAttachment(
    fileSystem: FileSystem,
    locator: String,
    deleteContainer: Boolean = false
): Result<Unit> {
    if (!isCompatPostAttachmentLocator(locator)) {
        return Result.failure(IllegalArgumentException("Invalid compatibility attachment locator"))
    }
    return if (deleteContainer) {
        fileSystem.deleteRecursively(checkNotNull(classicPostAttachmentContainer(locator)))
    } else {
        fileSystem.delete(locator)
    }
}

/** Removes payloads whose draft/closed-tab ownership was permanently discarded. */
suspend fun cleanupCompatPostAttachmentLocators(
    fileSystem: FileSystem,
    candidateLocators: Set<String>,
    retainedLocators: Set<String>
): Result<Int> = runSuspendCatchingPreservingCancellation {
    val retained = retainedLocators.filterTo(mutableSetOf(), ::isCompatPostAttachmentLocator)
    val candidatesByContainer = candidateLocators
        .filter(::isCompatPostAttachmentLocator)
        .filterNot(retained::contains)
        .groupBy { checkNotNull(classicPostAttachmentContainer(it)) }
    var removed = 0
    candidatesByContainer.forEach { (container, candidates) ->
        val containerIsRetained = retained.any { classicPostAttachmentContainer(it) == container }
        if (!containerIsRetained) {
            fileSystem.deleteRecursively(container).getOrThrow()
            removed += candidates.size
        } else {
            candidates.forEach { locator ->
                fileSystem.delete(locator).getOrThrow()
                removed += 1
            }
        }
    }
    removed
}
