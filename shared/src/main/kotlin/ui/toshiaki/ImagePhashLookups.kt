package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.classic.isValidCompatImagePhash

/** Stored hashes are read this many keys at a time. */
internal const val IMAGE_PHASH_READ_CHUNK = 256

/**
 * What image NG knows for a whole list: [known] has a hash for every id whose picture is already hashed, wherever it
 * stands in the list; [toFetch] is the other pictures, each address once with the first id that shows it, those that could
 * not be fetched before last.
 */
internal class ImagePhashLookups(
    val known: Map<String, String>,
    val toFetch: List<Pair<String, String>>,
    private val idsByAddress: Map<String, List<String>>,
) {
    /** What is known with [foundByAddress] added: the hashes, and the ids that still have a picture without one. */
    fun foundWith(foundByAddress: Map<String, String>, ended: Boolean): FoundImagePhashes {
        val undecided = HashSet<String>()
        for ((_, url) in toFetch) if (url !in foundByAddress) undecided += idsByAddress[url].orEmpty()
        return FoundImagePhashes(with(foundByAddress), undecided, ended)
    }

    /** [known] and what was found since, by address, for every id that shows the picture. */
    fun with(foundByAddress: Map<String, String>): Map<String, String> = known + foundByAddress.flatMap { (url, hash) ->
        idsByAddress[url].orEmpty().map { it to hash }
    }
}

/** What a pass knows so far. A caller sees the pictures without a hash as such, instead of taking them for allowed. */
internal class FoundImagePhashes(
    /** Id to hash. */
    val hashes: Map<String, String>,
    /** The ids with a picture not hashed: not fetched yet or, once [ended], one that could not be read. */
    val undecided: Set<String>,
    /** The last answer of the pass: every picture was tried. */
    val ended: Boolean,
)

/**
 * The one way image NG finds known hashes (`ImagePhashLookupArchitectureTest`). The stored hashes of every
 * candidate (id, picture address) are read, [IMAGE_PHASH_READ_CHUNK] keys at a time, and every picture still unknown is
 * to be fetched. No list is cut: a cut left the pictures after it shown for as long as the screen stayed open, and
 * nothing said they had not been looked at.
 *
 * The same picture may stand in [candidates] under several ids: a caller that kept one id per address hid the first post
 * of a repeated picture and showed the others.
 *
 * [memory] is looked at first (by address); [loadStored] reads stored hashes by [classicImagePhashCachePreferenceKey]
 * and answers what it can (a failed read is an empty answer: it is only a cache). Invalid stored values are ignored.
 */
internal suspend fun lookUpImagePhashes(
    candidates: List<Pair<String, String>>,
    loadStored: suspend (List<String>) -> Map<String, String>,
    memory: (String) -> String? = { null },
): ImagePhashLookups {
    val known = LinkedHashMap<String, String>()
    val unknown = ArrayList<Pair<String, String>>()
    for ((id, url) in candidates) {
        val hash = memory(url)?.takeIf(::isValidCompatImagePhash)
        if (hash != null) known[id] = hash else unknown += id to url
    }
    val stillUnknown = LinkedHashMap<String, String>() // the address to its first id: one request each
    for (part in unknown.chunked(IMAGE_PHASH_READ_CHUNK)) {
        val stored = loadStored(part.map { classicImagePhashCachePreferenceKey(it.second) })
        for ((id, url) in part) {
            val hash = stored[classicImagePhashCachePreferenceKey(url)]?.takeIf(::isValidCompatImagePhash)
            if (hash != null) known[id] = hash else stillUnknown.putIfAbsent(url, id)
        }
    }
    val toFetch = imagePhashFailures.lastTriedLast(stillUnknown.keys)
    return ImagePhashLookups(known, toFetch.map { stillUnknown.getValue(it) to it }, candidates.groupBy({ it.second }, { it.first }))
}

/**
 * The pictures that could not be fetched, in the order they were tried last; in memory, a bounded number. A pass tries
 * them after the others: with many pictures gone from the server at the head of the list, every pass (cut short by a
 * refresh or a closed screen) tried the same ones and was long in reaching the rest.
 */
internal class ImagePhashFailures(private val most: Int = 4_096) {
    private val order = LinkedHashSet<String>()

    @Synchronized fun failed(url: String) {
        val _ = order.remove(url)
        val _ = order.add(url)
        if (order.size > most) { val _ = order.remove(order.first()) }
    }

    @Synchronized fun fetched(url: String) { val _ = order.remove(url) }

    /** [urls] in their order, the ones that failed after them, the longest ago first. */
    @Synchronized fun lastTriedLast(urls: Collection<String>): List<String> {
        if (order.isEmpty()) return urls.toList()
        val (failed, fresh) = urls.partition { it in order }
        if (failed.isEmpty()) return fresh
        val wanted = failed.toHashSet()
        return fresh + order.filter { it in wanted }
    }
}

internal val imagePhashFailures = ImagePhashFailures()

