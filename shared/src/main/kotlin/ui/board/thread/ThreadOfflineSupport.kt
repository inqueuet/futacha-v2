package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.boardAddressKey
import com.valoser.futacha.shared.service.toThreadPageWithFiles
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.repository.IMPORTED_HISTORY_DIRECTORY
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.DEFAULT_MANUAL_SAVE_ROOT
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.ui.board.fileSystem

internal fun buildOfflineBoardIdCandidates(
    boardId: String,
    initialHistoryBoardId: String?,
    effectiveBoardUrl: String,
    initialHistoryBoardUrl: String?
): List<String?> {
    return buildList {
        add(boardId.ifBlank { null })
        add(initialHistoryBoardId?.ifBlank { null })
        add(
            runCatching { BoardUrlResolver.resolveBoardSlug(effectiveBoardUrl) }
                .getOrNull()
                ?.ifBlank { null }
        )
        add(
            runCatching { BoardUrlResolver.resolveBoardSlug(initialHistoryBoardUrl.orEmpty()) }
                .getOrNull()
                ?.ifBlank { null }
        )
        add(null)
    }.distinct()
}

internal fun buildExpectedOfflineBoardKeys(
    effectiveBoardUrl: String,
    boardUrl: String,
    initialHistoryBoardUrl: String?
): Set<String> {
    return buildSet {
        boardAddressKey(effectiveBoardUrl)?.let(::add)
        boardAddressKey(boardUrl)?.let(::add)
        initialHistoryBoardUrl?.let(::boardAddressKey)?.let(::add)
    }
}

/**
 * Whether a copy found is of the thread's board. Its own address decides, also for one found by the board's id: an id is
 * given out again after its board is deleted, and another board's copy of the same number was shown as this thread. Only
 * a copy without an address is taken by the id it was found with.
 */
internal fun shouldUseOfflineMetadataCandidate(
    candidateBoardId: String?,
    metadata: SavedThreadMetadata,
    expectedBoardKeys: Set<String>
): Boolean =
    if (metadata.boardUrl.isBlank()) candidateBoardId != null else metadata.matchesBoardForOfflineFallback(expectedBoardKeys)

internal data class OfflineThreadLookupContext(
    val boardIdCandidates: List<String?>,
    val expectedBoardKeys: Set<String>
)

internal data class OfflineThreadSource(
    val repository: SavedThreadRepository?,
    val baseDirectory: String,
    val baseSaveLocation: SaveLocation? = null
)

internal fun buildOfflineThreadLookupContext(
    boardId: String,
    initialHistoryBoardId: String?,
    effectiveBoardUrl: String,
    boardUrl: String,
    initialHistoryBoardUrl: String?
): OfflineThreadLookupContext {
    return OfflineThreadLookupContext(
        boardIdCandidates = buildOfflineBoardIdCandidates(
            boardId = boardId,
            initialHistoryBoardId = initialHistoryBoardId,
            effectiveBoardUrl = effectiveBoardUrl,
            initialHistoryBoardUrl = initialHistoryBoardUrl
        ),
        expectedBoardKeys = buildExpectedOfflineBoardKeys(
            effectiveBoardUrl = effectiveBoardUrl,
            boardUrl = boardUrl,
            initialHistoryBoardUrl = initialHistoryBoardUrl
        )
    )
}

internal fun buildThreadOfflineSources(
    autoSaveRepository: SavedThreadRepository?,
    importedHistoryRepository: SavedThreadRepository?,
    manualSaveRepository: SavedThreadRepository?,
    legacyManualSaveRepository: SavedThreadRepository?,
    manualSaveDirectory: String,
    manualSaveLocation: SaveLocation?
): List<OfflineThreadSource> {
    return listOf(
        OfflineThreadSource(
            repository = autoSaveRepository,
            baseDirectory = AUTO_SAVE_DIRECTORY
        ),
        OfflineThreadSource(
            repository = importedHistoryRepository,
            baseDirectory = IMPORTED_HISTORY_DIRECTORY
        ),
        OfflineThreadSource(
            repository = manualSaveRepository,
            baseDirectory = manualSaveDirectory,
            baseSaveLocation = manualSaveLocation
        ),
        OfflineThreadSource(
            repository = legacyManualSaveRepository,
            baseDirectory = DEFAULT_MANUAL_SAVE_ROOT,
            baseSaveLocation = SaveLocation.Path(DEFAULT_MANUAL_SAVE_ROOT)
        )
    )
}

internal fun hasOfflineThreadSources(sources: List<OfflineThreadSource>): Boolean {
    return sources.any { it.repository != null }
}

internal fun buildOfflineMetadataBoardMismatchLogMessage(
    threadId: String,
    boardUrl: String
): String {
    return "Skip offline metadata due to board mismatch: threadId=$threadId boardUrl=$boardUrl"
}

internal fun buildOfflineMetadataNotFoundLogMessage(
    threadId: String,
    boardIdCandidates: List<String?>
): String {
    return "Offline metadata not found for threadId=$threadId boardIdCandidates=$boardIdCandidates"
}

/**
 * A locally stored thread body and when it was stored/fetched. A saved copy also has, for each original address it
 * saved a file of, that file ([savedFileByOriginalUrl]); a shared snapshot has none.
 */
internal data class OfflineThreadPageCandidate(
    val page: ThreadPage,
    val storedAtEpochMillis: Long,
    val savedFileByOriginalUrl: Map<String, String>
)

