package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.storeCanonicalThreadOf
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey

const val CLASSIC_SHARED_BOARD_ALIASES = "compat.shared.boardAliases"
private val boardAliasSerializer = MapSerializer(String.serializer(), String.serializer())
private fun sharedBoardAliases(raw: String?): Map<String, String> =
    raw?.let { runCatching { Json.decodeFromString(boardAliasSerializer, it) }.getOrNull() }.orEmpty()

/**
 * The alias table with [boards]' aliases added. Over the preference's size limit it is trimmed instead of refused (audit
 * 2026-12-08 S04-04: ~350-500 boards ever registered made every board pass fail): first the aliases of ids no longer
 * in [boards], then the oldest, until it fits.
 */
fun updatedCompatBoardAliases(raw: String?, boards: List<BoardSummary>): String {
    val aliases = LinkedHashMap(sharedBoardAliases(raw))
    boards.forEach { board -> canonicalizeBoardUrl(board.url)?.let { aliases[board.id] = compatBoardKey(it) } }
    fun encode() = Json.encodeToString(boardAliasSerializer, aliases)
    var encoded = encode()
    if (!isValidCompatPreference(CLASSIC_SHARED_BOARD_ALIASES, encoded)) {
        val current = boards.mapTo(HashSet()) { it.id }
        aliases.keys.retainAll(current)
        encoded = encode()
    }
    while (!isValidCompatPreference(CLASSIC_SHARED_BOARD_ALIASES, encoded) && aliases.isNotEmpty()) {
        aliases.remove(aliases.keys.first())
        encoded = encode()
    }
    requireValidCompatPreference(CLASSIC_SHARED_BOARD_ALIASES, encoded)
    return encoded
}

/**
 * The shared tab keys a mode still lists in its own settings rows (plan B4, 1-3): ふたったー風's opening thread. The tab
 * trim leaves it alone. ふたったー風's old tab rows (plan B7b) and ふたばー風's old strip row (plan B8b) are no longer read
 * by the reconciliation: both strips are views of the shared tabs, so their tabs are trimmed like the others and the
 * stale rows keep nothing.
 */
fun classicModeListTabKeys(preferences: Map<String, String>, @Suppress("UNUSED_PARAMETER") boards: List<ClassicBoard>): Set<String> =
    buildSet {
        preferences[FtutterKeys.OPENING]?.let { url -> storeCanonicalThreadOf(url)?.let { add(compatTabKey(it.canonicalUrl)) } }
    }

/**
 * The tabs a write removed, so the store drops their drafts and moves the active tab. Run inside the store transaction,
 * before publishing any observable state. It reads no mode's own rows (plans B5, B7b, B8b, B10): a tab closes only when
 * the shared tab goes, and writing a mode's old row closes nothing.
 */
fun classicRemovedTabKeys(beforeTabs: List<ClassicTab>, afterTabs: List<ClassicTab>): Set<String> =
    beforeTabs.mapTo(HashSet()) { it.key } - afterTabs.mapTo(HashSet()) { it.key }
