package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.util.cutText

// The text of a saved thread's record, kept within what this package's reader accepts: a save and an archive's import
// both write one.

/** A save's record as it is written: its text, its size, and whether it is cut short (the page, or its bodies to fit). */
internal data class ThreadSaveMetadataPayload(val payload: String, val size: Long, val isTruncated: Boolean)

private val THREAD_SAVE_METADATA_POST_HTML_LIMITS = intArrayOf(4_000, 2_000, 1_000, 400)
private const val THREAD_SAVE_METADATA_SIZE_TRUNCATION_REASON = "metadata size limit"

/**
 * The metadata payload, kept within what the reader accepts ([maxBytes], the 8 MB cap of
 * SavedThreadRepository). A thread that fit the parser limits could still produce a larger
 * file; it was written anyway and then could not be opened or recovered. Post bodies are cut
 * to shorter and shorter lengths until it fits (the save is then marked truncated), and a
 * payload that still does not fit fails the save with an explicit error.
 */
internal fun fitThreadSaveMetadataPayload(
    metadata: SavedThreadMetadata,
    baseTotalSize: Long,
    encodeMetadata: (SavedThreadMetadata) -> String,
    maxBytes: Long = MAX_SAVED_THREAD_METADATA_BYTES
): ThreadSaveMetadataPayload {
    var result = buildThreadSaveMetadataPayloadWithStableSize(metadata, baseTotalSize, encodeMetadata)
    var isTruncated = metadata.isTruncated
    for (limit in THREAD_SAVE_METADATA_POST_HTML_LIMITS) {
        if (result.second <= maxBytes) break
        val shortened = metadata.copy(
            posts = metadata.posts.map { post ->
                if (post.messageHtml.length > limit) post.copy(messageHtml = truncateSavedPostHtml(post.messageHtml, limit)) else post
            },
            isTruncated = true,
            truncationReason = listOfNotNull(
                metadata.truncationReason?.takeIf { it.isNotBlank() },
                THREAD_SAVE_METADATA_SIZE_TRUNCATION_REASON
            ).joinToString("; ")
        )
        result = buildThreadSaveMetadataPayloadWithStableSize(shortened, baseTotalSize, encodeMetadata)
        isTruncated = true
    }
    check(result.second <= maxBytes) {
        "Save aborted: thread metadata is too large to read back (${result.second} bytes > $maxBytes)"
    }
    return ThreadSaveMetadataPayload(result.first, result.second, isTruncated)
}

/** [html] cut to at most [maxChars], without a surrogate pair or a half-written tag at the end. */
private fun truncateSavedPostHtml(html: String, maxChars: Int): String {
    val cut = html.cutText(maxChars)
    val lastOpen = cut.lastIndexOf('<')
    return if (lastOpen > cut.lastIndexOf('>')) cut.substring(0, lastOpen) else cut
}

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

internal fun checkedThreadSaveSizeAdd(left: Long, right: Long): Long {
    require(left >= 0L && right >= 0L) { "Thread save sizes must be non-negative" }
    if (right > Long.MAX_VALUE - left) {
        throw IllegalStateException("Thread save size overflow")
    }
    return left + right
}
