package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.state.room.StoreFactory
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.service.ThreadSaveStorageOptions
import com.valoser.futacha.shared.repository.buildThreadStorageId

/**
 * Where a page save of the thread goes, in every mode: the folder the list of saves names for it, else the thread's own
 * folder. One folder per thread, so a poorer save (fewer kinds of files asked for, pictures gone from the server since)
 * adds to the earlier one instead of taking its place with the pictures only that one had. Fails when the list cannot be
 * read: the folder the save would replace is then not known.
 */
internal suspend fun buildManualThreadSaveStorageOptions(
    fileSystem: FileSystem,
    boardId: String,
    threadId: String,
    location: SaveLocation?,
    baseDirectory: String = MANUAL_SAVE_DIRECTORY
): ThreadSaveStorageOptions = ThreadSaveStorageOptions(
    storageIdOverride = runSuspendCatchingPreservingCancellation {
        StoreFactory.savedThreadRepository(fileSystem, baseDirectory, location).resolveIndexedStorageId(threadId, boardId)
    }.getOrElse { throw com.valoser.futacha.shared.service.EarlierSaveKeptException("保存一覧を読み込めなかったため、保存しませんでした", it) }
        ?: buildThreadStorageId(boardId, threadId),
    clearExistingOutput = false,
    reuseExistingMedia = true,
    pruneUnreferencedExistingMedia = true
)
