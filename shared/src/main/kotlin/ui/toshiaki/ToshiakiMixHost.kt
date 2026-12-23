package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.ui.board.mix.MixScreenHost
import com.valoser.futacha.shared.ui.board.mix.firstMixIdOrCreate
import com.valoser.futacha.shared.classic.classicPreferenceValue

internal suspend fun toshiakiFirstMixId(store: ClassicStore, boards: List<ClassicBoard>, nowMillis: Long, confirmMembers: suspend (List<String>) -> Boolean): com.valoser.futacha.shared.ui.board.mix.MixOpenResult =
    firstMixIdOrCreate(store, boards.map { it.originalUrl }, nowMillis, confirmMembers)

/** The MIX screen shown over the main screen. A thread opened from it returns to it (the overlay is shown whenever the host is Main). */
@Composable
internal fun ToshiakiMixHost(
    mixId: String,
    store: ClassicStore,
    repository: BoardRepository,
    boards: List<ClassicBoard>,
    onExit: () -> Unit,
    onOpen: (com.valoser.futacha.shared.mix.MixEntry) -> Unit,
    httpClient: com.valoser.futacha.shared.network.http.FutachaHttp? = null,
    onSwitch: (String) -> Unit,
    stateHolder: androidx.compose.runtime.saveable.SaveableStateHolder,
    fileSystem: com.valoser.futacha.shared.util.FileSystem? = null,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
    preferences: Map<String, String> = emptyMap()
) {
    val summaries = remember(boards) { boards.map { it.toBoardSummary() } }
    MixScreenHost(mixId, store, repository, summaries, onExit, onOpen, onSwitch, stateHolder, fileSystem, stateStore = stateStore, httpClient = httpClient, modePolicy = com.valoser.futacha.shared.ui.board.mix.MixModePolicy.COMPAT,
        gridColumns = toshiakiMixGridColumns(preferences))
}

/** Unknown counts (SO) must not replace reply counts or raise the read baseline. */
internal fun buildCompatMixTab(
    entry: com.valoser.futacha.shared.mix.MixEntry,
    board: ClassicBoard,
    existing: com.valoser.futacha.shared.classic.ClassicTab?,
    nowMillis: Long,
    previousHistory: com.valoser.futacha.shared.classic.ClassicHistoryEntry? = null
): com.valoser.futacha.shared.classic.ClassicTab? {
    val parsed = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(entry.item.threadUrl) ?: return null
    val count = entry.replyCountOrNull
    val candidate = com.valoser.futacha.shared.classic.ClassicTab(
        key = com.valoser.futacha.shared.site.compatTabKey(parsed.canonicalUrl),
        canonicalUrl = parsed.canonicalUrl, originalUrl = entry.item.threadUrl,
        boardKey = board.key, boardName = board.name, threadNo = parsed.threadNo,
        title = entry.item.title.orEmpty().ifBlank { "No.${parsed.threadNo}" }, thumbnailUrl = entry.item.thumbnailUrl,
        replyCount = count ?: maxOf(existing?.replyCount ?: 0, previousHistory?.replyCount ?: 0), insertedAtEpochMillis = nowMillis, contentUpdatedAtEpochMillis = nowMillis
    )
    return com.valoser.futacha.shared.classic.mergeCompatCatalogTab(existing, candidate, markCatalogCountRead = count != null)
}

/**
 * Read the store again at persistence time: the screen's history projection may still be loading. [select] is asked as
 * the tab is written.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun persistCompatMixTab(
    store: ClassicStore, entry: com.valoser.futacha.shared.mix.MixEntry, board: ClassicBoard, nowMillis: Long, select: () -> Boolean
): com.valoser.futacha.shared.classic.ClassicTab? {
    val parsed = com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(entry.item.threadUrl) ?: return null
    val key = com.valoser.futacha.shared.site.compatTabKey(parsed.canonicalUrl)
    val tab = buildCompatMixTab(entry, board, store.tabs.first().firstOrNull { it.key == key }, nowMillis,
        store.history.first().firstOrNull { it.canonicalUrl == parsed.canonicalUrl }) ?: return null
    store.openTab(tab, com.valoser.futacha.shared.classic.ClassicHistoryEntry(
        canonicalUrl = tab.canonicalUrl, originalUrl = tab.originalUrl, boardKey = tab.boardKey, boardName = tab.boardName,
        threadNo = tab.threadNo, title = tab.title, thumbnailUrl = tab.thumbnailUrl, replyCount = tab.replyCount,
        contentUpdatedAtEpochMillis = nowMillis, lastVisitedEpochMillis = nowMillis), select = select())
    return tab
}

/** The columns of としあき(仮)'s own catalog grid (縦持ち・横持ちの列数), read as the catalog reads them. */
internal fun toshiakiMixGridColumns(preferences: Map<String, String>): com.valoser.futacha.shared.ui.board.mix.MixGridColumns =
    com.valoser.futacha.shared.ui.board.mix.MixGridColumns(
        portrait = preferences.classicPreferenceValue("catalog", "catalogGridViewPortraitClmNum", "縦持ちの列数")
            ?.toIntOrNull()?.coerceIn(2, 16) ?: 5,
        landscape = preferences.classicPreferenceValue("catalog", "catalogGridViewLandscapeClmNum", "横持ちの列数")
            ?.toIntOrNull()?.coerceIn(2, 16) ?: 7
    )
