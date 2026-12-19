package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.lruMap
import com.valoser.futacha.shared.model.SavedThreadMetadata

internal fun <K, V> createThreadSaveLruCache(maxSize: Int): MutableMap<K, V> = lruMap(maxSize)

internal fun buildThreadSaveMetadataPayloadWithStableSize(
    metadata: SavedThreadMetadata,
    baseTotalSize: Long,
    encodeMetadata: (SavedThreadMetadata) -> String
): Pair<String, Long> {
    require(baseTotalSize >= 0L) { "baseTotalSize must be non-negative" }
    var estimatedSize = 0L
    var payload = encodeMetadata(metadata.copy(totalSize = baseTotalSize))
    repeat(8) {
        val size = measureThreadSaveUtf8ByteLength(payload)
        if (size == estimatedSize) {
            return payload to size
        }
        estimatedSize = size
        payload = encodeMetadata(metadata.copy(totalSize = checkedThreadSaveSizeAdd(baseTotalSize, size)))
    }
    val finalSize = measureThreadSaveUtf8ByteLength(payload)
    return payload to finalSize
}

internal fun measureThreadSaveUtf8ByteLength(value: String): Long {
    var total = 0L
    var index = 0
    while (index < value.length) {
        val code = value[index].code
        val nextCode = value.getOrNull(index + 1)?.code
        val hasSurrogatePair =
            code in 0xD800..0xDBFF &&
                nextCode != null &&
                nextCode in 0xDC00..0xDFFF
        total += when {
            code <= 0x7F -> 1L
            code <= 0x7FF -> 2L
            hasSurrogatePair -> {
                index += 1
                4L
            }
            else -> 3L
        }
        index += 1
    }
    return total
}

internal fun buildThreadSaveMediaDownloadKey(
    url: String,
    requestType: ThreadSaveMediaRequestType
): String {
    return "${requestType.name}|${url.trim()}"
}

internal fun resolveThreadSaveFileName(
    url: String,
    extension: String,
    postId: String,
    timestampMillis: Long,
    replaceExtension: Boolean = false
): String {
    val candidate = url
        .substringBefore('#')
        .substringBefore('?')
        .substringAfterLast('/')
        .sanitizeThreadSaveFileNameCandidate()
        .takeIf { it.isNotBlank() }
    val safePostId = postId
        .sanitizeThreadSaveFileNameCandidate()
        .cutText(48)
        .ifBlank { "post" }
    val safeExtension = extension
        .sanitizeThreadSaveFileNameCandidate()
        .cutText(12)
        .ifBlank { "bin" }
    val fileName = candidate ?: "${safePostId}_${timestampMillis}.$safeExtension"
    val hasExtension = fileName.substringAfterLast('.', "").isNotBlank()
    return when {
        replaceExtension -> "${fileName.substringBeforeLast('.', fileName)}.$safeExtension"
        hasExtension -> fileName
        else -> "$fileName.$extension"
    }
}

private fun String.sanitizeThreadSaveFileNameCandidate(): String {
    return replace(THREAD_SAVE_INVALID_FILENAME_SEGMENT_REGEX, "_")
        .trim('.', '_', '-')
        .cutText(THREAD_SAVE_MAX_FILENAME_LENGTH)
}

private const val THREAD_SAVE_MAX_FILENAME_LENGTH = 96

private val THREAD_SAVE_INVALID_FILENAME_SEGMENT_REGEX = Regex("""[^A-Za-z0-9._-]""")

internal fun enforceThreadSaveBudget(
    totalSizeBytes: Long,
    startedAtMillis: Long,
    nowMillis: Long,
    maxTotalSizeBytes: Long,
    maxSaveDurationMs: Long
) {
    val elapsed = when {
        nowMillis <= startedAtMillis -> 0L
        startedAtMillis < 0L && nowMillis > Long.MAX_VALUE + startedAtMillis -> Long.MAX_VALUE
        else -> nowMillis - startedAtMillis
    }
    if (totalSizeBytes > maxTotalSizeBytes) {
        throw IllegalStateException(
            "Save aborted: total size exceeds limit (${totalSizeBytes / (1024 * 1024)}MB > ${maxTotalSizeBytes / (1024 * 1024)}MB)"
        )
    }
    if (elapsed > maxSaveDurationMs) {
        throw IllegalStateException(
            "Save aborted: exceeded time limit (${elapsed / 1000}s > ${maxSaveDurationMs / 1000}s)"
        )
    }
}

internal fun checkedThreadSaveSizeAdd(left: Long, right: Long): Long {
    require(left >= 0L && right >= 0L) { "Thread save sizes must be non-negative" }
    if (right > Long.MAX_VALUE - left) {
        throw IllegalStateException("Thread save size overflow")
    }
    return left + right
}