/** How one list's pictures are fetched: the catalogs find a missing picture by the thread, a thread and a viewer do not. */
internal class ImagePhashFetch(
    /** After this long what has arrived is shown, however little; the pass itself goes on until every picture was tried. */
    val batchTimeoutMillis: Long = TOSHIAKI_PHASH_BATCH_TIMEOUT_MILLIS,
    val requestTimeoutMillis: Long = TOSHIAKI_PHASH_REQUEST_TIMEOUT_MILLIS,
    val publishEvery: Int = 16,
    val concurrency: Int = TOSHIAKI_PHASH_FETCH_CONCURRENCY,
    val cachedImageLoader: coil3.ImageLoader? = null,
    val fallbackImageUrl: ((String) -> String?)? = null,
    val resolveMissingUrl: (suspend (String) -> String?)? = null,
)

/**
 * The hashes of a list's pictures, for every screen that applies image NG: the known ones at once, then the fetched ones
 * in groups as they arrive (so matching rows disappear while the rest loads), each for every id that shows the picture.
 * Every unknown picture is tried once, a few at a time; the last answer says so ([FoundImagePhashes.ended]).
 *
 * What was computed is stored in batches and at the end, also when the caller is cancelled (a refresh, a closed screen);
 * a failed save only means fetching again. [onFound] is not called after a cancel.
 */
internal suspend fun findImagePhashes(
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp,
    store: com.valoser.futacha.shared.classic.ClassicStore?,
    tag: String,
    candidates: List<Pair<String, String>>,
    fetch: ImagePhashFetch = ImagePhashFetch(),
    memory: (String) -> String? = { null },
    /** Each hash as it is computed, by address, one at a time, with how many of the pass are done and wanted. */
    onComputed: (url: String, hash: String, done: Int, wanted: Int) -> Unit = { _, _, _, _ -> },
    onFound: suspend (FoundImagePhashes) -> Unit,
) {
    val lookups = lookUpImagePhashes(candidates, storedImagePhashReader(store, tag), memory)
    val missing = lookups.toFetch
    // The whole list is put together off the caller's thread (the main one), once per group of new hashes.
    suspend fun answer(found: Map<String, String>, ended: Boolean) =
        onFound(kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { lookups.foundWith(found, ended) })
    answer(emptyMap(), ended = missing.isEmpty())
    suspend fun giveOldRulesTheirTrimmedForms(hashByUrl: Map<String, String>, idOf: (String) -> String?) {
        if (store != null) oldPictureRules.complete(httpClient, store, hashByUrl, fetch.cachedImageLoader) { url -> idOf(url)?.let { fetch.fallbackImageUrl?.invoke(it) } }
    }
    if (store != null && lookups.known.isNotEmpty()) {
        val idOfKnown = candidates.filter { it.first in lookups.known }.associate { (id, url) -> url to id }
        giveOldRulesTheirTrimmedForms(idOfKnown.mapValues { lookups.known.getValue(it.value) }, idOfKnown::get)
    }
    if (missing.isEmpty()) return
    // By address from here on: one id may stand for two pictures (a video and its thumbnail under one media address).
    val idByUrl = missing.associate { (id, url) -> url to id }
    val found = LinkedHashMap<String, String>()
    val unsaved = LinkedHashMap<String, String>()
    suspend fun save() {
        if (unsaved.isEmpty()) return
        val batch = unsaved.toMap()
        unsaved.clear()
        if (store != null) com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { store.saveImagePhashes(batch) }
            // Image NG is optional: a full disk neither stops the screen nor drops the hashes computed here.
            .onFailure { com.valoser.futacha.shared.util.Logger.e(tag, "Failed to save image hashes", it) }
    }
    try {
        collectCompatImagePhashesConcurrently(
            httpClient = httpClient,
            candidates = missing.map { (_, url) -> url to url },
            batchTimeoutMillis = fetch.batchTimeoutMillis,
            requestTimeoutMillis = fetch.requestTimeoutMillis,
            publishEvery = fetch.publishEvery,
            concurrency = fetch.concurrency,
            resolveMissingUrl = fetch.resolveMissingUrl?.let { resolve -> { url -> idByUrl[url]?.let { resolve(it) } } },
            fallbackImageUrl = fetch.fallbackImageUrl?.let { fallback -> { url -> idByUrl[url]?.let(fallback) } },
            cachedImageLoader = fetch.cachedImageLoader,
            continueAfterBudget = true,
            onComputed = { url, hash ->
                found[url] = hash
                unsaved[classicImagePhashCachePreferenceKey(url)] = hash
                onComputed(url, hash, found.size, missing.size)
                if (unsaved.size >= TOSHIAKI_PHASH_SAVE_BATCH) save()
            },
            onPublish = { if (found.size < missing.size) answer(found, ended = false) },
        )
        answer(found, ended = true)
        giveOldRulesTheirTrimmedForms(found, idByUrl::get)
    } finally {
        com.valoser.futacha.shared.util.cleanUpBestEffort("computed image hashes") {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { save() }
        }
    }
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
