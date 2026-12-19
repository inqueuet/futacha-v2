package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

internal class AppStatePreferenceSnapshotCoordinator(
    private val storage: PlatformStateStorage,
    private val json: Json,
    private val catalogModeMutex: Mutex,
    private val selfPostIdentifiersMutex: Mutex,
    private val boardWatchWordsMutex: Mutex,
    private val selfPostIdentifierMapSerializer: KSerializer<Map<String, List<String>>>,
    private val stringListMapSerializer: KSerializer<Map<String, List<String>>>,
    private val tag: String,
    private val rethrowIfCancellation: (Throwable) -> Unit
) {
    private var cachedCatalogModeMap: Map<String, CatalogMode>? = null
    private var cachedSelfPostIdentifierMap: Map<String, List<String>>? = null
    private var cachedBoardWatchWordMap: Map<String, List<String>>? = null

    suspend fun mutateCatalogModeMap(
        onReadFailure: (Throwable) -> Unit,
        onWriteFailure: (Throwable) -> Unit,
        transform: (Map<String, CatalogMode>) -> Map<String, CatalogMode>
    ) {
        mutateAppStateCachedSnapshot(
            mutex = catalogModeMutex,
            currentCachedValue = { cachedCatalogModeMap },
            readForChange = ::readStoredCatalogModeMap,
            setCachedValue = { cachedCatalogModeMap = it },
            transform = transform,
            persistUpdatedValue = ::persistCatalogModeMap,
            onReadFailure = onReadFailure,
            onWriteFailure = onWriteFailure,
            rethrowIfCancellation = rethrowIfCancellation
        )
    }

    suspend fun mutateSelfPostIdentifierMap(
        transform: (Map<String, List<String>>) -> Map<String, List<String>>
    ) {
        mutateAppStateCachedSnapshot(
            mutex = selfPostIdentifiersMutex,
            currentCachedValue = { cachedSelfPostIdentifierMap },
            readForChange = ::readStoredSelfPostIdentifierMap,
            setCachedValue = { cachedSelfPostIdentifierMap = it },
            transform = transform,
            persistUpdatedValue = ::persistSelfPostIdentifierMap,
            onReadFailure = { error ->
                Logger.e(tag, "Failed to read self post identifier map", error)
                throw error
            },
            onWriteFailure = { error -> throw error },
            rethrowIfCancellation = rethrowIfCancellation
        )
    }

    /** Only an explicit clear may discard unreadable own-post records; ordinary edits use the strict reader. */
    suspend fun clearSelfPostIdentifierMap() = selfPostIdentifiersMutex.withLock {
        persistSelfPostIdentifierMap(emptyMap())
        cachedSelfPostIdentifierMap = emptyMap()
    }

    suspend fun mutateBoardWatchWordMap(
        transform: (Map<String, List<String>>) -> Map<String, List<String>>
    ) {
        mutateAppStateCachedSnapshot(
            mutex = boardWatchWordsMutex,
            currentCachedValue = { cachedBoardWatchWordMap },
            // Strict: an unreadable map is never edited as an empty one (before 2026-12-15 it was, and the edit wrote
            // over every stored board's words). The screens show it as empty.
            readForChange = ::readStoredBoardWatchWordMap,
            setCachedValue = { cachedBoardWatchWordMap = it },
            transform = transform,
            persistUpdatedValue = ::persistBoardWatchWordMap,
            onReadFailure = { error ->
                Logger.e(tag, "Failed to read board watch word map", error)
                throw error
            },
            onWriteFailure = { error -> throw error },
            rethrowIfCancellation = rethrowIfCancellation
        )
    }

    /** Drops the cached per-board watch words, so the next edit starts from the stored map (after a reset, L87). */
    suspend fun forgetBoardWatchWordMap() {
        boardWatchWordsMutex.withLock { cachedBoardWatchWordMap = null }
    }

    private suspend fun persistSelfPostIdentifierMap(map: Map<String, List<String>>) {
        persistAppStateSelfPostIdentifierMap(
            map = map,
            json = json,
            update = storage::updateSelfPostIdentifiersJson
        )
    }

    private suspend fun persistBoardWatchWordMap(map: Map<String, List<String>>) {
        val encoded = json.encodeToString(stringListMapSerializer, map)
        // Refused here, keeping the stored map: a longer one was saved, then read back as empty.
        require(encoded.length <= APP_STATE_SETTINGS_JSON_MAX_CHARS) { "the per-board watch words are longer than can be read back" }
        storage.updateBoardWatchWordsJson(encoded)
    }

    private suspend fun readStoredSelfPostIdentifierMap(): Map<String, List<String>> {
        val raw = storage.selfPostIdentifiersJson.first()
        return withContext(AppDispatchers.parsing) { decodeSelfPostIdentifierMapValue(raw, json, selfPostIdentifierMapSerializer) }
    }

    private suspend fun readStoredBoardWatchWordMap(): Map<String, List<String>> {
        val raw = storage.boardWatchWordsJson.first()
        return withContext(AppDispatchers.parsing) { readStoredStringListMapValue(raw, json, stringListMapSerializer).getOrThrow() }
    }

    private suspend fun readStoredCatalogModeMap(): Map<String, CatalogMode> {
        val raw = storage.catalogModeMapJson.first()
        return withContext(AppDispatchers.parsing) { readStoredCatalogModeMapValue(raw).getOrThrow() }
    }

    private suspend fun persistCatalogModeMap(map: Map<String, CatalogMode>) {
        persistAppStateCatalogModeMap(
            map = map,
            json = json,
            update = storage::updateCatalogModeMapJson
        )
    }
}
