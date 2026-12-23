package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.cutTextEnd
import com.valoser.futacha.shared.util.KeyedMutex
import com.valoser.futacha.shared.util.fnv1a64OfUtf16Units
import com.valoser.futacha.shared.model.SaveLocation
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock


private const val STORAGE_KEY_DELIMITER = "__"
private val INVALID_STORAGE_SEGMENT_REGEX = Regex("""[^A-Za-z0-9._-]""")
private val INVALID_COMPAT_MANUAL_FOLDER_REGEX = Regex("""[\\/:*?\"<>|\u0000-\u001F]""")
private const val STORAGE_SEGMENT_MAX_LENGTH = 80
private const val STORAGE_HASH_SUFFIX_LENGTH = 8

/** The folders this coroutine writes a save into, and holds the locks of ([ThreadStorageLockRegistry.withFolderOfASave]). */
private class FoldersOfASave(val keys: Set<String>) : AbstractCoroutineContextElement(FoldersOfASave) {
    companion object : CoroutineContext.Key<FoldersOfASave>
}

/**
 * Serializes per-thread storage mutations across save/delete flows.
 * This prevents concurrent writes and recursive deletions from corrupting saved data.
 */
object ThreadStorageLockRegistry {
    private val locks = KeyedMutex<String>()

    suspend fun <T> withStorageLock(storageId: String, block: suspend () -> T): T {
        val key = keyOf(storageId)
        return if (heldByThisSave(key)) block() else locks.withLock(key, block)
    }

    suspend fun <T> withStorageLockOrNull(
        storageId: String,
        waitTimeoutMillis: Long,
        block: suspend () -> T
    ): T? {
        val key = keyOf(storageId)
        return if (heldByThisSave(key)) block() else locks.withLockOrNull(key, waitTimeoutMillis, block)
    }

    /** [withFolderOfASave] waiting as long as it takes (an auto-save, which runs under a time limit of its own). */
    suspend fun <T> withFolderOfAnAutoSave(storageId: String, block: suspend () -> T): T {
        val key = keyOf(storageId)
        if (heldByThisSave(key)) return block()
        val held = currentCoroutineContext()[FoldersOfASave]?.keys.orEmpty() + key
        return locks.withLock(key) { withContext(FoldersOfASave(held)) { block() } }
    }

    /**
     * Runs a save into the folder of [storageId] holding its lock, null when it could not be had within
     * [waitTimeoutMillis]. What the save calls (its commit writes the index, and a save refused there removes its own
     * folder) asks for the same lock again and goes on under this one instead of waiting for itself. As with any
     * `withContext`, a cancel that comes while [block] runs is thrown when it ends, whatever it answered.
     */
    suspend fun <T : Any> withFolderOfASave(storageId: String, waitTimeoutMillis: Long, block: suspend () -> T): T? {
        val key = keyOf(storageId)
        if (heldByThisSave(key)) return block()
        val held = currentCoroutineContext()[FoldersOfASave]?.keys.orEmpty() + key
        return locks.withLockOrNull(key, waitTimeoutMillis) { withContext(FoldersOfASave(held)) { block() } }
    }

    private fun keyOf(storageId: String): String = storageId.trim().ifBlank { "thread" }

    private suspend fun heldByThisSave(key: String): Boolean =
        currentCoroutineContext()[FoldersOfASave]?.keys?.contains(key) == true
}

fun buildThreadStorageLockKey(
    storageId: String,
    baseDirectory: String,
    baseSaveLocation: SaveLocation? = null
): String {
    val normalizedStorageId = storageId.trim().ifBlank { "thread" }
    val rootIdentity = when (baseSaveLocation) {
        null -> "path:${baseDirectory.trim()}"
        is SaveLocation.Path -> "path:${baseSaveLocation.path.trim()}"
        is SaveLocation.TreeUri -> "tree:${baseSaveLocation.uri.trim()}"
        is SaveLocation.Bookmark -> "bookmark:${baseSaveLocation.bookmarkData.trim()}"
    }
    val rootKey = shortStableHash(rootIdentity)
    return "root_${rootKey}${STORAGE_KEY_DELIMITER}$normalizedStorageId"
}

