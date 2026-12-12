package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy

internal const val CLASSIC_CATALOG_DIE_BORDER_RATIO = 0.9

data class ClassicCatalogGenerationDiff(
    val vanishedWithin: List<CatalogItem>,
    val vanishedBottom: List<CatalogItem>
)

enum class ClassicCatalogReplyIndicatorKind { UNREAD, PREVIOUS_CATALOG }

data class ClassicCatalogReplyIndicator(
    val count: Int,
    val kind: ClassicCatalogReplyIndicatorKind
)

/** Visited-thread unread (red) takes precedence over generation diff (gray). */
fun resolveCompatCatalogReplyIndicator(
    currentReplyCount: Int,
    checkedReplyCount: Int?,
    previousCatalogDelta: Int?
): ClassicCatalogReplyIndicator? {
    val unread = checkedReplyCount?.let { (currentReplyCount - it).coerceAtLeast(0) }
    if (unread != null) {
        return unread.takeIf { it > 0 }?.let {
            ClassicCatalogReplyIndicator(it, ClassicCatalogReplyIndicatorKind.UNREAD)
        }
    }
    return previousCatalogDelta?.takeIf { it > 0 }?.let {
        ClassicCatalogReplyIndicator(it, ClassicCatalogReplyIndicatorKind.PREVIOUS_CATALOG)
    }
}

/**
 * Keeps historical dropped rows outside the live generation used for the
 * next diff, while presenting them after every live catalog item.  This is
 * deliberately a projection only: Undo can hide newly appended rows without
 * deleting the durable "消えたスレ" record.
 */
fun appendCompatDroppedCatalogItems(
    current: List<CatalogItem>,
    dropped: List<ClassicDroppedCatalogItem>,
    enabled: Boolean,
    contentReady: Boolean = true,
    suppressedThreadIds: Set<String> = emptySet(),
    /**
     * The list is in an extra order ("そ順"/"監視"): the dropped threads of the board's own order are not added (re-audit
     * M17: in "監視" every thread that did not match was listed after the matches).
     */
    extraOrder: Boolean = false
): List<CatalogItem> {
    if (!enabled || extraOrder || !contentReady || dropped.isEmpty()) return current
    val knownIds = current.mapTo(mutableSetOf()) { it.id.ifBlank { it.threadUrl } }
    val appended = dropped
        .asSequence()
        .filterNot { it.item.id in suppressedThreadIds }
        .sortedByDescending(ClassicDroppedCatalogItem::lastSeenAtEpochMillis)
        .map(ClassicDroppedCatalogItem::item)
        .filter { knownIds.add(it.id.ifBlank { it.threadUrl }) }
        .toList()
    return current + appended
}

/**
 * Returns one entry for every item in the current generation, including zero.
 * Keeping zeroes lets the UI distinguish "this refresh had no increase" from
 * "there is no generation baseline yet" and only fall back to the tab's
 * unread count in the latter case.
 */
fun buildCompatCatalogReplyDeltas(
    current: List<CatalogItem>,
    previous: List<CatalogItem>
): Map<String, Int> {
    if (current.isEmpty() || previous.isEmpty()) return emptyMap()
    val previousCounts = previous.associate { item ->
        item.classicCatalogReplyDeltaKey() to item.replyCount
    }
    return current.associate { item ->
        val previousCount = previousCounts[item.classicCatalogReplyDeltaKey()]
        item.classicCatalogReplyDeltaKey() to if (previousCount == null) {
            0
        } else {
            (item.replyCount - previousCount).coerceAtLeast(0)
        }
    }
}

fun CatalogItem.classicCatalogReplyDeltaKey(): String =
    classicCatalogThreadKey()?.toString() ?: com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(threadUrl)?.canonicalUrl ?: threadUrl

fun diffCompatCatalogGenerations(
    current: List<CatalogItem>,
    previous: List<CatalogItem>,
    requestedThreadCount: Int,
    enabled: Boolean
): ClassicCatalogGenerationDiff {
    if (!enabled || current.isEmpty() || previous.isEmpty()) {
        return ClassicCatalogGenerationDiff(emptyList(), emptyList())
    }
    val currentWithKeys = current.mapNotNull { item -> item.classicCatalogThreadKey()?.let { it to item } }
    if (currentWithKeys.isEmpty()) return ClassicCatalogGenerationDiff(emptyList(), emptyList())
    val currentKeys = currentWithKeys.mapTo(mutableSetOf()) { it.first }
    val currentDescending = currentWithKeys.map { it.first }.sortedDescending()
    val minimumCurrentKey = currentDescending.last()
    val fetchedPastBottom = current.size < requestedThreadCount.coerceAtLeast(0)
    val within = mutableListOf<CatalogItem>()
    val bottom = mutableListOf<CatalogItem>()

    previous.mapNotNull { item -> item.classicCatalogThreadKey()?.let { it to item } }
        .sortedByDescending { it.first }
        .forEach { (previousKey, item) ->
            if (previousKey in currentKeys) return@forEach
            if (previousKey < minimumCurrentKey) {
                if (fetchedPastBottom) bottom += item
                return@forEach
            }
            val newerCount = currentDescending.countDescendingValuesGreaterThan(previousKey)
            if (newerCount < currentDescending.size * CLASSIC_CATALOG_DIE_BORDER_RATIO) {
                within += item
            } else {
                bottom += item
            }
        }
    return ClassicCatalogGenerationDiff(within, bottom)
}

private fun List<Long>.countDescendingValuesGreaterThan(target: Long): Int {
    var low = 0
    var high = size
    while (low < high) {
        val middle = low + (high - low) / 2
        if (this[middle] > target) {
            low = middle + 1
        } else {
            high = middle
        }
    }
    return low
}

fun buildCompatCatalogItemStates(
    items: List<CatalogItem>,
    previousStates: Map<String, ClassicCatalogItemState>,
    fetchedAtEpochMillis: Long,
    sort: ClassicCatalogSort,
    requestedThreadCount: Int
): Map<String, ClassicCatalogItemState> {
    if (items.isEmpty()) return emptyMap()
    val fallbackSeconds = fetchedAtEpochMillis / 1_000L
    val created = items.associate { item ->
        item.id to (
            previousStates[item.id]?.createdAtEpochSeconds?.takeIf { it > 0L }
                ?: item.classicCatalogImageCreatedAtEpochSeconds()
                ?: fallbackSeconds
            )
    }
    val shouldClassifyOld = sort != ClassicCatalogSort.NEW || requestedThreadCount >= 2_000
    val oldest = created.values.minOrNull() ?: fallbackSeconds
    val newest = created.values.maxOrNull() ?: fallbackSeconds
    val oldBorder = oldest + (newest - oldest) / 10L
    return created.mapValues { (_, createdAt) ->
        ClassicCatalogItemState(
            createdAtEpochSeconds = createdAt,
            isOld = shouldClassifyOld && createdAt < oldBorder
        )
    }
}

private fun CatalogItem.classicCatalogThreadKey(): Long? = id.toLongOrNull()
    ?: threadUrl.substringAfterLast("/res/", "").substringBefore('.').toLongOrNull()

private fun CatalogItem.classicCatalogImageCreatedAtEpochSeconds(): Long? {
    val url = thumbnailUrl ?: fullImageUrl ?: return null
    val fileName = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val millis = fileName.substringBefore("s.", missingDelimiterValue = "").toLongOrNull() ?: return null
    return millis.takeIf { it > 0L }?.div(1_000L)
}
