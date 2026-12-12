package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.classic.isValidCompatImagePhash
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.util.shouldResolveCatalogItemTitleFromHead

// Phase 14 stage 5 (7-2 B): decisions ToshiakiCatalogScreen's and ToshiakiThreadScreen's LaunchedEffects made inline, as plain functions with
// table tests (CompatScreenDecisionsTest). Where the state lives and when the effects run did not change.

/** The most catalog images image NG hashes in one pass. */
internal const val TOSHIAKI_CATALOG_PHASH_CANDIDATE_LIMIT = 256

/** The most catalog titles looked up from the thread heads in one pass (#32). */
internal const val TOSHIAKI_CATALOG_TITLE_LOOKUP_LIMIT = 12

/** The (thread id, image URL) pairs image NG hashes: each image once, in catalog order, at most [TOSHIAKI_CATALOG_PHASH_CANDIDATE_LIMIT]. */
internal fun toshiakiCatalogPhashCandidates(items: List<CatalogItem>): List<Pair<String, String>> =
    items.mapNotNull { item -> toshiakiCatalogPhashRequestUrl(item)?.let { item.id to it } }
        .distinctBy { it.second }
        .take(TOSHIAKI_CATALOG_PHASH_CANDIDATE_LIMIT)

/** The stored hashes that are still valid, by thread id; [stored] is keyed by [classicImagePhashCachePreferenceKey]. */
internal fun toshiakiCatalogCachedPhashes(candidates: List<Pair<String, String>>, stored: Map<String, String>): Map<String, String> =
    candidates.mapNotNull { (itemId, url) ->
        stored[classicImagePhashCachePreferenceKey(url)]?.takeIf(::isValidCompatImagePhash)?.let { itemId to it }
    }.toMap()

/** The threads whose shown title is only the reply count and that have no looked-up title yet, at most [TOSHIAKI_CATALOG_TITLE_LOOKUP_LIMIT]. */
internal fun toshiakiCatalogTitleLookupCandidates(items: List<CatalogItem>, resolved: Map<String, String>): List<CatalogItem> =
    items.filter { item ->
        shouldResolveCatalogItemTitleFromHead(item.title, item.replyCount) && resolved[item.id].isNullOrBlank()
    }.take(TOSHIAKI_CATALOG_TITLE_LOOKUP_LIMIT)

/**
 * Whether the viewed-thread-first slot is cleared: only once the board's stored order is known, and only when the
 * order (or extra mode, or a new thread) it was taken under has changed.
 */
internal fun toshiakiViewedFirstIsStale(preferenceLoaded: Boolean, heldTag: String?, currentTag: String): Boolean =
    preferenceLoaded && heldTag != null && heldTag != currentTag

// ---- The thread screen (ToshiakiThreadScreen.kt) ----

/** The posts image NG hides: a stored hash within [threshold] of any pHash rule's hash. */
internal fun toshiakiThreadPhashHiddenPostNos(
    posts: List<com.valoser.futacha.shared.classic.ClassicPostSnapshot>,
    hashes: Map<String, String>,
    rules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
    threshold: Int,
): MutableSet<String> =
    posts.filter { post ->
        val phash = hashes[post.postNo]
        phash != null && rules.any { com.valoser.futacha.shared.classic.ClassicImagePhash.isSimilar(phash, it.normalizedValue, threshold) }
    }.mapTo(mutableSetOf(), com.valoser.futacha.shared.classic.ClassicPostSnapshot::postNo)

/**
 * Whether the thread NG filter runs on the main thread: only a short thread with no regular-expression rule (Android
 * cannot stop a running match, so even a short thread must not wait on one there).
 */
internal fun toshiakiThreadNgFiltersOnMain(
    postCount: Int,
    ngRules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
    commonNgRules: List<com.valoser.futacha.shared.classic.ClassicNgRule>,
): Boolean = postCount <= TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT &&
    ngRules.none { it.isRegex } && commonNgRules.none { it.isRegex }