/**
 * The newest copy over every source. Taking the first source that has the thread meant an old
 * manual save kept being shown even though an auto-save (or any later copy) existed. A tie keeps
 * the earlier source in the list, which is the previous priority order.
 */
internal suspend fun loadNewestOfflineThreadPageCandidate(
    threadId: String,
    boardIdCandidates: List<String?>,
    expectedBoardKeys: Set<String>,
    fileSystem: FileSystem,
    sources: List<OfflineThreadSource>,
    onBoardMismatch: (SavedThreadMetadata) -> Unit = {}
): OfflineThreadPageCandidate? {
    var bestSource: OfflineThreadSource? = null
    var bestMetadata: SavedThreadMetadata? = null
    sources.forEach { source ->
        val metadata = loadFirstOfflineMetadata(
            repository = source.repository,
            threadId = threadId,
            boardIdCandidates = boardIdCandidates,
            expectedBoardKeys = expectedBoardKeys,
            onBoardMismatch = onBoardMismatch
        ) ?: return@forEach
        val currentBest = bestMetadata
        if (currentBest == null || metadata.savedAt > currentBest.savedAt) {
            bestSource = source
            bestMetadata = metadata
        }
    }
    val source = bestSource ?: return null
    val metadata = bestMetadata ?: return null
    val saved = metadata.toThreadPageWithFiles(
        fileSystem = fileSystem,
        baseDirectory = source.baseDirectory,
        baseSaveLocation = source.baseSaveLocation
    )
    return OfflineThreadPageCandidate(
        page = saved.page,
        storedAtEpochMillis = metadata.savedAt,
        savedFileByOriginalUrl = saved.savedFileByOriginalUrl
    )
}

/** The newer of a saved copy and the shared (cross-mode) snapshot; a tie prefers the saved copy. */
internal fun chooseNewestOfflineThreadPage(
    saved: OfflineThreadPageCandidate?,
    shared: OfflineThreadPageCandidate?
): ThreadPage? = when {
    saved == null -> shared?.page
    shared == null -> saved.page
    shared.storedAtEpochMillis > saved.storedAtEpochMillis -> withSavedMedia(shared.page, saved.savedFileByOriginalUrl)
    else -> saved.page
}

/**
 * The newer shared snapshot with the saved copy's files for the addresses it shows: the snapshot keeps the web
 * addresses, the saved copy the files it downloaded, so offline the snapshot alone showed no pictures. Only an address
 * the newer copy still has takes a file, every file of a post (the 2nd and 3rd too): a post the newer copy shows deleted
 * or without its picture gets nothing back from the older save, and a post only in the snapshot keeps its addresses.
 */
private fun withSavedMedia(newer: ThreadPage, savedFileByOriginalUrl: Map<String, String>): ThreadPage {
    if (savedFileByOriginalUrl.isEmpty()) return newer
    fun local(url: String?): String? = url?.let { savedFileByOriginalUrl[it] ?: it }
    var changed = false
    val posts = newer.posts.map { post ->
        val merged = post.copy(
            imageUrl = local(post.imageUrl),
            thumbnailUrl = local(post.thumbnailUrl),
            attachments = post.attachments.map { it.copy(url = savedFileByOriginalUrl[it.url] ?: it.url, thumbnailUrl = local(it.thumbnailUrl)) }
        )
        if (merged != post) changed = true
        merged
    }
    return if (changed) newer.copy(posts = posts) else newer
}

internal suspend fun loadOfflineThreadPage(
    threadId: String,
    lookupContext: OfflineThreadLookupContext,
    fileSystem: FileSystem?,
    sources: List<OfflineThreadSource>,
    onBoardMismatch: (SavedThreadMetadata) -> Unit = {}
): ThreadPage? = loadOfflineThreadPageCandidate(threadId, lookupContext, fileSystem, sources, onBoardMismatch)?.page

internal suspend fun loadOfflineThreadPageCandidate(
    threadId: String,
    lookupContext: OfflineThreadLookupContext,
    fileSystem: FileSystem?,
    sources: List<OfflineThreadSource>,
    onBoardMismatch: (SavedThreadMetadata) -> Unit = {}
): OfflineThreadPageCandidate? {
    val localFileSystem = fileSystem ?: return null
    return loadNewestOfflineThreadPageCandidate(
        threadId = threadId,
        boardIdCandidates = lookupContext.boardIdCandidates,
        expectedBoardKeys = lookupContext.expectedBoardKeys,
        fileSystem = localFileSystem,
        sources = sources,
        onBoardMismatch = onBoardMismatch
    )
}

internal fun SavedThreadMetadata.matchesBoardForOfflineFallback(expectedBoardKeys: Set<String>): Boolean {
    if (expectedBoardKeys.isEmpty()) return true
    val metadataBoardKey = boardAddressKey(boardUrl) ?: return false
    return metadataBoardKey in expectedBoardKeys
}

private suspend fun loadFirstOfflineMetadata(
    repository: SavedThreadRepository?,
    threadId: String,
    boardIdCandidates: List<String?>,
    expectedBoardKeys: Set<String>,
    onBoardMismatch: (SavedThreadMetadata) -> Unit
): SavedThreadMetadata? {
    repository ?: return null
    for (candidateBoardId in boardIdCandidates) {
        val metadata = repository.loadThreadMetadata(threadId, candidateBoardId).getOrNull() ?: continue
        if (!shouldUseOfflineMetadataCandidate(candidateBoardId, metadata, expectedBoardKeys)) {
            onBoardMismatch(metadata)
            continue
        }
        return metadata
    }
    return null
}