fun buildThreadStorageId(boardId: String?, threadId: String): String {
    val rawThread = threadId.trim()
    val rawBoard = boardId.orEmpty().trim()
    val safeThread = sanitizeStorageSegment(rawThread).ifBlank { "thread" }
    val safeBoard = sanitizeStorageSegment(rawBoard)
    val base = if (safeBoard.isBlank()) {
        safeThread
    } else {
        "$safeBoard$STORAGE_KEY_DELIMITER$safeThread"
    }
    val pairHash = shortStableHash("board:$rawBoard|thread:$rawThread")
    return "${base}_$pairHash"
}

/** Human-readable directory used by としあき(仮)'s manual image batch save. */
fun buildCompatManualImageFolderName(
    boardName: String,
    title: String,
    threadId: String
): String {
    val raw = listOf(boardName.trim(), title.trim().takeCodePoints(4), threadId.trim())
        .filter(String::isNotBlank)
        .joinToString(" ")
    return raw
        .replace(INVALID_COMPAT_MANUAL_FOLDER_REGEX, "_")
        .trim()
        .trim('.', '_')
        .takeWithoutSplittingSurrogates(STORAGE_SEGMENT_MAX_LENGTH)
        .ifBlank { "thread" }
}

/**
 * The first [count] code points; an emoji or rare kanji is never cut in half. Kept as it is, not the shared cut: the
 * manual save folder's name is made again to find the folder saved before, so it counts as those names were counted.
 */
@Suppress("RawTextCut")
internal fun String.takeCodePoints(count: Int): String {
    var index = 0
    var taken = 0
    while (index < length && taken < count) {
        index += if (this[index].isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) 2 else 1
        taken += 1
    }
    return substring(0, index)
}

/**
 * At most [maxChars] UTF-16 units, dropping a high surrogate left alone at the cut. Kept as it is, not the shared cut:
 * the manual save folder's name is made again to find the folder saved before (takeCodePoints).
 */
@Suppress("RawTextCut")
internal fun String.takeWithoutSplittingSurrogates(maxChars: Int): String {
    if (length <= maxChars) return this
    val cut = if (maxChars > 0 && this[maxChars - 1].isHighSurrogate() && this[maxChars].isLowSurrogate()) {
        maxChars - 1
    } else {
        maxChars
    }
    return substring(0, cut.coerceAtLeast(0))
}

fun buildThreadSaveGenerationStorageId(
    boardId: String?,
    threadId: String,
    savedAtEpochMillis: Long,
    nonce: String
): String {
    val baseStorageId = buildThreadStorageId(boardId, threadId)
    val safeNonce = sanitizeStorageSegment(nonce).ifBlank { "run" }
    return "${baseStorageId}_s${savedAtEpochMillis}_$safeNonce"
}

internal fun buildLegacyThreadStorageId(boardId: String?, threadId: String): String {
    val safeThread = sanitizeLegacyStorageSegment(threadId).ifBlank { "thread" }
    val safeBoard = sanitizeLegacyStorageSegment(boardId.orEmpty())
    return if (safeBoard.isBlank()) {
        safeThread
    } else {
        "$safeBoard$STORAGE_KEY_DELIMITER$safeThread"
    }
}

private fun sanitizeStorageSegment(value: String): String {
    val normalized = value
        .trim()
        .replace(INVALID_STORAGE_SEGMENT_REGEX, "_")
        .trim('_')
    if (normalized.isBlank()) return ""
    if (normalized.length <= STORAGE_SEGMENT_MAX_LENGTH) {
        return normalized
    }

    // Keep backward-compatible readable prefix but add stable hash to avoid collisions.
    val baseMaxLength = (STORAGE_SEGMENT_MAX_LENGTH - STORAGE_HASH_SUFFIX_LENGTH - 1).coerceAtLeast(1)
    val base = normalized.cutText(baseMaxLength).trimEnd('_').ifBlank { "segment" }
    val hash = shortStableHash(normalized)
    return "${base}_$hash"
}

internal fun shortStableHash(value: String): String {
    // FNV-1a 64-bit over the UTF-16 units, truncated to 8 hex chars for path-length safety.
    val hex = fnv1a64OfUtf16Units(value).toString(16)
    return hex.cutTextEnd(STORAGE_HASH_SUFFIX_LENGTH).padStart(STORAGE_HASH_SUFFIX_LENGTH, '0')
}

private fun sanitizeLegacyStorageSegment(value: String): String {
    return value
        .trim()
        .replace(INVALID_STORAGE_SEGMENT_REGEX, "_")
        .trim('_')
        .cutText(STORAGE_SEGMENT_MAX_LENGTH)
}
