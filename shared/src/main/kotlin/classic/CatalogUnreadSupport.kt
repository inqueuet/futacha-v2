package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy

/** Catalog probes update known totals, never the read position or the open-tab set. */
fun catalogReplyCountsByUrl(items: List<CatalogItem>): Map<String, Int> = buildMap {
    items.forEach { item ->
        val url = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(item.threadUrl)?.canonicalUrl ?: return@forEach
        if (item.replyCount >= 0) put(url, maxOf(get(url) ?: 0, item.replyCount))
    }
}

internal fun ClassicTab.withCatalogReplyCount(counts: Map<String, Int>, fetchedAt: Long): ClassicTab {
    val count = counts[canonicalUrl] ?: return this
    if (fetchedAt < contentUpdatedAtEpochMillis || count <= replyCount) return this
    return copy(replyCount = count, contentUpdatedAtEpochMillis = fetchedAt)
}

fun updatedCatalogReplyCount(tab: ClassicTab, counts: Map<String, Int>, fetchedAt: Long): ClassicTab =
    tab.withCatalogReplyCount(counts, fetchedAt)

/** Key by full URL so identical thread numbers on different boards never share unread state. */
fun buildCatalogReplyIndicators(
    items: List<CatalogItem>, tabs: List<ClassicTab>, deltas: Map<String, Int>
): Map<String, ClassicCatalogReplyIndicator> {
    val byUrl = tabs.associateBy { it.canonicalUrl }
    return buildMap {
        items.forEach { item ->
            val tab = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(item.threadUrl)?.canonicalUrl?.let(byUrl::get)
            resolveCompatCatalogReplyIndicator(item.replyCount, tab?.checkedReplyCount,
                deltas[item.classicCatalogReplyDeltaKey()])?.let { put(item.threadUrl, it) }
        }
    }
}
