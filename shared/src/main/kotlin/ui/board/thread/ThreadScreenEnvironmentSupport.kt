package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.SharedFakeBoardRepository
import com.valoser.futacha.shared.repository.IMPORTED_HISTORY_DIRECTORY
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.DEFAULT_MANUAL_SAVE_ROOT
import com.valoser.futacha.shared.ui.isDefaultManualSaveRoot
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.ui.board.autoSavedThreadRepository
import com.valoser.futacha.shared.ui.board.fileSystem
import com.valoser.futacha.shared.ui.board.history
import com.valoser.futacha.shared.ui.board.resolveThreadScreenEffectiveBoardUrl

internal data class ThreadScreenEnvironmentBundle(
    val activeRepository: BoardRepository,
    val effectiveBoardUrl: String,
    val initialHistoryEntry: ThreadHistoryEntry?,
    val autoSaveRepository: SavedThreadRepository?,
    val importedHistoryRepository: SavedThreadRepository?,
    val manualSaveRepository: SavedThreadRepository?,
    val legacyManualSaveRepository: SavedThreadRepository?,
    val offlineLookupContext: OfflineThreadLookupContext,
    val offlineSources: List<OfflineThreadSource>
)

internal fun buildThreadScreenEnvironmentBundle(
    repository: BoardRepository?,
    autoSavedThreadRepository: SavedThreadRepository?,
    fileSystem: FileSystem?,
    manualSaveDirectory: String,
    manualSaveLocation: SaveLocation?,
    history: List<ThreadHistoryEntry>,
    threadId: String,
    board: BoardSummary,
    resolvedThreadUrlOverride: String?,
    repositories: ThreadScreenEnvironmentBundle? = null
): ThreadScreenEnvironmentBundle {
    val activeRepository = repository ?: SharedFakeBoardRepository
    val effectiveBoardUrl = resolveThreadScreenEffectiveBoardUrl(resolvedThreadUrlOverride, board.url)
    fun normalizeHistoryBoardUrl(url: String): String = runCatching {
        BoardUrlResolver.resolveBoardBaseUrl(url)
    }.getOrElse { url }
        .substringBefore('?')
        .trimEnd('/')
        .lowercase()
    val normalizedBoardUrlForHistory = normalizeHistoryBoardUrl(board.url)
    val initialHistoryEntry = history.firstOrNull { entry ->
        if (entry.threadId != threadId) {
            false
        } else if (entry.boardId.isNotBlank() && board.id.isNotBlank()) {
            entry.boardId == board.id
        } else {
            normalizeHistoryBoardUrl(entry.boardUrl) == normalizedBoardUrlForHistory
        }
    }
    val manualSaveRepository = repositories?.manualSaveRepository ?: fileSystem?.let { fs ->
        StoreFactory.savedThreadRepository(
            fs,
            baseDirectory = manualSaveDirectory,
            baseSaveLocation = manualSaveLocation
        )
    }
    val importedHistoryRepository = repositories?.importedHistoryRepository ?: fileSystem?.let { fs ->
        StoreFactory.savedThreadRepository(
            fs,
            baseDirectory = IMPORTED_HISTORY_DIRECTORY
        )
    }
    val legacyManualSaveRepository = repositories?.legacyManualSaveRepository ?: fileSystem?.let { fs ->
        val isCurrentDefaultPath = manualSaveLocation is SaveLocation.Path &&
            isDefaultManualSaveRoot(manualSaveDirectory)
        if (isCurrentDefaultPath) {
            null
        } else {
            StoreFactory.savedThreadRepository(
                fs,
                baseDirectory = DEFAULT_MANUAL_SAVE_ROOT,
                baseSaveLocation = SaveLocation.Path(DEFAULT_MANUAL_SAVE_ROOT)
            )
        }
    }
    val offlineLookupContext = buildOfflineThreadLookupContext(
        boardId = board.id,
        initialHistoryBoardId = initialHistoryEntry?.boardId,
        effectiveBoardUrl = effectiveBoardUrl,
        boardUrl = board.url,
        initialHistoryBoardUrl = initialHistoryEntry?.boardUrl
    )
    return ThreadScreenEnvironmentBundle(
        activeRepository = activeRepository,
        effectiveBoardUrl = effectiveBoardUrl,
        initialHistoryEntry = initialHistoryEntry,
        autoSaveRepository = autoSavedThreadRepository,
        importedHistoryRepository = importedHistoryRepository,
        manualSaveRepository = manualSaveRepository,
        legacyManualSaveRepository = legacyManualSaveRepository,
        offlineLookupContext = offlineLookupContext,
        offlineSources = buildThreadOfflineSources(
            autoSaveRepository = autoSavedThreadRepository,
            importedHistoryRepository = importedHistoryRepository,
            manualSaveRepository = manualSaveRepository,
            legacyManualSaveRepository = legacyManualSaveRepository,
            manualSaveDirectory = manualSaveDirectory,
            manualSaveLocation = manualSaveLocation
        )
    )
}
