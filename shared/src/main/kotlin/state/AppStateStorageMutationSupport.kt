package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.time.Clock

internal class AppStateStorageMutationHandler(
    private val tag: String,
    private val lastStorageError: MutableStateFlow<StorageError?>,
    private val rethrowIfCancellation: (Throwable) -> Unit
) {
    suspend fun run(
        operation: String,
        failureMessage: () -> String,
        onFailure: suspend () -> Unit = {},
        rethrowOnFailure: Boolean = false,
        block: suspend () -> Unit
    ) {
        try {
            block()
        } catch (error: Exception) {
            rethrowIfCancellation(error)
            onFailure()
            recordFailure(operation, failureMessage(), error)
            if (rethrowOnFailure) {
                throw error
            }
        }
    }

    private fun recordFailure(
        operation: String,
        failureMessage: String,
        error: Throwable
    ) {
        Logger.e(tag, failureMessage, error)
        lastStorageError.value = StorageError(
            operation = operation,
            message = error.message ?: "Unknown error",
            timestamp = Clock.System.now().toEpochMilliseconds()
        )
    }
}

internal class AppStateBoardsCoordinator(
    private val storage: PlatformStateStorage,
    private val json: Json,
    private val boardsMutex: Mutex,
    private val runStorageMutation: suspend (
        operation: String,
        failureMessage: () -> String,
        onFailure: suspend () -> Unit,
        rethrowOnFailure: Boolean,
        block: suspend () -> Unit
    ) -> Unit,
    private val tag: String
) {
    /** Whether [boards] were saved (a failure is recorded, not thrown). */
    suspend fun setBoards(boards: List<BoardSummary>): Boolean = boardsMutex.withLock {
        var saved = false
        runStorageMutation(
            "setBoards",
            { "Failed to save ${boards.size} boards" },
            {},
            false
        ) {
            val encoded = encodeAppStateBoards(boards, json)
            storage.updateBoardsJson(encoded)
            saved = true
        }
        saved
    }

    /**
     * Whether the change was saved, or [transform] changed nothing (a failure is recorded, not thrown). The read, the
     * decode, [transform] and the write are all inside the one recorded step: a read that fails is recorded too.
     */
    suspend fun updateBoards(transform: (List<BoardSummary>) -> List<BoardSummary>): Boolean = boardsMutex.withLock {
        var answer = false
        var unreadable = false
        var count = 0
        runStorageMutation(
            "updateBoards",
            {
                if (unreadable) "Refusing to update boards: the stored board list could not be read"
                else "Failed to update $count boards"
            },
            {},
            false
        ) {
            val stored = storage.boardsJson.first()
            val currentBoards = if (stored == null) {
                emptyList()
            } else {
                kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) { decodeAppStateBoardsResult(stored, json) }.getOrElse { error ->
                    // An unreadable list is not an empty one: transforming it would save
                    // only the new change and wipe every stored board. Keep the raw value.
                    unreadable = true
                    throw IllegalStateException("Stored board list is unreadable", error)
                }
            }
            val updatedBoards = transform(currentBoards)
            count = updatedBoards.size
            if (updatedBoards != currentBoards) storage.updateBoardsJson(encodeAppStateBoards(updatedBoards, json))
            answer = true
        }
        answer
    }
}
