package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.classic.isValidCompatImagePhash

/** The most pictures one pass of image NG fetches to hash (one request each). */
internal const val IMAGE_PHASH_FETCH_LIMIT = 256

/** Stored hashes are read this many keys at a time. */
internal const val IMAGE_PHASH_READ_CHUNK = 256

/**
 * What image NG knows for a whole list: [known] has a hash for every picture already hashed, wherever it stands in the
 * list; [toFetch] is the first [IMAGE_PHASH_FETCH_LIMIT] (or the given limit) of the rest, in the list's order.
 */
internal data class ImagePhashLookups(val known: Map<String, String>, val toFetch: List<Pair<String, String>>)

/**
 * The one way image NG finds known hashes (`ImagePhashLookupArchitectureTest`). The limit is on requests, not on what
 * is known: the stored hashes of every candidate (id, picture address) are read, [IMAGE_PHASH_READ_CHUNK] keys at a
 * time, and only the pictures still unknown are cut to [fetchLimit]. Before, every mode cut the list to 256 first, so
 * the 257th picture was never hidden even when its hash was stored as an NG match.
 *
 * [memory] is looked at first (by address); [loadStored] reads stored hashes by [classicImagePhashCachePreferenceKey]
 * and answers what it can (a failed read is an empty answer: it is only a cache). Invalid stored values are ignored.
 */
internal suspend fun lookUpImagePhashes(
    candidates: List<Pair<String, String>>,
    loadStored: suspend (List<String>) -> Map<String, String>,
    memory: (String) -> String? = { null },
    fetchLimit: Int = IMAGE_PHASH_FETCH_LIMIT,
): ImagePhashLookups {
    val known = LinkedHashMap<String, String>()
    val unknown = ArrayList<Pair<String, String>>()
    for ((id, url) in candidates) {
        val hash = memory(url)?.takeIf(::isValidCompatImagePhash)
        if (hash != null) known[id] = hash else unknown += id to url
    }
    val stillUnknown = ArrayList<Pair<String, String>>()
    for (part in unknown.chunked(IMAGE_PHASH_READ_CHUNK)) {
        val stored = loadStored(part.map { classicImagePhashCachePreferenceKey(it.second) })
        for ((id, url) in part) {
            val hash = stored[classicImagePhashCachePreferenceKey(url)]?.takeIf(::isValidCompatImagePhash)
            if (hash != null) known[id] = hash else stillUnknown += id to url
        }
    }
    return ImagePhashLookups(known, stillUnknown.take(fetchLimit.coerceAtLeast(0)))
}

/** [lookUpImagePhashes]'s reader of [store]: none without a store, and a failed read is logged and answers nothing. */
internal fun storedImagePhashReader(
    store: com.valoser.futacha.shared.classic.ClassicStore?,
    tag: String,
): suspend (List<String>) -> Map<String, String> = { keys ->
    if (store == null || keys.isEmpty()) emptyMap()
    else com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { store.loadImagePhashes(keys) }
        // Image NG is optional and these are a cache: a storage failure (SQLITE_FULL and the like) only means fetching.
        .onFailure { com.valoser.futacha.shared.util.Logger.e(tag, "Failed to load image hashes", it) }
        .getOrDefault(emptyMap())
}
