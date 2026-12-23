package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.util.Logger
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

internal suspend fun <T> setAppStateSimplePreference(
    value: T,
    update: suspend (T) -> Unit,
    label: String,
    tag: String,
    rethrowIfCancellation: (Throwable) -> Unit
): Boolean {
    return persistAppStatePreference(
        value = value,
        update = update,
        // The name only: the value can be the app lock's hash or the delete key, and this line goes to logcat and
        // error_log.txt (audit 2026-12-08 G26 / S03-04).
        onFailure = { error -> Logger.e(tag, "Failed to save $label", error) },
        rethrowIfCancellation = rethrowIfCancellation
    )
}

internal suspend fun <T> setAppStateListPreference(
    values: List<T>,
    serializer: KSerializer<List<T>>,
    json: Json,
    update: suspend (String) -> Unit,
    label: String,
    tag: String,
    rethrowIfCancellation: (Throwable) -> Unit
): Boolean {
    return persistAppStateListPreference(
        values = values,
        serializer = serializer,
        json = json,
        update = update,
        onFailure = { error -> Logger.e(tag, "Failed to save $label (${values.size})", error) },
        rethrowIfCancellation = rethrowIfCancellation
    )
}

/** Whether the mode is stored (also when it was stored already). */
internal suspend fun setAppStateCatalogMode(
    boardId: String,
    mode: CatalogMode,
    tag: String,
    mutateCatalogModeMap: suspend (
        onReadFailure: (Throwable) -> Unit,
        onWriteFailure: (Throwable) -> Unit,
        transform: (Map<String, CatalogMode>) -> Map<String, CatalogMode>
    ) -> Unit
): Boolean {
    val normalizedBoardId = boardId.trim()
    if (normalizedBoardId.isBlank()) {
        Logger.w(tag, "Ignoring catalog mode update with blank boardId")
        return false
    }
    var saved = true
    mutateCatalogModeMap(
        { error ->
            saved = false
            Logger.e(tag, "Failed to read catalog mode map snapshot", error)
        },
        { error ->
            saved = false
            Logger.e(tag, "Failed to save catalog mode for $normalizedBoardId: ${mode.name}", error)
        }
    ) { current ->
        if (current[normalizedBoardId] == mode) {
            current
        } else {
            current + (normalizedBoardId to mode)
        }
    }
    return saved
}

internal suspend fun addAppStateSelfPostIdentifier(
    threadId: String,
    identifier: String,
    boardId: String? = null,
    maxEntries: Int = SELF_POST_THREAD_IDENTIFIER_MAX_ENTRIES,
    mutateSelfPostIdentifierMap: suspend (
        transform: (Map<String, List<String>>) -> Map<String, List<String>>
    ) -> Unit
) {
    val trimmed = identifier.trim().takeIf { it.isNotBlank() } ?: return
    mutateSelfPostIdentifierMap { currentMap ->
        mergeSelfPostIdentifierMap(
            currentMap = currentMap,
            threadId = threadId,
            identifier = trimmed,
            boardId = boardId,
            maxEntries = maxEntries
        )
    }
}

internal suspend fun removeAppStateSelfPostIdentifiersForThread(
    threadId: String,
    boardId: String? = null,
    mutateSelfPostIdentifierMap: suspend (
        transform: (Map<String, List<String>>) -> Map<String, List<String>>
    ) -> Unit
) {
    mutateSelfPostIdentifierMap { currentMap ->
        removeSelfPostIdentifiersFromMap(currentMap, threadId, boardId)
    }
}

internal suspend fun clearAppStateSelfPostIdentifiers(
    mutateSelfPostIdentifierMap: suspend (
        transform: (Map<String, List<String>>) -> Map<String, List<String>>
    ) -> Unit
) {
    mutateSelfPostIdentifierMap { currentMap ->
        if (currentMap.isEmpty()) currentMap else emptyMap()
    }
}
