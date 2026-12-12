package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.service.ThreadSaveStorageOptions
import com.valoser.futacha.shared.repository.buildThreadStorageId

internal fun buildManualThreadSaveStorageOptions(
    boardId: String,
    threadId: String
): ThreadSaveStorageOptions = ThreadSaveStorageOptions(
    storageIdOverride = buildThreadStorageId(boardId, threadId),
    clearExistingOutput = false,
    reuseExistingMedia = true,
    pruneUnreferencedExistingMedia = true
)
