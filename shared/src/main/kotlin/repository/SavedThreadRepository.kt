package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.util.Waited
import com.valoser.futacha.shared.util.withLockWithin
import com.valoser.futacha.shared.util.listFilesOrNothing
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.serialization.json.Json

/**
 * 保存済みスレッドリポジトリ
 */
@MustUseReturnValues
class SavedThreadRepository(
    internal val fileSystem: FileSystem,
    internal val baseDirectory: String = MANUAL_SAVE_DIRECTORY,
    baseSaveLocation: SaveLocation? = null
) {
    private data class IndexLockResult<T>(val value: T)

    data class SavedThreadStats(
        val threadCount: Int,
        val totalSize: Long
    )

    // Instance mutex protects local state; ThreadStorageLockRegistry serializes index writes across repository instances.
    private val indexMutex = Mutex()
    private val mutationMutex = Mutex()
    internal val deleteMutex = Mutex()
    internal val backupCleanupMutex = Mutex()
    internal var lastOperationBackupCleanupEpochMillis = 0L
    // Purge cutoffs live in state shared by every instance of this root (see SavedThreadPurgeState).
    private var purgeStateCache: SavedThreadPurgeState? = null

    internal val json = Json {
        ignoreUnknownKeys = true
    }

    internal val resolvedSaveLocation = baseSaveLocation ?: SaveLocation.fromString(baseDirectory)
    internal val useSaveLocationApi = resolvedSaveLocation !is SaveLocation.Path
    internal val indexRelativePath = "index.json"
    /** The app-private history auto-save root, which may drop its oldest saves to stay bounded. */
    internal val isAutoSaveRepository =
        !useSaveLocationApi && baseDirectory.trim().trimEnd('/') == AUTO_SAVE_DIRECTORY
    /**
     * 12-S2 (design part 2, 4-1): where the index is kept - the auto-save index tables or index.json - is decided on
     * the first use, after the user's database opened (SavedThreadIndexRouting), and then kept by this instance.
     */
    private val indexChooser: SavedThreadIndexChooser? =
        SavedThreadIndexRouting.chooserFor(fileSystem, baseDirectory, useSaveLocationApi, isAutoSaveRepository)
    @Volatile private var indexRouteResolved = indexChooser == null
    private val indexRouteMutex = Mutex()
    /** The tables the index is kept in once decided; null: index.json. Read and written under the index lock. */
    @Volatile internal var roomIndex: SavedThreadIndexTable? = null
    /** The tables' index as last read and as repaired for the callers (the reader's repair, as for index.json). */
    internal var roomIndexReadRaw: SavedThreadIndex? = null
    internal var roomIndexReadRepaired: SavedThreadIndex? = null
    /**
     * Design 4-3: run inside the next write's transaction on the tables, before its rows; throws to turn the write
     * down. Set only with the purge state's Mutex held (lock order: index lock, that Mutex, the transaction).
     */
    internal var pendingIndexTransactionCheck: (() -> Unit)? = null
    internal var isBaseDirectoryPrepared = false
    /** Index limits; the reader and writer use the same values. Lowered only by tests. */
    internal var indexEntryLimit = MAX_SAVED_THREAD_INDEX_ENTRIES
    internal var indexByteLimit = MAX_SAVED_THREAD_INDEX_BYTES
    /** Size cap of an auto-save repository ([isAutoSaveRepository]). Lowered only by tests. */
    internal var autoSaveTotalByteLimit = AUTO_SAVE_MAX_TOTAL_BYTES
    /** Parsed index reused while nothing has rewritten index.json; guarded by the index lock. */
    internal var cachedIndexEntry: SavedThreadIndexCacheEntry? = null
    /** When this instance last refreshed index.json.backup; 0 until its first index write. */
    internal var lastIndexBackupWriteMillis = 0L
    internal var replacedStorageCleanupWaitMillis = 15_000L
    private val droppedEntryCleanupScope = CoroutineScope(SupervisorJob() + AppDispatchers.io)
    private val droppedEntryCleanupMutex = Mutex()
    private val scheduledDroppedEntryStorageIds = mutableSetOf<String>()
    // storageId -> purge identity of the thread its metadata.json describes. Reading every saved
    // thread's metadata (up to 20,000 files of up to 8 MB) on each history swipe made deleting
    // one entry take seconds; a folder's identity never changes, so each is read once.
    private val storageIdentityCache = HashMap<String, String>()
    private val orphanScanMutex = Mutex()
    /** 12-S2 (design 4-5): the identities kept in the tables, once this instance's index is on them; under [orphanScanMutex]. */
    private var folderIdentities: SavedThreadFolderIdentityTable? = null

    companion object {
        private const val INDEX_LOCK_WAIT_TIMEOUT_MILLIS = 30_000L
        private const val INDEX_LOCK_OPERATION_TIMEOUT_MILLIS = 30_000L
        private const val MAX_THREAD_PURGE_CUTOFFS = 1_024
        /** The cap that holds even for cutoffs too young to drop (a bulk delete of the whole history). */
        internal const val MAX_THREAD_PURGE_CUTOFFS_HARD = 65_536
        /** Longer than a save of one thread may run (its media downloads are bounded well below this). */
        private val THREAD_PURGE_CUTOFF_MIN_AGE = kotlin.time.Duration.parse("10m")
        private const val MAX_ORPHAN_METADATA_SCAN_ENTRIES = 20_000
        private const val MAX_DROPPED_ENTRY_CLEANUP_PER_READ = 20_000
        private const val DROPPED_ENTRY_CLEANUP_LOCK_TIMEOUT_MILLIS = 15_000L
        private const val PURGE_RESUME_BATCH_SIZE = 64
    }

    /**
     * Deletes, in the background, the folders of auto-save index entries dropped
     * because an index from an older build exceeded the entry cap; nothing would
     * reference them again. A folder is kept if the index lists it again by then
     * or its thread is being saved. Manual saves are never deleted here: they
     * stay recoverable with [recoverUnindexedThreads].
     */
    internal fun scheduleDroppedIndexEntryCleanup(dropped: List<Pair<SavedThread, SavedThreadFolder>>) {
        if (!isAutoSaveRepository || dropped.isEmpty()) return
        val candidates = dropped
            .asSequence()
            .take(MAX_DROPPED_ENTRY_CLEANUP_PER_READ)
            .map { (thread, folder) -> thread to folder.storageId }
            .toList()
        droppedEntryCleanupScope.launch {
            val fresh = droppedEntryCleanupMutex.withLock {
                candidates.filter { (_, storageId) -> scheduledDroppedEntryStorageIds.add(storageId) }
            }
            fresh.forEach { (thread, storageId) ->
                yield()
                val retained = AutoSaveRetentionRegistry.snapshot()
                if (purgeIdentityKey(thread.threadId, thread.boardId) in retained) return@forEach
                withTimeoutOrNull(DROPPED_ENTRY_CLEANUP_LOCK_TIMEOUT_MILLIS) {
                    ThreadStorageLockRegistry.withStorageLock(storageLockKey(storageId)) {
                        val stillIndexed = runSuspendCatchingNonCancellation {
                            withIndexLock {
                                readSavedThreadIndexUnlocked().threads.any { resolveSavedThreadStorageId(it) == storageId }
                            }
                        }.getOrDefault(true)
                        if (!stillIndexed) {
                            deletePath(storageId).exceptionOrNull()?.let { error ->
                                if (!isPathAlreadyDeleted(error)) {
                                    Logger.w("SavedThreadRepository", "Failed to delete dropped auto-save $storageId: ${error.message}")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * インデックスを読み込み
     */
    suspend fun loadIndex(): SavedThreadIndex = withIndexLock {
        this@SavedThreadRepository.readSavedThreadIndexUnlocked()
    }

    /** Explicit manual-save recovery; never run this for history auto-save repositories. */
    suspend fun recoverUnindexedThreads(): Result<Int> = runSuspendCatchingNonCancellation {
        withContext(AppDispatchers.io) {
            resumeInterruptedPurgeIfNeeded()
            // Scan without holding the mutation locks: on a SAF folder the scan costs one
            // provider query per saved thread, and holding the locks blocked every save and
            // delete meanwhile. The batch context lists each folder once instead of once per
            // lookup (which was O(folders × children)).
            val candidates = withContext(fileSystem.saveBatchContext()) {
                val indexedStorageIds = loadIndex().threads.map(::resolveSavedThreadStorageId).toSet()
                val found = mutableListOf<SavedThread>()
                for (child in listFilesAt("").take(MAX_ORPHAN_METADATA_SCAN_ENTRIES)) {
                    // Some test/platform implementations return full paths; only accept direct children.
                    val storageId = child.removePrefix(baseDirectory.trimEnd('/') + "/")
                    if (!isRecoverableSavedThreadDirectory(storageId) || storageId in indexedStorageIds) continue
                    if (storageId == indexRelativePath || storageId.startsWith("$indexRelativePath.")) continue
                    val saved = ThreadStorageLockRegistry.withStorageLockOrNull(
                        storageId = storageLockKey(storageId),
                        waitTimeoutMillis = 1_000L
                    ) {
                        recoverSavedThreadMetadata(storageId)
                    }
                    if (saved != null) found += saved
                }
                found
            }
            if (candidates.isEmpty()) return@withContext 0
            deleteMutex.withLock {
                mutationMutex.withLock {
                    // Re-check only the few candidates under the locks, without cached
                    // listings, so a thread deleted during the scan is not resurrected.
                    val recovered = candidates.filter { saved ->
                        val storageId = saved.storageId ?: return@filter false
                        existsAt("$storageId/metadata.json")
                    }
                    // A purge interrupted by a failure or a kill leaves folders behind
                    // with an empty index; its persisted cutoff keeps them deleted.
                    val rootCutoff = maxOf(rootPurgeCutoffMillis(), readPersistedPurgeCutoffMillis())
                    withIndexLock {
                        val current = readSavedThreadIndexUnlocked()
                        val currentStorageIds = current.threads.map(::resolveSavedThreadStorageId).toSet()
                        val identities = current.threads.map { purgeIdentityKey(it.threadId, it.boardId) }.toMutableSet()
                        val additions = recovered.sortedByDescending { it.savedAt }.filter { saved ->
                            if (resolveSavedThreadStorageId(saved) in currentStorageIds) return@filter false
                            val identity = purgeIdentityKey(saved.threadId, saved.boardId)
                            val cutoff = maxOf(rootCutoff, purgeCutoffMillis(identity))
                            saved.savedAt > cutoff && identities.add(identity)
                        }
                        if (additions.isNotEmpty()) {
                            saveSavedThreadIndexUnlocked(buildSavedThreadIndex(
                                (current.threads + additions).sortedByDescending { it.savedAt },
                                Clock.System.now().toEpochMilliseconds()
                            ))
                        }
                        additions.size
                    }
                }
            }
        }
    }

    /**
     * インデックスを保存
     */
    suspend fun saveIndex(index: SavedThreadIndex): Result<Unit> = runSuspendCatchingNonCancellation {
        mutationMutex.withLock {
            withIndexLock {
                this@SavedThreadRepository.saveSavedThreadIndexUnlocked(index)
            }
        }
    }

    /**
     * スレッドをインデックスに追加
     *
     * FIX: データ整合性保証
     * - リトライロジックで一時的な書き込み失敗に対応
     * - インデックス更新とファイル保存は同じトランザクション内で実行
     * - 失敗時は古いインデックスが保持されるため、整合性が保たれる
     */
    /**
     * [startedAtMillis] is when the work that made this copy learned the thread was wanted: the person's request, or a
     * refresh's read of its history. No default: a deletion of the thread after it (a purge cutoff) discards the copy,
     * and the time the save began comes too late when a slow fetch came first.
     */
    suspend fun addThreadToIndex(requested: SavedThread, startedAtMillis: Long): Result<Unit> = runSuspendCatchingNonCancellation {
        // Cut to what the list reads back: a longer title (the first line of a long opening post) was saved, then the
        // whole entry was dropped on the next read.
        val thread = fitSavedThreadIndexText(requested)
        val knownSince = minOf(startedAtMillis, thread.savedAt)
        var lastException: Throwable? = null
        val replacedStorageIds = linkedSetOf<String>()
        val mediaEvictedStorageIds = linkedSetOf<String>()
        repeat(3) { attempt ->
            try {
                // Taken before the index lock: saves in flight are never evicted for size.
                val retainedIdentities = if (isAutoSaveRepository) {
                    AutoSaveRetentionRegistry.snapshot()
                } else {
                    emptySet()
                }
                val historyIdentities = if (isAutoSaveRepository) AutoSaveHistoryRegistry.identities(fileSystem) else emptySet()
                mutationMutex.withLock {
                    val storageId = resolveSavedThreadStorageId(thread)
                    val identityKey = purgeIdentityKey(thread.threadId, thread.boardId)
                    // Checked under the index lock every instance of this root shares, so a
                    // purge through another instance is either seen here or deletes the
                    // entry after it is written.
                    val discarded = withIndexLock {
                        // 12-S2 (design 4-3): on the tables the check is made inside the add's transaction instead.
                        if (roomIndex == null && knownSince <= purgeCutoffMillis(identityKey)) return@withIndexLock true
                        replacedStorageIds.clear()
                        mediaEvictedStorageIds.clear()
                        val evicted = withPurgeCheckInIndexTransaction({ cutoff -> knownSince <= cutoff(identityKey) }) {
                            this@SavedThreadRepository.mutateIndexThreadsReturningEvictedUnlocked { threads ->
                            val newStorageId = resolveSavedThreadStorageId(thread)
                            replacedStorageIds.clear()
                            mediaEvictedStorageIds.clear()
                            threads
                                .filter { isSameSavedThreadIdentity(it, thread.threadId, thread.boardId) }
                                .mapTo(replacedStorageIds) { resolveSavedThreadStorageId(it) }
                            replacedStorageIds.remove(newStorageId)
                            val updated = threads
                                .filterNot { isSameSavedThreadIdentity(it, thread.threadId, thread.boardId) }
                                .plus(thread)
                                .sortedByDescending { it.savedAt }
                            if (!isAutoSaveRepository) {
                                updated
                            } else {
                                val nowMillis = Clock.System.now().toEpochMilliseconds()
                                val overLimit = selectAutoSaveEviction(
                                    threads = updated,
                                    maxTotalBytes = autoSaveTotalByteLimit,
                                    isProtected = { candidate ->
                                        isSameSavedThreadIdentity(candidate, thread.threadId, thread.boardId) ||
                                            purgeIdentityKey(candidate.threadId, candidate.boardId) in retainedIdentities ||
                                            candidate.savedAt in
                                            (nowMillis - AUTO_SAVE_EVICTION_RECENT_GRACE_MILLIS)..nowMillis
                                    },
                                    isInHistory = { candidate ->
                                        purgeIdentityKey(candidate.threadId, candidate.boardId) in historyIdentities
                                    }
                                )
                                if (!overLimit.isEmpty()) {
                                    Logger.i(
                                        "SavedThreadRepository",
                                        "Evicting ${overLimit.removed.size} oldest auto-saves and the media of " +
                                            "${overLimit.mediaOnly.size} in the history beyond the $autoSaveTotalByteLimit-byte limit"
                                    )
                                    overLimit.removed.mapTo(replacedStorageIds) { resolveSavedThreadStorageId(it) }
                                    replacedStorageIds.remove(newStorageId)
                                    overLimit.mediaOnly.mapTo(mediaEvictedStorageIds) { resolveSavedThreadStorageId(it) }
                                }
                                updated
                                    .filterNot { it in overLimit.removed }
                                    .map { if (it in overLimit.mediaOnly) it.withMediaEvicted() else it }
                            }
                            }
                        } ?: return@withIndexLock true
                        evicted.mapTo(replacedStorageIds) { resolveSavedThreadStorageId(it) }
                        replacedStorageIds.remove(resolveSavedThreadStorageId(thread))
                        false
                    }
                    if (discarded) {
                        ThreadStorageLockRegistry.withStorageLock(storageLockKey(storageId)) {
                            deletePath(storageId).getOrThrow()
                        }
                        error("Discarded an auto-save that started before history deletion")
                    }
                }
                cleanupReplacedSavedThreadStorage(replacedStorageIds)
                evictSavedThreadMedia(mediaEvictedStorageIds)
                scheduleLeftoverMediaEviction()
                return@runSuspendCatchingNonCancellation
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                lastException = e
                if (attempt < 2) {
                    delay(100L * (attempt + 1))
                }
            }
        }
        throw lastException ?: Exception("Failed to save index after adding thread ${thread.threadId}")
    }

    /**
     * Add an archived/imported snapshot without deleting other snapshots for the same board/thread.
     * Re-importing the same storageId updates that snapshot idempotently.
     */
    suspend fun addThreadSnapshotToIndex(
        thread: SavedThread,
        mutationStartedAtMillis: Long = Clock.System.now().toEpochMilliseconds(),
        replacesArchiveStorageId: String? = null,
        legacyArchiveStorageId: String? = null
    ): Result<Unit> = addThreadSnapshotToIndexKeepingComplete(
        thread, mutationStartedAtMillis, replacesArchiveStorageId, legacyArchiveStorageId, keepCompleteRevision = false
    ).map { }

    /**
     * [addThreadSnapshotToIndex]; with [keepCompleteRevision] (a partial copy) nothing is added when a complete revision
     * of [replacesArchiveStorageId] (or [legacyArchiveStorageId]) is already indexed, judged under the index lock: a
     * second import running at once could add that complete copy after the caller's own look (audit 2026-12-08 G05).
     * False when it was not added (the caller deletes what it copied).
     */
    internal suspend fun addThreadSnapshotToIndexKeepingComplete(
        thread: SavedThread,
        mutationStartedAtMillis: Long,
        replacesArchiveStorageId: String?,
        legacyArchiveStorageId: String?,
        keepCompleteRevision: Boolean,
    ): Result<Boolean> = runSuspendCatchingNonCancellation {
        var keptComplete = false
        mutationMutex.withLock {
            val storageId = resolveSavedThreadStorageId(thread)
            val identityKey = purgeIdentityKey(thread.threadId, thread.boardId)
            // Under the shared index lock, as in addThreadToIndex.
            val evictedStorageIds = withIndexLock {
                // 12-S2 (design 4-3): on the tables the check is made inside the add's transaction instead.
                if (roomIndex == null && mutationStartedAtMillis <= purgeCutoffMillis(identityKey)) return@withIndexLock null
                val newStorageId = storageId
                val superseded = linkedSetOf<String>()
                withPurgeCheckInIndexTransaction({ cutoff -> mutationStartedAtMillis <= cutoff(identityKey) }) {
                this@SavedThreadRepository.mutateIndexThreadsReturningEvictedUnlocked { threads ->
                    fun isRevisionOfThis(id: String) =
                        (replacesArchiveStorageId != null && isImportedArchiveStorageRevision(id, replacesArchiveStorageId)) ||
                            (legacyArchiveStorageId != null && isImportedArchiveStorageRevision(id, legacyArchiveStorageId))
                    keptComplete = keepCompleteRevision && threads.any { existing ->
                        val existingId = resolveSavedThreadStorageId(existing)
                        existingId != newStorageId && existing.status == SaveStatus.COMPLETED && isRevisionOfThis(existingId)
                    }
                    if (keptComplete) return@mutateIndexThreadsReturningEvictedUnlocked threads
                    threads
                        .filterNot { existing ->
                            val existingId = resolveSavedThreadStorageId(existing)
                            existingId == newStorageId || (
                                (replacesArchiveStorageId != null &&
                                    isImportedArchiveStorageRevision(existingId, replacesArchiveStorageId)) ||
                                    (legacyArchiveStorageId != null &&
                                        isImportedArchiveStorageRevision(existingId, legacyArchiveStorageId))
                                ).also { if (it) superseded.add(existingId) }
                        }
                        .plus(thread)
                        .sortedByDescending { it.savedAt }
                }
                }
                    ?.mapTo(linkedSetOf()) { resolveSavedThreadStorageId(it) }
                    ?.apply { addAll(superseded); remove(newStorageId) }
            }
            if (evictedStorageIds == null) {
                ThreadStorageLockRegistry.withStorageLock(storageLockKey(storageId)) {
                    deletePath(storageId).getOrThrow()
                }
                error("Discarded an imported snapshot that started before history deletion")
            }
            evictedStorageIds
        }.let { evictedStorageIds -> cleanupReplacedSavedThreadStorage(evictedStorageIds) }
        !keptComplete
    }

    /**
     * スレッドをインデックスから削除
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun removeThreadFromIndex(threadId: String, boardId: String? = null): Result<Unit> = runSuspendCatchingNonCancellation {
        mutationMutex.withLock {
            withIndexLock {
                this@SavedThreadRepository.mutateIndexThreadsUnlocked { threads ->
                    threads.filterNot {
                        isSameSavedThreadIdentity(it, threadId, boardId)
                    }
                }
            }
        }
    }

    /**
     * スレッドメタデータを読み込み
     */
    suspend fun loadThreadMetadata(threadId: String, boardId: String? = null): Result<SavedThreadMetadata> = runSuspendCatchingNonCancellation {
        withContext(AppDispatchers.io) {
            val normalizedThreadId = threadId.trim()
            if (normalizedThreadId.isBlank()) {
                throw IllegalArgumentException("threadId must not be blank")
            }
            val normalizedBoardId = boardId?.trim()?.takeIf { it.isNotBlank() }
            resumeInterruptedPurgeIfNeeded()
            val triedPaths = linkedSetOf<String>()
            var lastError: Throwable? = null

            suspend fun tryLoadMetadataBackupAt(path: String): SavedThreadMetadata? {
                if (!path.endsWith("/metadata.json")) return null
                val backupPath = "$path.backup"
                if (!triedPaths.add(backupPath)) return null
                val backupJson = this@SavedThreadRepository.readStringAtWithLimit(
                    backupPath,
                    MAX_SAVED_THREAD_METADATA_BYTES
                ).getOrElse { error ->
                    lastError = error
                    return null
                }
                return runSuspendCatchingNonCancellation {
                    withContext(AppDispatchers.parsing) {
                        requireSavedThreadMetadataWithinLimits(
                            json.decodeStored<SavedThreadMetadata>(backupJson)
                        )
                    }
                }.getOrElse { error ->
                    lastError = error
                    null
                }
            }

            suspend fun tryLoadMetadataAt(path: String): SavedThreadMetadata? {
                if (!triedPaths.add(path)) return null
                val jsonString = this@SavedThreadRepository.readStringAtWithLimit(
                    path,
                    MAX_SAVED_THREAD_METADATA_BYTES
                ).getOrElse { error ->
                    lastError = error
                    return tryLoadMetadataBackupAt(path)
                }
                val metadata = runSuspendCatchingNonCancellation {
                    withContext(AppDispatchers.parsing) {
                        requireSavedThreadMetadataWithinLimits(
                            json.decodeStored<SavedThreadMetadata>(jsonString)
                        )
                    }
                }.getOrElse { error ->
                    lastError = error
                    return tryLoadMetadataBackupAt(path)
                }
                return metadata
            }

            val fastCandidates = buildList {
                add("${resolveSavedThreadStorageId(normalizedThreadId, normalizedBoardId)}/metadata.json")
                val legacyStorageId = resolveLegacySavedThreadStorageId(normalizedThreadId, normalizedBoardId)
                if (legacyStorageId != resolveSavedThreadStorageId(normalizedThreadId, normalizedBoardId)) {
                    add("$legacyStorageId/metadata.json")
                }
                add("$normalizedThreadId/metadata.json")
            }

            suspend fun tryLoadLiveMetadataAt(path: String): SavedThreadMetadata? =
                tryLoadMetadataAt(path)?.takeUnless { metadata ->
                    isInterruptedPurgeLeftover(path, metadata).also { leftover ->
                        if (leftover) lastError = IllegalStateException("Saved thread was deleted")
                    }
                }

            fastCandidates.forEach { path ->
                tryLoadLiveMetadataAt(path)?.let { return@withContext it }
            }

            val metadataCandidates = withIndexLock {
                this@SavedThreadRepository.resolveMetadataCandidatesUnlocked(normalizedThreadId, normalizedBoardId)
            }
            metadataCandidates.forEach { path ->
                tryLoadLiveMetadataAt(path)?.let { return@withContext it }
            }

            throw lastError ?: IllegalStateException("Metadata not found for threadId=$threadId boardId=${boardId.orEmpty()}")
        }
    }

    /**
     * スレッドを削除
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun deleteThread(threadId: String, boardId: String? = null): Result<Unit> = runSuspendCatchingNonCancellation {
        withContext(AppDispatchers.io) {
            this@SavedThreadRepository.executeSavedThreadDeleteOperation(
                buildDeleteThreadOperationRequest(threadId = threadId, boardId = boardId)
            ).let { }
        }
    }

    /** Deletes indexed data plus legacy/orphan paths for one history identity. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun purgeThreadStorage(threadId: String, boardId: String? = null): Result<Unit> =
        runSuspendCatchingNonCancellation {
            val currentStorageId = resolveSavedThreadStorageId(threadId, boardId)
            mutationMutex.withLock { recordThreadPurgeCutoff(purgeIdentityKey(threadId, boardId)) }
            deleteThread(threadId, boardId).getOrThrow()
            val candidates = linkedSetOf(
                currentStorageId,
                resolveLegacySavedThreadStorageId(threadId, boardId),
                threadId.trim()
            ).apply {
                addAll(findOrphanStorageIdsForHistoryIdentity(threadId, boardId))
            }.filter(String::isNotBlank)
            candidates.forEach { storageId ->
                ThreadStorageLockRegistry.withStorageLock(storageLockKey(storageId)) {
                    deletePath(storageId).exceptionOrNull()?.let { error ->
                        if (!isPathAlreadyDeleted(error)) throw error
                    }
                }
            }
        }

    /**
     * [purgeThreadStorage] without scanning every folder's metadata for orphans. Used for
     * background cleanup of many entries, e.g. history dropped by its size limit.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun purgeIndexedThreadStorage(threadId: String, boardId: String? = null): Result<Unit> =
        runSuspendCatchingNonCancellation {
            withContext(AppDispatchers.io) {
                mutationMutex.withLock { recordThreadPurgeCutoff(purgeIdentityKey(threadId, boardId)) }
                deleteThread(threadId, boardId).getOrThrow()
                linkedSetOf(
                    resolveSavedThreadStorageId(threadId, boardId),
                    resolveLegacySavedThreadStorageId(threadId, boardId)
                ).filter(String::isNotBlank).forEach { storageId ->
                    ThreadStorageLockRegistry.withStorageLock(storageLockKey(storageId)) {
                        deletePath(storageId).exceptionOrNull()?.let { error ->
                            if (!isPathAlreadyDeleted(error)) throw error
                        }
                    }
                }
            }
        }

    /**
     * [purgeIndexedThreadStorage] for many threads at once: one delete operation and one index
     * rewrite for all of them instead of one per thread. Used when history trimming drops
     * many entries at the same time. Each identity is a (threadId, boardId) pair.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun purgeIndexedThreadsStorage(identities: List<Pair<String, String?>>): Result<Unit> =
        runSuspendCatchingNonCancellation {
            if (identities.isEmpty()) return@runSuspendCatchingNonCancellation
            withContext(AppDispatchers.io) {
                mutationMutex.withLock {
                    identities.forEach { (threadId, boardId) ->
                        recordThreadPurgeCutoff(purgeIdentityKey(threadId, boardId))
                    }
                }
                val identitiesByKey = identities.groupBy { (threadId, boardId) -> purgeIdentityKey(threadId, boardId) }
                // A failure throws (and fails the purge); the index it returns is not needed, the folders below are removed by id.
                val _ = this@SavedThreadRepository.executeSavedThreadDeleteOperation(
                    SavedThreadDeleteOperationRequest(
                        backupIndexPath =
                            "$indexRelativePath.${Clock.System.now().toEpochMilliseconds()}$OPERATION_BACKUP_THREAD_DELETE_SUFFIX",
                        deletionErrorSubjectLabel = "thread directory(s)",
                        indexUpdateFailureMessage =
                            "Failed to update index after deleting ${identities.size} thread(s). Index may be inconsistent.",
                        selectThreadsToDelete = { index ->
                            index.threads
                                .filter { thread ->
                                    identitiesByKey[purgeIdentityKey(thread.threadId, thread.boardId)]
                                        ?.any { (threadId, boardId) -> isSameSavedThreadIdentity(thread, threadId, boardId) } == true
                                }
                                .sortedByDescending { it.savedAt }
                        },
                        savesBefore = SavesBeforeTheDelete.Of(identitiesByKey.keys),
                    )
                )
                identities
                    .flatMap { (threadId, boardId) ->
                        listOf(
                            resolveSavedThreadStorageId(threadId, boardId),
                            resolveLegacySavedThreadStorageId(threadId, boardId)
                        )
                    }
                    .filter(String::isNotBlank)
                    .distinct()
                    .forEach { storageId ->
                        ThreadStorageLockRegistry.withStorageLock(storageLockKey(storageId)) {
                            deletePath(storageId).exceptionOrNull()?.let { error ->
                                if (!isPathAlreadyDeleted(error)) throw error
                            }
                        }
                    }
            }
        }

    /**
     * スレッドを削除し、削除後のインデックスを返す。
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun deleteThreadAndLoadIndex(threadId: String, boardId: String? = null): Result<SavedThreadIndex> =
        runSuspendCatchingNonCancellation {
            withContext(AppDispatchers.io) {
                this@SavedThreadRepository.executeSavedThreadDeleteOperation(
                    buildDeleteThreadOperationRequest(threadId = threadId, boardId = boardId)
                )
            }
        }

    /**
     * すべてのスレッドを削除
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun deleteAllThreads(): Result<Unit> = runSuspendCatchingNonCancellation {
        withContext(AppDispatchers.io) {
            this@SavedThreadRepository.executeSavedThreadDeleteOperation(
                SavedThreadDeleteOperationRequest(
                    backupIndexPath = "$indexRelativePath.${Clock.System.now().toEpochMilliseconds()}$OPERATION_BACKUP_ALL_DELETE_SUFFIX",
                    deletionErrorSubjectLabel = "thread(s)",
                    indexUpdateFailureMessage =
                        "Failed to update index after deleting all threads. Index may be inconsistent.",
                    selectThreadsToDelete = { index -> index.threads },
                    savesBefore = SavesBeforeTheDelete.OfEverything,
                )
            ).let { }
        }
    }

    /**
     * Removes the complete repository root, including orphan generations,
     * corrupt/backup indexes and staging directories that are not represented
     * by the current index. Intended for app-owned history payload roots only.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun purgeAllStorage(): Result<Unit> = runSuspendCatchingNonCancellation {
        require(!useSaveLocationApi) {
            "Whole-root purge is only supported for app-owned path repositories"
        }
        withContext(AppDispatchers.io) {
            deleteMutex.withLock {
                mutationMutex.withLock {
                    val cutoffMillis = Clock.System.now().toEpochMilliseconds()
                    // Everything in the root now is to be deleted. The list is kept outside
                    // the root until the whole root is gone, so a purge cut short by a
                    // failure or a kill is finished later instead of its threads coming back.
                    val leftovers = listRootChildrenForPurge()
                    val state = purgeState()
                    // Under the marker lock, so a resume of an older purge finishing now
                    // cannot write over or delete this purge's marker (G4-3).
                    val generation = state.markerMutex.withLock {
                        val generation = state.mutex.withLock {
                            state.rootCutoffMillis = cutoffMillis
                            state.rootCutoffMark = kotlin.time.TimeSource.Monotonic.markNow()
                            state.pendingLeftovers.clear()
                            state.pendingLeftovers.addAll(leftovers)
                            state.pendingLeftoverCutoffMillis = cutoffMillis
                            state.interruptedPurgeResumeChecked = true
                            ++state.markerGeneration
                        }
                        fileSystem.writeString(
                            purgeMarkerPath,
                            encodeSavedThreadPurgeMarker(SavedThreadPurgeMarker(cutoffMillis, leftovers))
                        )
                            .onSuccess { deleteLegacyPurgeMarker() }
                            .exceptionOrNull()
                            ?.let { Logger.w("SavedThreadRepository", "Failed to record purge cutoff: ${it.message}") }
                        generation
                    }
                    suspend fun clearIndex() {
                        isBaseDirectoryPrepared = false
                        withIndexLock {
                            saveSavedThreadIndexUnlocked(SavedThreadIndex(emptyList(), 0L,
                                Clock.System.now().toEpochMilliseconds()), forceBackup = true)
                        }
                    }
                    clearIndex()
                    var purged = false
                    try {
                        val started = kotlin.time.TimeSource.Monotonic.markNow()
                        var attempts = 0
                        while (true) {
                            val result = fileSystem.deleteRecursively(baseDirectory)
                            if (result.isSuccess) {
                                state.markerMutex.withLock {
                                    // A newer purge through another instance keeps its own marker.
                                    // The leftovers stay hidden in this process: a read may have
                                    // loaded one just before the delete. A later save has a newer savedAt.
                                    if (state.mutex.withLock { state.markerGeneration } == generation) {
                                        // A marker left behind only makes the next start purge the same older
                                        // leftovers again.
                                        val _ = fileSystem.delete(purgeMarkerPath)
                                    }
                                }
                                purged = true
                                break
                            }
                            val failure = result.exceptionOrNull()!!
                            val chunkLimit = failure.message.orEmpty().let {
                                it.contains("Too many files") || it.contains("Timed out while deleting file tree")
                            }
                            if (!chunkLimit || ++attempts >= 128 || started.elapsedNow().inWholeMilliseconds >= 120_000L) {
                                throw failure
                            }
                            yield()
                        }
                    } finally {
                        withContext(NonCancellable) {
                            // The next metadata read or recovery tries the rest once more.
                            if (!purged) {
                                state.mutex.withLock {
                                    if (state.markerGeneration == generation) state.interruptedPurgeResumeChecked = false
                                }
                            }
                            clearIndex()
                        }
                    }
                }
            }
        }
    }

    /**
     * すべての保存済みスレッドを取得
     */
    suspend fun getAllThreads(): List<SavedThread> = withIndexLock {
        this@SavedThreadRepository.readSavedThreadIndexUnlocked().threads
    }

    /**
     * スレッドが存在するか確認
     */
    suspend fun threadExists(threadId: String, boardId: String? = null): Boolean = withContext(AppDispatchers.io) {
        val threadPaths = withIndexLock {
            val currentIndex = this@SavedThreadRepository.readSavedThreadIndexUnlocked()
            val fromIndex = currentIndex.threads
                .filter { isSameSavedThreadIdentity(it, threadId, boardId) }
                .sortedByDescending { it.savedAt }
                .map { resolveSavedThreadStorageId(it) }
                .distinct()
            if (fromIndex.isNotEmpty()) {
                fromIndex
            } else {
                buildList {
                    val currentStorageId = resolveSavedThreadStorageId(threadId = threadId, boardId = boardId)
                    add(currentStorageId)
                    val legacyStorageId = resolveLegacySavedThreadStorageId(threadId = threadId, boardId = boardId)
                    if (legacyStorageId != currentStorageId) {
                        add(legacyStorageId)
                    }
                }
            }
        }

        if (useSaveLocationApi) {
            threadPaths.any { path -> fileSystem.exists(resolvedSaveLocation, path) }
        } else {
            threadPaths.any { path -> fileSystem.exists(buildStoragePath(path)) }
        }
    }

    /**
     * 合計ストレージサイズを取得
     */
    suspend fun getTotalSize(): Long = getStats().totalSize

    /**
     * スレッド数を取得
     */
    suspend fun getThreadCount(): Int = getStats().threadCount

    /**
     * スレッド数と合計サイズを1回のインデックス読み込みで取得
     */
    suspend fun getStats(): SavedThreadStats = withIndexLock {
        val index = this@SavedThreadRepository.readSavedThreadIndexUnlocked()
        SavedThreadStats(
            threadCount = index.threads.size,
            totalSize = index.totalSize
        )
    }

    /** Storage id of the newest indexed save of this thread, or null when none is indexed. */
    suspend fun resolveIndexedStorageId(threadId: String, boardId: String? = null): String? =
        resolveIndexedAutoSave(threadId, boardId)?.storageId

    /** The newest indexed save of this thread (its folder and post count), or null when none is indexed. */
    internal suspend fun resolveIndexedAutoSave(
        threadId: String,
        boardId: String? = null
    ): IndexedAutoSave? = withIndexLock {
        readSavedThreadIndexUnlocked()
            .threads
            .asSequence()
            .filter { isSameSavedThreadIdentity(it, threadId, boardId) }
            .sortedByDescending { it.savedAt }
            .map { IndexedAutoSave(resolveSavedThreadStorageId(it), it.postCount) }
            .firstOrNull()
    }

    /**
     * スレッドHTMLパスを取得
     */
    suspend fun getThreadHtmlPath(threadId: String, boardId: String? = null): String {
        val storageId = withIndexLock {
            readSavedThreadIndexUnlocked()
                .threads
                .asSequence()
                .filter { isSameSavedThreadIdentity(it, threadId, boardId) }
                .sortedByDescending { it.savedAt }
                .map { resolveSavedThreadStorageId(it) }
                .firstOrNull()
        } ?: resolveSavedThreadStorageId(threadId = threadId, boardId = boardId)
        val relativePath = "$storageId/$threadId.htm"
        return if (useSaveLocationApi) {
            relativePath
        } else {
            fileSystem.resolveAbsolutePath(buildStoragePath(relativePath))
        }
    }

    private suspend fun cleanupReplacedSavedThreadStorage(storageIds: Set<String>) {
        if (storageIds.isEmpty()) return
        withContext(AppDispatchers.io) {
            storageIds.forEach { storageId ->
                val completed = withTimeoutOrNull(replacedStorageCleanupWaitMillis) {
                    cleanupReplacedSavedThreadStorageOnIo(setOf(storageId))
                    true
                }
                if (completed == null) {
                    // A busy save must not leave its predecessor orphaned.
                    // Retry outside the caller's bounded completion path.
                    droppedEntryCleanupScope.launch { cleanupReplacedSavedThreadStorageOnIo(setOf(storageId)) }
                }
            }
        }
    }

    /**
     * R-2b: removes the pictures and videos of saves whose index row says they were evicted for size, keeping the
     * text. The metadata is written first, pointing the posts at their original URLs, so a save is never left with
     * paths to files that are gone.
     *
     * The row already counts the media as removed, so a removal that does not finish must be taken up again or the
     * size limit is exceeded for good (Phase 11 audit B1): one that outlasts the caller's wait continues in the
     * background, as a whole-thread removal does, and one cut off by the process ending is found again by
     * [scheduleLeftoverMediaEviction].
     */
    private suspend fun evictSavedThreadMedia(storageIds: Set<String>) {
        if (storageIds.isEmpty()) return
        withContext(AppDispatchers.io) {
            storageIds.forEach { storageId ->
                val completed = withTimeoutOrNull(replacedStorageCleanupWaitMillis) {
                    evictSavedThreadMediaOnIo(storageId)
                    true
                }
                if (completed == null) {
                    droppedEntryCleanupScope.launch { evictSavedThreadMediaOnIo(storageId) }
                }
            }
        }
    }

    private suspend fun evictSavedThreadMediaOnIo(storageId: String) {
        val result = runSuspendCatchingNonCancellation {
            ThreadStorageLockRegistry.withStorageLock(storageLockKey(storageId)) {
                val row = withIndexLock {
                    readSavedThreadIndexUnlocked().threads.firstOrNull {
                        resolveSavedThreadStorageId(it) == storageId && it.mediaEvicted
                    }
                } ?: return@withStorageLock
                val metadata = readRecoverableSavedThreadMetadata(storageId)
                    ?: return@withStorageLock
                val (stripped, folders) = withoutEvictableSavedMedia(metadata)
                val withoutMedia = stripped.copy(totalSize = minOf(metadata.totalSize, row.totalSize))
                if (withoutMedia != metadata) {
                    writeStringAt("$storageId/metadata.json", json.encodeToString(SavedThreadMetadata.serializer(), withoutMedia))
                        .getOrThrow()
                }
                // The folders on disk too: once the metadata is rewritten it names none, and an earlier attempt may
                // have stopped between the rewrite and the removal.
                (folders + leftoverMediaFolders(storageId)).forEach { folder ->
                    val deleted = deletePath("$storageId/$folder")
                    val error = deleted.exceptionOrNull()
                    if (error != null && !isPathAlreadyDeleted(error)) throw error
                }
            }
        }
        result.exceptionOrNull()?.let { error ->
            Logger.w("SavedThreadRepository", "Failed to remove the media of saved thread $storageId: ${error.message}")
        }
    }

    /** The picture and video folders still in the save's folder, relative to it: `src`, `<board>/src`, and `videos`. */
    private suspend fun leftoverMediaFolders(storageId: String): List<String> {
        // Nothing is the safe reading: a folder that cannot be listed only leaves its media folders for later.
        val parents = listOf("") + fileSystem.listFilesOrNothing(buildStoragePath(storageId))
            .map { it.trim().trimEnd('/').substringAfterLast('/') }
            .filter { it.isNotBlank() && it != ".." && it !in EVICTABLE_SAVED_MEDIA_FOLDERS }
            .map { "$it/" }
        return parents.flatMap { parent -> EVICTABLE_SAVED_MEDIA_FOLDERS.map { parent + it } }
            .filter { folder -> fileSystem.exists(buildStoragePath("$storageId/$folder")) }
    }

    private val leftoverMediaEvictionScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Once per process: rows that say their media were removed while the folders are still there (the process ended
     * during the removal) have them removed now. Without this nothing looks at such a row again: the size limit
     * skips rows whose media are already counted as gone.
     */
    private fun scheduleLeftoverMediaEviction() {
        if (!isAutoSaveRepository || !leftoverMediaEvictionScheduled.compareAndSet(false, true)) return
        droppedEntryCleanupScope.launch {
            val evicted = runSuspendCatchingNonCancellation {
                withIndexLock { readSavedThreadIndexUnlocked().threads.filter { it.mediaEvicted } }
            }.getOrDefault(emptyList())
            evicted.forEach { row ->
                yield()
                val storageId = resolveSavedThreadStorageId(row)
                if (leftoverMediaFolders(storageId).isNotEmpty()) evictSavedThreadMediaOnIo(storageId)
            }
        }
    }

    private suspend fun cleanupReplacedSavedThreadStorageOnIo(storageIds: Set<String>) {
        storageIds.forEach { storageId ->
            val cleanupResult = runSuspendCatchingNonCancellation {
                ThreadStorageLockRegistry.withStorageLock(storageLockKey(storageId)) {
                    // Another repository may have published this generation
                    // while we waited. Check the index, then delete with only
                    // the storage lock held: a large folder (or a slow SAF
                    // provider) must not block every index reader, and the
                    // index lock's operation timeout must not cut the delete.
                    val stillIndexed = withIndexLock {
                        readSavedThreadIndexUnlocked().threads.any {
                            resolveSavedThreadStorageId(it) == storageId
                        }
                    }
                    if (!stillIndexed) {
                        deletePath(storageId).getOrThrow()
                    }
                }
            }
            val error = cleanupResult.exceptionOrNull()
            if (error != null && !isPathAlreadyDeleted(error)) {
                Logger.w(
                    "SavedThreadRepository",
                    "Failed to clean replaced saved thread storage $storageId: ${error.message}"
                )
            }
        }
    }

    /**
     * スレッド情報を更新
     */
    suspend fun updateThread(thread: SavedThread): Result<Unit> = runSuspendCatchingNonCancellation {
        mutationMutex.withLock {
            withIndexLock {
                this@SavedThreadRepository.mutateIndexThreadsUnlocked { threads ->
                    threads.map {
                        if (isSameSavedThreadIdentity(it, thread.threadId, thread.boardId)) thread else it
                    }
                }
            }
        }
    }

    internal suspend fun <T> withIndexLock(block: suspend () -> T): T {
        resolveIndexRoute()
        return withIndexLockUnrouted(block)
    }

    /**
     * 12-S2: decides where the index is kept, once (outside the index lock: the choice waits for the user's database
     * and may import index.json, which takes the lock itself). A failure decides nothing; the next use asks again.
     */
    private suspend fun resolveIndexRoute() {
        if (indexRouteResolved) return
        indexRouteMutex.withLock {
            if (indexRouteResolved) return
            roomIndex = checkNotNull(indexChooser).choose(this)
            indexRouteResolved = true
        }
    }

    /** 12-S2: index.json as today's reader returns it, for the import into the tables (under the index lock). */
    internal suspend fun readIndexFilesForImport(): SavedThreadIndex = withIndexLockUnrouted { readSavedThreadIndexFromFilesUnlocked() }

    /**
     * 12-S2 (design 4-3): runs [block] - an add that writes the index - with the purge state's Mutex held, and on the
     * tables makes the index write check [discarded] inside its transaction (lock order: the index lock, held by the
     * caller, then that Mutex, then the transaction). Null when the check turned the add down. On index.json [block]
     * runs as before (the caller checked under the index lock).
     */
    private suspend fun <T> withPurgeCheckInIndexTransaction(
        discarded: ((String) -> Long) -> Boolean,
        block: suspend () -> T,
    ): T? {
        if (roomIndex == null) return block()
        val state = purgeState()
        return state.mutex.withLock {
            val nowCutoff: (String) -> Long = { identity -> purgeCutoffMillisLocked(state, identity) }
            pendingIndexTransactionCheck = { if (discarded(nowCutoff)) throw SavedThreadPurgedBeforeSaveException() }
            try {
                block()
            } catch (purged: SavedThreadPurgedBeforeSaveException) {
                null
            } finally {
                pendingIndexTransactionCheck = null
            }
        }
    }

    private suspend fun <T> withIndexLockUnrouted(block: suspend () -> T): T = withContext(AppDispatchers.io) {
        val result = ThreadStorageLockRegistry.withStorageLockOrNull(
            storageId = storageLockKey(indexRelativePath),
            waitTimeoutMillis = INDEX_LOCK_WAIT_TIMEOUT_MILLIS
        ) {
            val waited = indexMutex.withLockWithin(INDEX_LOCK_WAIT_TIMEOUT_MILLIS) {
                withTimeoutOrNull(INDEX_LOCK_OPERATION_TIMEOUT_MILLIS) {
                    IndexLockResult(block())
                } ?: throw IllegalStateException(
                    "Timed out while holding saved thread index lock after ${INDEX_LOCK_OPERATION_TIMEOUT_MILLIS}ms"
                )
            }
            when (waited) {
                is Waited.Ran -> waited.value
                Waited.GaveUp -> throw IllegalStateException(
                    "Timed out waiting for saved thread index lock after ${INDEX_LOCK_WAIT_TIMEOUT_MILLIS}ms"
                )
            }
        }
        if (result != null) {
            return@withContext result.value
        }
        throw IllegalStateException(
            "Timed out waiting for saved thread index lock after ${INDEX_LOCK_WAIT_TIMEOUT_MILLIS}ms"
        )
    }

    internal fun storageLockKey(relativePath: String): String {
        val baseLocationForLock = if (useSaveLocationApi) resolvedSaveLocation else null
        return buildThreadStorageLockKey(
            storageId = relativePath,
            baseDirectory = baseDirectory,
            baseSaveLocation = baseLocationForLock
        )
    }

    /** Records the last [purgeAllStorage] cutoff and leftovers until it completes (see [savedThreadPurgeMarkerPath]). */
    private val purgeMarkerPath: String get() = savedThreadPurgeMarkerPath(baseDirectory)

    private val legacyPurgeMarkerPath: String get() = legacySavedThreadPurgeMarkerPath(baseDirectory)

    private suspend fun deleteLegacyPurgeMarker() {
        if (legacyPurgeMarkerPath == purgeMarkerPath || !fileSystem.exists(legacyPurgeMarkerPath)) return
        fileSystem.delete(legacyPurgeMarkerPath).exceptionOrNull()?.let { error ->
            Logger.w("SavedThreadRepository", "Failed to delete the old purge marker: ${error.message}")
        }
    }

    /**
     * Reads the purge marker, moving one an older build left at [legacyPurgeMarkerPath]
     * into the private location first; the old copy is removed once the new one is
     * written. Callers hold the state's marker lock.
     */
    private suspend fun readPurgeMarkerUnlocked(): SavedThreadPurgeMarker? {
        if (useSaveLocationApi) return null
        if (fileSystem.exists(purgeMarkerPath)) {
            // A marker at the new location supersedes an old one: it lists everything left then.
            deleteLegacyPurgeMarker()
            return fileSystem.readStringWithin(purgeMarkerPath, indexByteLimit).getOrNull()?.let(::decodeSavedThreadPurgeMarker)
        }
        if (legacyPurgeMarkerPath == purgeMarkerPath || !fileSystem.exists(legacyPurgeMarkerPath)) return null
        val encoded = fileSystem.readStringWithin(legacyPurgeMarkerPath, indexByteLimit).getOrNull() ?: return null
        val legacy = decodeSavedThreadPurgeMarker(encoded)
        if (legacy == null) {
            deleteLegacyPurgeMarker()
            return null
        }
        fileSystem.writeString(purgeMarkerPath, encodeSavedThreadPurgeMarker(legacy))
            .onSuccess { deleteLegacyPurgeMarker() }
            .onFailure { Logger.w("SavedThreadRepository", "Failed to move the purge marker: ${it.message}") }
        return legacy
    }

    private suspend fun readPersistedPurgeCutoffMillis(): Long {
        val state = purgeState()
        return state.markerMutex.withLock { readPurgeMarkerUnlocked() }?.cutoffMillis ?: Long.MIN_VALUE
    }

    private suspend fun purgeState(): SavedThreadPurgeState =
        purgeStateCache ?: SavedThreadPurgeRegistry
            .stateFor(fileSystem, storageLockKey(indexRelativePath))
            .also { purgeStateCache = it }

    private suspend fun rootPurgeCutoffMillis(): Long =
        purgeState().let { state ->
            state.mutex.withLock {
                effectivePurgeCutoffMillis(
                    state.rootCutoffMillis,
                    state.rootCutoffMark,
                    Clock.System.now().toEpochMilliseconds()
                )
            }
        }

    /** Saves of [identityKey] started at or before this were deleted and must not be indexed. */
    private suspend fun purgeCutoffMillis(identityKey: String): Long = purgeState().let { state ->
        state.mutex.withLock { purgeCutoffMillisLocked(state, identityKey) }
    }

    /** [purgeCutoffMillis] with the state's Mutex already held. */
    private fun purgeCutoffMillisLocked(state: SavedThreadPurgeState, identityKey: String): Long {
        val nowMillis = Clock.System.now().toEpochMilliseconds()
        val threadCutoff = state.threadCutoffMillis[identityKey]?.let { cutoff ->
            effectivePurgeCutoffMillis(cutoff, state.threadCutoffMarks[identityKey], nowMillis)
        } ?: Long.MIN_VALUE
        return maxOf(
            effectivePurgeCutoffMillis(state.rootCutoffMillis, state.rootCutoffMark, nowMillis),
            threadCutoff
        )
    }

    /** Records [savesBefore] as deleted now (the delete operation calls it under the index lock). */
    internal suspend fun recordCutoffForDelete(savesBefore: SavesBeforeTheDelete) {
        when (savesBefore) {
            is SavesBeforeTheDelete.Of -> savesBefore.identityKeys.forEach { recordThreadPurgeCutoff(it) }
            SavesBeforeTheDelete.OfEverything -> purgeState().let { state ->
                state.mutex.withLock {
                    val nowMillis = Clock.System.now().toEpochMilliseconds()
                    if (nowMillis >= state.rootCutoffMillis) {
                        state.rootCutoffMillis = nowMillis
                        state.rootCutoffMark = kotlin.time.TimeSource.Monotonic.markNow()
                    }
                }
            }
        }
    }

    private suspend fun recordThreadPurgeCutoff(identityKey: String) {
        val state = purgeState()
        state.mutex.withLock {
            state.threadCutoffMillis.remove(identityKey)
            state.threadCutoffMillis[identityKey] = Clock.System.now().toEpochMilliseconds()
            state.threadCutoffMarks[identityKey] = kotlin.time.TimeSource.Monotonic.markNow()
            // Insertion order is cutoff order: drop the oldest, but only those old enough that no save started before
            // them can still be running (re-audit L21: a bulk delete of more than 1,024 threads dropped the first ones
            // at once, and a save still running for them could index its copy again). A hard cap bounds the memory.
            while (state.threadCutoffMillis.size > MAX_THREAD_PURGE_CUTOFFS) {
                val oldest = state.threadCutoffMillis.keys.first()
                val oldEnough = state.threadCutoffMarks[oldest]?.elapsedNow()?.let { it >= THREAD_PURGE_CUTOFF_MIN_AGE } ?: true
                if (!oldEnough && state.threadCutoffMillis.size <= MAX_THREAD_PURGE_CUTOFFS_HARD) break
                state.threadCutoffMillis.remove(oldest)
                state.threadCutoffMarks.remove(oldest)
            }
        }
    }

    /** Direct children of the root, by name, for the purge marker. */
    private suspend fun listRootChildrenForPurge(): List<String> {
        val prefix = baseDirectory.trimEnd('/') + "/"
        // A failed listing fails the purge before anything goes: taken as empty, the marker named nothing to finish,
        // and a purge killed half way left the folders it had not reached as they were.
        return fileSystem.listFiles(baseDirectory)
            .asSequence()
            .map { it.removePrefix(prefix) }
            .filter(::isRecoverableSavedThreadDirectory)
            .distinct()
            .take(MAX_ORPHAN_METADATA_SCAN_ENTRIES)
            .toList()
    }

    /**
     * Finishes a [purgeAllStorage] that a failure or a kill cut short. The read that
     * triggers it only loads the marker, so every leftover is hidden from
     * [loadThreadMetadata] at once (concurrent reads wait for that load, not for the
     * deletes); the leftovers are then deleted in the background (G4-2). Runs once per
     * process, and once more after a purge fails.
     */
    private suspend fun resumeInterruptedPurgeIfNeeded() {
        if (useSaveLocationApi) return
        val state = purgeState()
        if (state.mutex.withLock { state.interruptedPurgeResumeChecked }) return
        state.markerMutex.withLock {
            if (state.mutex.withLock { state.interruptedPurgeResumeChecked }) return
            // Best effort: a failure here must not fail the read that triggered it.
            val persisted = runSuspendCatchingNonCancellation { readPurgeMarkerUnlocked() }
                .onFailure { Logger.w("SavedThreadRepository", "Failed to read the purge marker: ${it.message}") }
                .getOrNull()
            val (marker, generation) = state.mutex.withLock {
                state.interruptedPurgeResumeChecked = true
                // Without a readable marker, what a failed purge of this process listed is still finished.
                val marker = persisted ?: state.pendingLeftovers.takeIf { it.isNotEmpty() }?.let { pending ->
                    SavedThreadPurgeMarker(state.pendingLeftoverCutoffMillis, pending.toList())
                }
                state.pendingLeftovers.clear()
                if (marker != null) {
                    state.pendingLeftovers.addAll(marker.leftovers)
                    state.pendingLeftoverCutoffMillis = marker.cutoffMillis
                }
                marker to state.markerGeneration
            }
            if (marker != null) {
                state.resumeJob = droppedEntryCleanupScope.launch {
                    runSuspendCatchingNonCancellation {
                        finishInterruptedPurge(state, marker, generation, markerPersisted = persisted != null)
                    }.onFailure {
                        Logger.w("SavedThreadRepository", "Failed to finish an interrupted purge: ${it.message}")
                    }
                }
            }
        }
    }

    /** Waits for the background part of [resumeInterruptedPurgeIfNeeded]; for tests. */
    internal suspend fun awaitInterruptedPurgeResume() {
        purgeState().resumeJob?.join()
    }

    /**
     * Deletes what [marker] listed, except the current index files and folders that a
     * save made after it re-used (indexed, busy, or with newer metadata). Holds no
     * repository-wide lock across the deletes: each item takes only its storage lock and
     * briefly the index lock. Stops when a newer purge ([SavedThreadPurgeState.markerGeneration])
     * took over. What still cannot be deleted stays listed and hidden.
     */
    private suspend fun finishInterruptedPurge(
        state: SavedThreadPurgeState,
        marker: SavedThreadPurgeMarker,
        generation: Long,
        markerPersisted: Boolean
    ) {
        suspend fun isCurrent() = state.mutex.withLock { state.markerGeneration == generation }
        val currentIndexFiles = setOf(indexRelativePath, "$indexRelativePath.backup")
        val remaining = mutableListOf<String>()
        val settled = mutableListOf<String>()
        suspend fun publishSettled() {
            if (settled.isEmpty()) return
            state.mutex.withLock {
                if (state.markerGeneration == generation) state.pendingLeftovers.removeAll(settled.toSet())
            }
            settled.clear()
        }
        marker.leftovers.forEachIndexed { position, name ->
            if (position % PURGE_RESUME_BATCH_SIZE == 0) {
                publishSettled()
                yield()
                if (!isCurrent()) return
            }
            // A deleted leftover stays hidden: a read may have loaded its metadata just before
            // the delete. One kept for a later save is shown again; an undeleted one stays listed.
            val outcome = if (name in currentIndexFiles) {
                PurgeLeftoverOutcome.KEPT
            } else {
                ThreadStorageLockRegistry.withStorageLockOrNull(
                    storageId = storageLockKey(name),
                    waitTimeoutMillis = 1_000L
                ) {
                    val indexed = withIndexLock {
                        readSavedThreadIndexUnlocked().threads.any { resolveSavedThreadStorageId(it) == name }
                    }
                    val reusedAfterPurge = indexed || readMetadataSavedAtOrNull(name)
                        ?.let { savedAt -> savedAt > marker.cutoffMillis } == true
                    if (reusedAfterPurge) {
                        PurgeLeftoverOutcome.KEPT
                    } else {
                        val error = deletePath(name).exceptionOrNull()
                        if (error != null && !isPathAlreadyDeleted(error)) {
                            PurgeLeftoverOutcome.UNDELETED
                        } else {
                            PurgeLeftoverOutcome.DELETED
                        }
                    }
                } ?: PurgeLeftoverOutcome.UNDELETED
            }
            when (outcome) {
                PurgeLeftoverOutcome.UNDELETED -> remaining += name
                PurgeLeftoverOutcome.KEPT -> settled += name
                PurgeLeftoverOutcome.DELETED -> Unit
            }
        }
        publishSettled()
        state.markerMutex.withLock {
            if (!isCurrent()) return
            // Another process may have finished or replaced this marker meanwhile.
            val onDisk = readPurgeMarkerUnlocked()
            val unchanged = if (onDisk != null) onDisk.cutoffMillis == marker.cutoffMillis else !markerPersisted
            if (!unchanged) return
            if (remaining.isEmpty()) {
                fileSystem.delete(purgeMarkerPath)
            } else {
                Logger.w("SavedThreadRepository", "Interrupted purge left ${remaining.size} item(s) undeleted")
                fileSystem.writeString(
                    purgeMarkerPath,
                    encodeSavedThreadPurgeMarker(SavedThreadPurgeMarker(marker.cutoffMillis, remaining))
                )
            }
        }
    }

    private suspend fun readMetadataSavedAtOrNull(storageId: String): Long? {
        if (!existsAt("$storageId/metadata.json")) return null
        return runSuspendCatchingNonCancellation {
            val encoded = readStringAtWithLimit("$storageId/metadata.json", MAX_SAVED_THREAD_METADATA_BYTES).getOrThrow()
            json.decodeStored<SavedThreadMetadata>(encoded).savedAt
        }.getOrNull()
    }

    /**
     * Whether [metadata] read from [path] belongs to a not yet deleted leftover of an
     * interrupted purge, and so to a thread the user already deleted.
     */
    private suspend fun isInterruptedPurgeLeftover(path: String, metadata: SavedThreadMetadata): Boolean {
        val storageId = path.substringBefore('/')
        val state = purgeState()
        val cutoff = state.mutex.withLock {
            if (storageId !in state.pendingLeftovers) return false
            state.pendingLeftoverCutoffMillis
        }
        if (metadata.savedAt > cutoff) return false
        return withIndexLock {
            readSavedThreadIndexUnlocked().threads.none { resolveSavedThreadStorageId(it) == storageId }
        }
    }

    private fun purgeIdentityKey(threadId: String, boardId: String?): String {
        return autoSaveRetentionKey(threadId, boardId)
    }


    private suspend fun findOrphanStorageIdsForHistoryIdentity(
        threadId: String,
        boardId: String?
    ): Set<String> {
        val targetIdentity = purgeIdentityKey(threadId, boardId)
        // Callers run on the UI scope when a history entry is swiped away, and
        // this may read thousands of metadata files. Only the identity is needed,
        // so skip decoding every post of every saved thread, and read each folder's
        // metadata once: later scans (and scans queued behind this one) use the cache.
        return orphanScanMutex.withLock {
            withContext(AppDispatchers.io + fileSystem.saveBatchContext()) {
                val children = listFilesAt("")
                    .take(MAX_ORPHAN_METADATA_SCAN_ENTRIES)
                    .map { it.trim().trim('/') }
                    .filter { it.isNotBlank() && !it.startsWith(indexRelativePath) }
                // Folders deleted since the last scan leave the cache.
                storageIdentityCache.keys.retainAll(children.toSet())
                // 12-S2 (design 4-5): on the tables, a folder read by an earlier process is not read again while its
                // metadata.json keeps the time it had then.
                val kept = roomIndex?.let { room -> folderIdentities ?: room.folderIdentities().also { folderIdentities = it } }
                val found = children.mapNotNullTo(linkedSetOf()) { storageId ->
                    val identity = storageIdentityCache[storageId] ?: run {
                        val metadataMtime = kept?.let { lastModifiedAt("$storageId/metadata.json") }
                        kept?.identityIfUnchanged(storageId, metadataMtime)?.let { known ->
                            if (storageIdentityCache.size < MAX_ORPHAN_METADATA_SCAN_ENTRIES) storageIdentityCache[storageId] = known
                            return@run known
                        }
                        val probed = readStringAtWithLimit(
                            "$storageId/metadata.json",
                            MAX_SAVED_THREAD_METADATA_BYTES
                        )
                            .getOrNull()
                            ?.let { encoded ->
                                runCatching {
                                    json.decodeFromString(SavedThreadIdentityProbe.serializer(), encoded)
                                }.getOrNull()
                            }
                            ?.takeIf { it.threadId.isNotBlank() }
                            ?: return@mapNotNullTo null
                        purgeIdentityKey(probed.threadId, probed.boardId).also {
                            if (storageIdentityCache.size < MAX_ORPHAN_METADATA_SCAN_ENTRIES) {
                                storageIdentityCache[storageId] = it
                            }
                            kept?.learnt(storageId, it, metadataMtime)
                        }
                    }
                    storageId.takeIf { identity == targetIdentity }
                }
                kept?.finishScan(children.toSet(), complete = children.size < MAX_ORPHAN_METADATA_SCAN_ENTRIES)
                found
            }
        }
    }

    private fun buildDeleteThreadOperationRequest(
        threadId: String,
        boardId: String?
    ): SavedThreadDeleteOperationRequest {
        return SavedThreadDeleteOperationRequest(
            backupIndexPath = "$indexRelativePath.${Clock.System.now().toEpochMilliseconds()}$OPERATION_BACKUP_THREAD_DELETE_SUFFIX",
            deletionErrorSubjectLabel = "thread directory(s)",
            indexUpdateFailureMessage =
                "Failed to update index after deleting thread $threadId. Index may be inconsistent.",
            selectThreadsToDelete = { index ->
                index.threads
                    .filter { isSameSavedThreadIdentity(it, threadId, boardId) }
                    .sortedByDescending { it.savedAt }
            },
            savesBefore = SavesBeforeTheDelete.Of(setOf(purgeIdentityKey(threadId, boardId))),
        )
    }

    private suspend inline fun <T> runSuspendCatchingNonCancellation(
        crossinline block: suspend () -> T
    ): Result<T> {
        return try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    internal fun logTotalSizeOverflow() {
        Logger.w("SavedThreadRepository", "Total size overflow detected, capping at Long.MAX_VALUE")
    }
}

/** The two metadata fields the orphan scan compares; the rest is ignored. */
@kotlinx.serialization.Serializable
private data class SavedThreadIdentityProbe(
    val threadId: String = "",
    val boardId: String? = null
)

private enum class PurgeLeftoverOutcome { DELETED, KEPT, UNDELETED }

/** The newest indexed save of a thread: its folder, and how many posts it holds. */
internal data class IndexedAutoSave(val storageId: String, val postCount: Int)
