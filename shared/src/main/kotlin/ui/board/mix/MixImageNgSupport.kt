package com.valoser.futacha.shared.ui.board.mix

import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.mix.MixEntry
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCatalogPhashRequestUrl
import com.valoser.futacha.shared.ui.toshiaki.resolveCompatCatalogPhashUrl
import com.valoser.futacha.shared.site.aimogeBoardShapeOf
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf

/**
 * Spend the shared budget on eligible pictures, round-robin in definition board order. Runs on the parsing threads
 * (`MixImageNgPlanTest`): the rules are read once into the boards they apply to, and each board is decided once. Before,
 * it ran on the main thread and read every rule again for every row.
 */
internal fun planMixImageNgCandidates(
    entries: List<MixEntry>, rules: List<ClassicNgRule>, boardOrder: List<String>, limit: Int = Int.MAX_VALUE
): List<Pair<String, String>> {
    val scopes = HashSet<String>()
    for (rule in rules) if (rule.kind == ClassicNgKind.CATALOG_IMAGE_PHASH) scopes += rule.scopeKey
    val everyBoard = "*" in scopes
    val eligible = HashMap<String, Boolean>()
    val queues = linkedMapOf<String, ArrayDeque<Pair<String, String>>>()
    boardOrder.forEach { val _ = queues.getOrPut(storeCanonicalBoardUrlOf(it) ?: it) { ArrayDeque() } }
    entries.forEach { entry ->
        val board = entry.key.boardUrl
        if (!eligible.getOrPut(board) { everyBoard || compatBoardKey(board) in scopes }) return@forEach
        val url = toshiakiCatalogPhashRequestUrl(entry.item) ?: return@forEach
        queues.getOrPut(board) { ArrayDeque() }.addLast(entry.key.asString() to url)
    }
    val result = mutableListOf<Pair<String, String>>()
    while (result.size < limit && queues.values.any { it.isNotEmpty() }) {
        for (queue in queues.values) {
            if (result.size >= limit) break
            queue.removeFirstOrNull()?.let(result::add)
        }
    }
    return result
}

/** Futaba guesses JPEG from catalog thumbnails; confirm the attachment only after a missing-image response. */
internal suspend fun resolveMixMissingImageUrl(
    entry: MixEntry?, fetchOriginal: suspend (board: String, threadId: String) -> String?
): String? {
    entry ?: return null
    if (aimogeBoardShapeOf(entry.board.url) != null) return entry.item.thumbnailUrl
    return resolveCompatCatalogPhashUrl(entry.item.thumbnailUrl) {
        fetchOriginal(entry.board.url, entry.item.id)
    }
}
