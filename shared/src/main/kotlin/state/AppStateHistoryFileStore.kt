@file:MustUseReturnValues

package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.listFilesOrNothing
import com.valoser.futacha.shared.util.getFileSizeOrUnknown
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.readBytesWithin
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.util.ReadLimitExceededException
import com.valoser.futacha.shared.util.DecodeBudget
import com.valoser.futacha.shared.util.HeapHeadroom
import com.valoser.futacha.shared.util.fnv1a64
import com.valoser.futacha.shared.util.hex16
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.AutoSaveHistoryRegistry
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val HISTORY_FILE_STORE_DIR = "private/history_store"
private const val HISTORY_FILE_STORE_ENTRIES_DIR = "$HISTORY_FILE_STORE_DIR/entries"
private const val HISTORY_FILE_STORE_MANIFEST_PATH = "$HISTORY_FILE_STORE_DIR/manifest.json"
private const val HISTORY_FILE_STORE_MANIFEST_BACKUP_PATH = "$HISTORY_FILE_STORE_DIR/manifest.json.backup"
private const val HISTORY_FILE_STORE_VERSION = 2
private const val HISTORY_FILE_KEY_PREFIX_MAX_LENGTH = 48
private const val HISTORY_FILE_STORE_MAX_ENTRIES = APP_STATE_HISTORY_MAX_ENTRIES
private const val HISTORY_FILE_STORE_MAX_MANIFEST_BYTES = 8L * 1024L * 1024L
private const val HISTORY_FILE_STORE_MAX_ENTRY_BYTES = 2L * 1024L * 1024L
/** All entry files of one load together (an entry is about a kilobyte: 20,000 of them are some 20 MiB). */
internal const val HISTORY_FILE_STORE_MAX_TOTAL_BYTES = 96L * 1024L * 1024L
private const val HISTORY_FILE_STORE_MAX_KEY_LENGTH = 96
private const val HISTORY_FILE_STORE_MAX_IDENTITY_LENGTH = 8_192
private const val HISTORY_FILE_STORE_READ_PARALLELISM = 8
private const val HISTORY_FILE_STORE_TOMBSTONE = "{\"deleted\":true}"

/** Existing split history is unavailable, rather than an uninitialized store. */
internal class AppStateHistoryUnavailableException(cause: Throwable? = null) :
    IllegalStateException("保存済みの履歴の目録を読み込めませんでした。履歴は変更していません", cause)

@Serializable
private data class AppStateHistoryFileManifest(
    // Builds before independent backups omitted their default version=1.
    val version: Int = 1,
    val revision: Long = 0L,
    val orderedEntries: List<AppStateHistoryFileManifestEntry> = emptyList()
)

@Serializable
private data class AppStateHistoryFileManifestEntry(
    val key: String,
    val identity: String
)

internal class AppStateHistoryFileStore(
    private val fileSystem: FileSystem,
    private val json: Json,
    private val tag: String,
    /** Write limit; history mutations trim to it before reaching this store. */
    override val maxEntries: Int = APP_STATE_HISTORY_MAX_ENTRIES
) : AppStateHistoryStore {
    private val mutex = Mutex()

    /** What the entry files of one load may hold together; a test makes it small. */
    internal var loadBudgetBytes = HISTORY_FILE_STORE_MAX_TOTAL_BYTES

    /** The deletions kept across restarts, in their own file beside this store (not in its folder or manifest). */
    override fun tombstonePersistence(): AppStateHistoryTombstonePersistence = AppStateHistoryTombstoneFile(fileSystem, json, tag)
    private val _changes = MutableStateFlow(0L)
    override val changes: StateFlow<Long> = _changes
    private val cachedEntryContentHashes = mutableMapOf<String, String>()
    private val snapshotState = MutableStateFlow<List<ThreadHistoryEntry>?>(null)
    private var cachedSnapshot: List<ThreadHistoryEntry>?
        get() = snapshotState.value
        set(value) {
            snapshotState.value = value
            // R-2b: the auto-save size limit keeps the text of the threads in the history.
            AutoSaveHistoryRegistry.publish(fileSystem, value, unreadableEntries.isEmpty() && undecodableEntries.isEmpty())
        }
    private var cachedManifest: AppStateHistoryFileManifest? = null
    private val cachedEntriesByKey = HashMap<String, ThreadHistoryEntry>()
    private val manifestEntryByIdentity = mutableMapOf<String, AppStateHistoryFileManifestEntry>()
    private var legacyHistoryCleared = false
    /** The backup missed the last change of the threads in it (its write failed); written again at the next write. */
    private var backupBehind = false

    /**
     * Manifest entries whose file exists but could not be read (an I/O failure, not a missing
     * or oversized file). They are left out of the in-memory history, but must stay in the
     * manifest and on disk: dropping them let the next write delete the file, so a read that
     * failed once lost the entry for good. They are tried again at the next start.
     */
    private val unreadableEntries = LinkedHashMap<String, AppStateHistoryFileManifestEntry>()

    /**
     * Manifest entries whose file was read but does not decode, or is over the size limit. Kept in the manifest and on
     * disk like [unreadableEntries] (the next change of any other thread deleted the file, the only copy), but counted
     * apart: the move into the database takes their bytes along as skipped rows, and does not wait for a better read.
     */
    private val undecodableEntries = LinkedHashMap<String, AppStateHistoryFileManifestEntry>()

    override suspend fun readHistorySnapshot(
        clearLegacyHistoryJson: (suspend () -> Unit)?,
        readLegacyHistoryJson: suspend () -> String?
    ): List<ThreadHistoryEntry> {
        snapshotState.value?.let { return it }
        var splitStoreVerified = false
        val snapshot = mutex.withLockOnIo {
            cachedSnapshot?.let { return@withLockOnIo it }
            withContext(AppDispatchers.io) {
                val manifest = readManifestOrNull()
                if (manifest != null) {
                    cachedManifest = manifest
                    manifest.orderedEntries.forEach { manifestEntryByIdentity[it.identity] = it }
                    return@withContext readHistoryFromManifest(manifest).also {
                        cachedSnapshot = it
                        splitStoreVerified = it.size == manifest.orderedEntries.size
                    }
                }
                val legacyHistory = readLegacyHistory(readLegacyHistoryJson)
                    // No manifest and no legacy preference means initialization has not
                    // necessarily finished yet. Do not cache this provisional empty value:
                    // seedIfEmpty may publish the legacy JSON immediately afterwards.
                    ?: return@withContext emptyList()
                if (legacyHistory.isNotEmpty()) {
                    runSuspendCatchingPreservingCancellation {
                        persistHistorySnapshotLocked(legacyHistory)
                        splitStoreVerified = verifyPersistedSplitStoreLocked()
                    }.onFailure { error ->
                        Logger.e(tag, "Failed to migrate legacy history JSON into split store", error)
                    }
                }
                legacyHistory.also { cachedSnapshot = it }
            }
        }
        if (splitStoreVerified && clearLegacyHistoryJson != null) {
            clearMigratedLegacyHistory(clearLegacyHistoryJson, readLegacyHistoryJson)
        }
        return snapshot
    }

    /**
     * Re-reads the manifest and every entry just written, so the legacy copy is
     * only dropped once the split files alone can reproduce the history.
     */
    private suspend fun verifyPersistedSplitStoreLocked(): Boolean {
        val manifest = readManifestOrNull() ?: return false
        return readHistoryFromManifest(manifest).size == manifest.orderedEntries.size
    }

    /**
     * Once the split store is readable, the legacy history_json blob is dead
     * weight: DataStore rewrites it on every preference write, iOS decodes it on
     * each launch, and if both manifests were later lost it would resurrect
     * migrated (possibly since-deleted) entries. Replace it with the explicit
     * empty value, which also keeps seedIfEmpty from reseeding the key.
     */
    private suspend fun clearMigratedLegacyHistory(
        clearLegacyHistoryJson: suspend () -> Unit,
        readLegacyHistoryJson: suspend () -> String?
    ) {
        if (legacyHistoryCleared) return
        runSuspendCatchingPreservingCancellation {
            val raw = readLegacyHistoryJson()
            if (raw != null && raw.trim() != "[]") {
                clearLegacyHistoryJson()
            }
            legacyHistoryCleared = true
        }.onFailure { error ->
            Logger.w(tag, "Failed to clear migrated legacy history JSON: ${error.message}")
        }
    }

    override suspend fun persistHistorySnapshot(history: List<ThreadHistoryEntry>) {
        mutex.withLockOnIo {
            withContext(AppDispatchers.io) {
                persistHistorySnapshotLocked(history)
            }
        }
    }

    /**
     * 12-S3 (design part 2, 3-3): this store's history as the import into the history tables takes it, right after
     * [readHistorySnapshot] returned [snapshot]: each readable entry with the identity its manifest gives it, in the
     * manifest's order, and the entries the reading dropped - a missing file (its name only), one over 2 MiB (its
     * bytes), one that does not decode (its bytes) - so the import keeps them instead of dropping them. An entry whose
     * file is there but could not be read now ([unreadable]) stops the import this time, as this store keeps it for
     * the next start. Without a manifest (no split store, or the old history_json could not be written into one) the
     * identities are made as a write would make them.
     */
    internal suspend fun readImportSource(snapshot: List<ThreadHistoryEntry>): HistoryImportSource = mutex.withLockOnIo {
        withContext(AppDispatchers.io) {
            val manifest = cachedManifest
                ?: return@withContext HistoryImportSource(
                    rows = snapshot.mapIndexed { index, entry ->
                        historyEntryIdentity(entry).ifBlank { buildFallbackHistoryIdentity(index, entry) } to entry
                    },
                    skipped = emptyList(),
                    unreadable = 0,
                    tooMany = false,
                    fromManifest = false,
                )
            val rows = manifest.orderedEntries.mapNotNull { entry -> cachedEntriesByKey[entry.key]?.let { entry.identity to it } }
            var unreadable = unreadableEntries.size
            var keptTotal = 0L
            val skipped = manifest.orderedEntries
                .filter { it.key !in cachedEntriesByKey && it.key !in unreadableEntries }
                .mapNotNull { entry ->
                    val path = historyEntryPath(entry.key)
                    if (!fileSystem.exists(path)) return@mapNotNull HistoryImportSkip(entry.key, "missing", ByteArray(0))
                    // Every skipped file is kept whole until it is stored, all of them at once: the check counts the
                    // ones already kept with this one (each checked alone, many files just under the limit added up
                    // past it), and a set that would not fit is refused with a message instead of running out of memory.
                    HeapHeadroom.require(keptTotal + fileSystem.getFileSizeOrUnknown(path).coerceAtLeast(0L) * 2)
                    // Kept whole on purpose, an oversized one too (stored as "too_large"); the memory is checked above.
                    // The limit is the file system's own: past it the file cannot be read at all, as before.
                    val raw = fileSystem.readBytesWithin(path, com.valoser.futacha.shared.util.MAX_FILE_SYSTEM_FILE_SIZE).getOrElse {
                        unreadable++
                        return@mapNotNull null
                    }
                    keptTotal += raw.size
                    HistoryImportSkip(entry.key, if (raw.size > HISTORY_FILE_STORE_MAX_ENTRY_BYTES) "too_large" else "undecodable", raw)
                }
            HistoryImportSource(rows, skipped, unreadable, tooMany = manifest.orderedEntries.size > HISTORY_FILE_STORE_MAX_ENTRIES)
        }
    }

    /**
     * The history the legacy preference holds. One that cannot be decoded is kept first as a private file of its own,
     * named by its content (a second read writes nothing new), and only then read as empty: it was read as an empty history,
     * and the migration then cleared the preference with no copy kept (CLAUDE.md, failures 6). When the copy cannot be
     * written, the read fails, so nothing is written over the history.
     */
    private suspend fun readLegacyHistory(
        readLegacyHistoryJson: suspend () -> String?
    ): List<ThreadHistoryEntry>? {
        val raw = readLegacyHistoryJson() ?: return null
        if (raw.isBlank()) return emptyList()
        val decoded = withContext(AppDispatchers.io) { decodeAppStateHistoryOrNull(raw, json, tag) }
        if (decoded != null) return decoded
        val rescued = "$HISTORY_RESCUE_DIRECTORY/history-${historyRescueName(raw)}.json"
        if (!fileSystem.exists(rescued)) fileSystem.writeString(rescued, raw).getOrThrow()
        Logger.w(tag, "Kept an unreadable legacy history aside: $rescued")
        return emptyList()
    }

    private suspend fun readHistoryFromManifest(
        manifest: AppStateHistoryFileManifest
    ): List<ThreadHistoryEntry> {
        if (manifest.orderedEntries.isEmpty()) return emptyList()
        if (manifest.orderedEntries.size > HISTORY_FILE_STORE_MAX_ENTRIES) {
            Logger.e(tag, "Split history manifest contains too many entries", null)
            return emptyList()
        }
        val entriesByKey = mutableMapOf<String, ThreadHistoryEntry>()
        unreadableEntries.clear()
        undecodableEntries.clear()
        // Up to 20,000 entry files were read one after another at every start. The files are read
        // and decoded a few at a time; the results are applied below in manifest order, and
        // the caches and the unreadable set are only touched there, from this one coroutine.
        val gate = Semaphore(HISTORY_FILE_STORE_READ_PARALLELISM)
        // All the entry files together, not only each one: 20,000 files each under its limit added up past the memory.
        val budget = DecodeBudget(loadBudgetBytes)
        val loads = coroutineScope {
            manifest.orderedEntries.map { entry ->
                async { gate.withPermit { loadHistoryEntryFile(entry, budget) } }
            }.awaitAll()
        }
        val snapshot = loads.mapNotNull { load ->
            val entry = load.manifestEntry
            if (load.readError != null) {
                Logger.w(tag, "Invalid split history entry '${entry.key}': ${load.readError.message}")
                when (load.keep) {
                    KeptEntry.NONE -> Unit
                    KeptEntry.UNREADABLE -> unreadableEntries[entry.key] = entry
                    KeptEntry.UNDECODABLE -> undecodableEntries[entry.key] = entry
                }
                return@mapNotNull null
            }
            cachedEntryContentHashes[entry.key] = load.contentHash.orEmpty()
            load.decodeError?.let { error ->
                Logger.e(tag, "Failed to decode split history entry '${entry.key}'", error)
                undecodableEntries[entry.key] = entry
            }
            load.decoded?.also { entriesByKey[entry.key] = it }
        }
        cachedEntriesByKey.clear()
        cachedEntriesByKey.putAll(entriesByKey)
        return snapshot
    }

    /** Not kept: its file is not there. See [unreadableEntries] and [undecodableEntries]. */
    private enum class KeptEntry { NONE, UNREADABLE, UNDECODABLE }

    private class HistoryEntryLoad(
        val manifestEntry: AppStateHistoryFileManifestEntry,
        val readError: Throwable? = null,
        /** How an entry not shown is kept. */
        val keep: KeptEntry = KeptEntry.NONE,
        val contentHash: String? = null,
        val decoded: ThreadHistoryEntry? = null,
        val decodeError: Throwable? = null
    )

    /** Reads and decodes one entry file; touches no shared state. */
    private suspend fun loadHistoryEntryFile(entry: AppStateHistoryFileManifestEntry, budget: DecodeBudget): HistoryEntryLoad {
        val path = historyEntryPath(entry.key)
        val raw = readBoundedString(path, HISTORY_FILE_STORE_MAX_ENTRY_BYTES, budget).getOrElse { error ->
            // A file that is there is kept: an oversized one as it is, anything else for a later read that may succeed.
            // A lookup that fails keeps it too: dropped, the next write would remove a file that may be there.
            val keep = when {
                fileSystem.presence(path) == FilePresence.Missing -> KeptEntry.NONE
                error is IllegalArgumentException -> KeptEntry.UNDECODABLE
                else -> KeptEntry.UNREADABLE
            }
            return HistoryEntryLoad(entry, readError = error, keep = keep)
        }
        val decoded = withContext(AppDispatchers.io) {
            runCatching { json.decodeFromString(ThreadHistoryEntry.serializer(), raw) }
        }
        return HistoryEntryLoad(
            manifestEntry = entry,
            contentHash = fnv1a64Hex(raw),
            decoded = decoded.getOrNull(),
            decodeError = decoded.exceptionOrNull()
        )
    }

    private suspend fun persistHistorySnapshotLocked(history: List<ThreadHistoryEntry>) {
        // Last line of defence: the coordinator trims before writing.
        require(history.size <= maxEntries) {
            "History contains too many entries"
        }
        fileSystem.createDirectory(HISTORY_FILE_STORE_DIR).getOrThrow()
        fileSystem.createDirectory(HISTORY_FILE_STORE_ENTRIES_DIR).getOrThrow()

        val previousManifest = cachedManifest ?: readManifestOrNull()
        val previousEntries = previousManifest?.orderedEntries.orEmpty()
        // One pass: resolve keys, write changed entries and compare the order.
        // A typical change touches one row, so everything else is a reference
        // comparison instead of repeated full-list mapping and set building.
        val activeKeys = HashSet<String>(history.size * 2)
        val manifestEntries = ArrayList<AppStateHistoryFileManifestEntry>(history.size)
        var orderUnchanged = previousManifest != null
        history.forEachIndexed { index, entry ->
            val identity = historyEntryIdentity(entry).ifBlank {
                buildFallbackHistoryIdentity(index, entry)
            }
            val descriptor = manifestEntryByIdentity.getOrPut(identity) {
                AppStateHistoryFileManifestEntry(historyFileKey(identity), identity)
            }
            val key = descriptor.key
            writeHistoryEntryIfChanged(key, entry)
            if (activeKeys.add(key)) {
                if (orderUnchanged && previousEntries.getOrNull(manifestEntries.size)?.key != key) {
                    orderUnchanged = false
                }
                manifestEntries += descriptor
            }
        }
        if (history.isEmpty()) {
            unreadableEntries.clear()
            undecodableEntries.clear()
        } else if (unreadableEntries.isNotEmpty() || undecodableEntries.isNotEmpty()) {
            // An entry that is active again was rewritten; the rest stay in the manifest (and
            // so are never treated as stale) behind the readable history.
            unreadableEntries.keys.removeAll(activeKeys)
            undecodableEntries.keys.removeAll(activeKeys)
            for (descriptor in unreadableEntries.values + undecodableEntries.values) {
                if (manifestEntries.size >= HISTORY_FILE_STORE_MAX_ENTRIES) break
                if (activeKeys.add(descriptor.key)) {
                    if (orderUnchanged && previousEntries.getOrNull(manifestEntries.size)?.key != descriptor.key) {
                        orderUnchanged = false
                    }
                    manifestEntries += descriptor
                }
            }
        }
        orderUnchanged = orderUnchanged && manifestEntries.size == previousEntries.size
        val previousKeys = if (orderUnchanged) activeKeys else previousEntries.mapTo(HashSet()) { it.key }
        val membershipChanged = !orderUnchanged && previousKeys != activeKeys

        if (history.isEmpty() || !orderUnchanged) {
            val nextManifest = AppStateHistoryFileManifest(
                version = HISTORY_FILE_STORE_VERSION,
                revision = (previousManifest?.revision ?: 0L) + 1L,
                orderedEntries = manifestEntries
            )
            val encodedManifest = json.encodeToString(AppStateHistoryFileManifest.serializer(), nextManifest)
            require(encodedManifest.encodeToByteArray().size.toLong() <= HISTORY_FILE_STORE_MAX_MANIFEST_BYTES) {
                "History manifest is too large"
            }
            fileSystem.writeString(HISTORY_FILE_STORE_MANIFEST_PATH, encodedManifest).getOrThrow()
            cachedManifest = nextManifest
            if (history.isEmpty()) {
                // A stale backup is a recovery source. Clearing is not durable
                // until both manifests explicitly point at the empty set.
                fileSystem.writeString(HISTORY_FILE_STORE_MANIFEST_BACKUP_PATH, encodedManifest).getOrThrow()
            } else if (membershipChanged || backupBehind) {
                updateManifestBackup(encodedManifest)
            }
            // A reorder only (a thread in the history opened again) leaves the backup: it was written in full on every
            // reorder, up to megabytes twice (L135). As a recovery source it still holds every thread, in an older order;
            // a backup that missed a change of the threads (its write failed) is written again at the next write.
        }

        if (history.isEmpty()) {
            deleteAllHistoryEntryFiles()
            cachedEntriesByKey.clear()
        } else if (membershipChanged) {
            deleteStaleHistoryEntries(previousKeys = previousKeys, activeKeys = activeKeys)
        }
        cachedSnapshot = history.toList()
        if (manifestEntryByIdentity.size != manifestEntries.size) {
            manifestEntryByIdentity.keys.retainAll(manifestEntries.mapTo(HashSet()) { it.identity })
        }
        _changes.value = _changes.value + 1L
    }

    /**
     * Writes [entry] unless the file already holds it. [cachedEntriesByKey] is
     * updated per entry, right after its file is known to match, so a failure
     * part-way never claims content that is not on disk.
     */
    private suspend fun writeHistoryEntryIfChanged(key: String, entry: ThreadHistoryEntry) {
        if (cachedEntriesByKey[key] == entry && cachedEntryContentHashes[key] != null) return
        val path = historyEntryPath(key)
        val encoded = json.encodeToString(ThreadHistoryEntry.serializer(), entry)
        require(encoded.encodeToByteArray().size.toLong() <= HISTORY_FILE_STORE_MAX_ENTRY_BYTES) {
            "History entry is too large"
        }
        val contentHash = fnv1a64Hex(encoded)
        if (cachedEntryContentHashes[key] != contentHash &&
            (cachedEntryContentHashes[key] != null || readCurrentEntryHash(path) != contentHash)) {
            cachedEntriesByKey.remove(key)
            fileSystem.writeString(path, encoded)
                .onFailure {
                    // A failed write may leave the file partially written;
                    // forget the known hash so the next write re-checks disk.
                    cachedEntryContentHashes.remove(key)
                }
                .getOrThrow()
        }
        cachedEntryContentHashes[key] = contentHash
        cachedEntriesByKey[key] = entry
    }

    /** Writes an independent current backup; entry-only changes skip this write. */
    private suspend fun updateManifestBackup(encodedManifest: String) {
        // A hard link aliases the live manifest: in-place corruption destroys
        // both recovery sources. The local file systems writeString atomically,
        // so this replaces even a backup linked by an older build independently.
        fileSystem.writeString(HISTORY_FILE_STORE_MANIFEST_BACKUP_PATH, encodedManifest)
            .onSuccess { backupBehind = false }
            .onFailure { error ->
                backupBehind = true
                Logger.w(tag, "Failed to update split history manifest backup: ${error.message}")
            }
    }

    private suspend fun readCurrentEntryHash(path: String): String? {
        val raw = readBoundedString(path, HISTORY_FILE_STORE_MAX_ENTRY_BYTES).getOrNull() ?: return null
        return fnv1a64Hex(raw)
    }

    private suspend fun deleteStaleHistoryEntries(
        previousKeys: Set<String>,
        activeKeys: Set<String>
    ) {
        previousKeys
            .filterNot { it in activeKeys }
            .forEach { key ->
                fileSystem.delete(historyEntryPath(key)).onFailure { error ->
                    fileSystem.writeString(historyEntryPath(key), HISTORY_FILE_STORE_TOMBSTONE).onFailure { invalidation ->
                        Logger.e(tag, "Failed to invalidate a deleted history entry '$key'", invalidation)
                    }
                    Logger.w(tag, "Failed to delete stale split history entry '$key': ${error.message}")
                }
                cachedEntryContentHashes.remove(key)
                cachedEntriesByKey.remove(key)
            }
    }

    private suspend fun deleteAllHistoryEntryFiles() {
        val recursiveDelete = fileSystem.deleteRecursively(HISTORY_FILE_STORE_ENTRIES_DIR)
        if (recursiveDelete.isSuccess) {
            cachedEntryContentHashes.clear()
            return
        }
        recursiveDelete.exceptionOrNull()?.let { error ->
            Logger.w(tag, "Failed to recursively delete split history entries: ${error.message}")
        }
        // Best-effort fallback for providers that cannot remove a directory
        // recursively but still support deleting its direct children.
        // A clean-up: a folder that cannot be listed leaves its files for the next clear.
        val fileNames = fileSystem.listFilesOrNothing(HISTORY_FILE_STORE_ENTRIES_DIR)
        fileNames.asSequence().take(HISTORY_FILE_STORE_MAX_ENTRIES * 2).forEach { fileName ->
            fileSystem.delete("$HISTORY_FILE_STORE_ENTRIES_DIR/$fileName")
                .onFailure { error ->
                    fileSystem.writeString("$HISTORY_FILE_STORE_ENTRIES_DIR/$fileName", HISTORY_FILE_STORE_TOMBSTONE)
                        .onFailure { Logger.e(tag, "Failed to invalidate cleared history entry", it) }
                    Logger.w(tag, "Failed to delete split history orphan '$fileName': ${error.message}")
                }
        }
        cachedEntryContentHashes.clear()
    }

    private suspend fun readManifestOrNull(): AppStateHistoryFileManifest? {
        val main = readManifestFile(HISTORY_FILE_STORE_MANIFEST_PATH)
        main.manifest?.let { return upgradeLegacyManifestBackup(it) }
        val backup = readManifestFile(HISTORY_FILE_STORE_MANIFEST_BACKUP_PATH)
        backup.manifest?.let { return upgradeLegacyManifestBackup(it) }
        // Only a genuinely absent split store may fall back to legacy JSON.
        // Do not cache [], re-import stale legacy data, or replace an unreadable
        // manifest on the next mutation. A later read can retry without restart.
        if (main == ManifestRead.Absent && backup == ManifestRead.Absent) return null
        // Both are there but broken (read, not decodable): a later read would find them broken again, and the history
        // would never come, so a mode switch, the export and clearing waited for ever (L134). The manifest is made
        // again from the entry files, newest visit first. A read that failed (it may pass later) still waits.
        if (main != ManifestRead.Unreadable && backup != ManifestRead.Unreadable) {
            rebuildManifestFromEntries()?.let { return it }
        }
        throw AppStateHistoryUnavailableException()
    }

    /**
     * The manifest made again from the entry files on disk, newest visit first, written as a fresh pair (a failed
     * write still lets this start read the history). Null when entry files are there but none can be read: that may
     * pass, so nothing is replaced.
     */
    private suspend fun rebuildManifestFromEntries(): AppStateHistoryFileManifest? {
        val names = runSuspendCatchingPreservingCancellation {
            if (fileSystem.exists(HISTORY_FILE_STORE_ENTRIES_DIR)) fileSystem.listFiles(HISTORY_FILE_STORE_ENTRIES_DIR) else emptyList()
        }.getOrElse { error ->
            Logger.w(tag, "Failed to list split history entries: ${error.message}")
            return null
        }
        val keys = names.filter { it.endsWith(".json") }.map { it.removeSuffix(".json") }
            .filter { it.length in 1..HISTORY_FILE_STORE_MAX_KEY_LENGTH && '/' !in it && '\\' !in it }
        val gate = Semaphore(HISTORY_FILE_STORE_READ_PARALLELISM)
        // Read a slice at a time, so a folder of many leftover files does not hold every read at once.
        val loaded = ArrayList<Pair<String, ThreadHistoryEntry>>()
        // Files that are there but could not be read now (a read error, not broken contents): they may read later.
        val unread = ArrayList<String>()
        val budget = DecodeBudget(loadBudgetBytes)
        for (slice in keys.chunked(HISTORY_FILE_STORE_REBUILD_SLICE)) {
            coroutineScope {
                slice.map { key ->
                    async {
                        gate.withPermit {
                            val path = historyEntryPath(key)
                            val raw = readBoundedString(path, HISTORY_FILE_STORE_MAX_ENTRY_BYTES, budget).getOrElse { error ->
                                // As the normal read: an oversized or missing file is gone for good, any other failure
                                // on a file that is there may pass.
                                val retry = error !is IllegalArgumentException &&
                                    fileSystem.presence(path) != FilePresence.Missing
                                return@withPermit if (retry) RebuiltEntry.Unread(key) else null
                            }
                            if (raw == HISTORY_FILE_STORE_TOMBSTONE) return@withPermit null
                            withContext(AppDispatchers.io) {
                                runCatching { json.decodeFromString(ThreadHistoryEntry.serializer(), raw) }.getOrNull()
                            }?.let { RebuiltEntry.Read(key, it) }
                        }
                    }
                }.awaitAll().forEach { result ->
                    when (result) {
                        is RebuiltEntry.Read -> loaded += result.key to result.entry
                        is RebuiltEntry.Unread -> unread += result.key
                        null -> Unit
                    }
                }
            }
        }
        // Nothing read, and some could not be read now: that may pass, so nothing is replaced yet.
        if (loaded.isEmpty() && unread.isNotEmpty()) return null
        val seen = HashSet<String>()
        val readEntries = loaded.sortedByDescending { (_, entry) -> entry.lastVisitedEpochMillis }
            .mapNotNull { (key, entry) ->
                val identity = historyEntryIdentity(entry).ifBlank { "entry::rebuilt::$key" }
                if (seen.add(identity)) AppStateHistoryFileManifestEntry(key, identity) else null
            }
        // The files that could not be read now stay named in the manifest (after the others: their time is not known),
        // as an unreadable entry of a normal manifest is kept: the read of the history skips them until they read
        // again. Left out, they were lost for good once this manifest was written (the next start reads it, not the
        // files).
        val orderedEntries = (readEntries + unread.map { AppStateHistoryFileManifestEntry(it, "entry::unread::$it") })
            .take(HISTORY_FILE_STORE_MAX_ENTRIES)
        val rebuilt = AppStateHistoryFileManifest(version = HISTORY_FILE_STORE_VERSION, revision = 1L, orderedEntries = orderedEntries)
        runSuspendCatchingPreservingCancellation {
            val encoded = json.encodeToString(AppStateHistoryFileManifest.serializer(), rebuilt)
            require(encoded.encodeToByteArray().size.toLong() <= HISTORY_FILE_STORE_MAX_MANIFEST_BYTES) {
                "Rebuilt history manifest exceeds the read limit"
            }
            fileSystem.writeString(HISTORY_FILE_STORE_MANIFEST_BACKUP_PATH, encoded).getOrThrow()
            fileSystem.writeString(HISTORY_FILE_STORE_MANIFEST_PATH, encoded).getOrThrow()
        }.onFailure { error ->
            Logger.w(tag, "Failed to write the rebuilt history manifest: ${error.message}")
        }
        Logger.w(tag, "Rebuilt the broken history manifest from ${orderedEntries.size} entry files")
        return rebuilt
    }

    private suspend fun upgradeLegacyManifestBackup(manifest: AppStateHistoryFileManifest): AppStateHistoryFileManifest {
        if (manifest.version >= HISTORY_FILE_STORE_VERSION) return manifest
        val upgraded = manifest.copy(version = HISTORY_FILE_STORE_VERSION)
        val encoded = json.encodeToString(AppStateHistoryFileManifest.serializer(), upgraded)
        return runSuspendCatchingPreservingCancellation {
            require(encoded.encodeToByteArray().size.toLong() <= HISTORY_FILE_STORE_MAX_MANIFEST_BYTES) {
                "Upgraded history manifest exceeds the read limit"
            }
            // Break an old shared inode before marking the live manifest as
            // upgraded. Read-only/full storage must still allow readable history.
            fileSystem.writeString(HISTORY_FILE_STORE_MANIFEST_BACKUP_PATH, encoded).getOrThrow()
            fileSystem.writeString(HISTORY_FILE_STORE_MANIFEST_PATH, encoded).getOrThrow()
            upgraded
        }.onFailure { error ->
            Logger.w(tag, "Failed to separate legacy history manifest backup: ${error.message}")
        }.getOrDefault(manifest)
    }

    /** A manifest file: read, absent, there but not readable now, or read but broken. */
    private sealed interface ManifestRead {
        val manifest: AppStateHistoryFileManifest? get() = null
        class Loaded(override val manifest: AppStateHistoryFileManifest) : ManifestRead
        data object Absent : ManifestRead
        data object Unreadable : ManifestRead
        data object Broken : ManifestRead
    }

    private suspend fun readManifestFile(path: String): ManifestRead {
        if (!fileSystem.exists(path)) return ManifestRead.Absent
        val raw = readBoundedString(path, HISTORY_FILE_STORE_MAX_MANIFEST_BYTES).getOrElse { error ->
            Logger.w(tag, "Failed to read split history manifest '$path': ${error.message}")
            // Over the size limit is broken for good; anything else may pass on a later read.
            return if (error is IllegalArgumentException) ManifestRead.Broken else ManifestRead.Unreadable
        }
        return decodeManifest(path, raw)?.let(ManifestRead::Loaded) ?: ManifestRead.Broken
    }

    private suspend fun decodeManifest(path: String, raw: String): AppStateHistoryFileManifest? {
        return withContext(AppDispatchers.io) {
            runCatching {
                json.decodeStored(AppStateHistoryFileManifest.serializer(), raw)
            }
        }.onFailure { error ->
            Logger.e(tag, "Failed to decode split history manifest '$path'", error)
        }.getOrNull()?.takeIf { manifest ->
            val entries = manifest.orderedEntries
            entries.size <= HISTORY_FILE_STORE_MAX_ENTRIES &&
                entries.all { entry ->
                    entry.key.length in 1..HISTORY_FILE_STORE_MAX_KEY_LENGTH &&
                        '/' !in entry.key && '\\' !in entry.key &&
                        entry.identity.length <= HISTORY_FILE_STORE_MAX_IDENTITY_LENGTH
                } &&
                entries.mapTo(hashSetOf()) { it.key }.size == entries.size
        }
    }

    /**
     * A file over [maxBytes] fails with an [IllegalArgumentException] (taken for damaged); one refused because
     * [budget] is used up fails otherwise (the file is kept, see [loadHistoryEntryFile]).
     */
    private suspend fun readBoundedString(path: String, maxBytes: Long, budget: DecodeBudget? = null): Result<String> =
        fileSystem.readStringWithin(path, maxBytes, budget).recoverCatching { failure ->
            if (failure is ReadLimitExceededException) throw IllegalArgumentException("File exceeds its permitted size", failure)
            throw failure
        }

    private fun historyEntryPath(key: String): String {
        return "$HISTORY_FILE_STORE_ENTRIES_DIR/$key.json"
    }

    private fun buildFallbackHistoryIdentity(index: Int, entry: ThreadHistoryEntry): String {
        val encoded = json.encodeToString(ThreadHistoryEntry.serializer(), entry)
        return "entry::$index::${fnv1a64Hex(encoded)}"
    }
}

/** 12-S3: see [AppStateHistoryFileStore.readImportSource]. */
internal class HistoryImportSource(
    /** Identity and entry, in order. */
    val rows: List<Pair<String, ThreadHistoryEntry>>,
    val skipped: List<HistoryImportSkip>,
    /** Entries whose file is there but could not be read now. */
    val unreadable: Int,
    /** More entries than the reader accepts: the reader shows none; the import leaves the source as it is. */
    val tooMany: Boolean,
    /** False when there is no split store: the rows came from history_json only, with no file kept beside them. */
    val fromManifest: Boolean = true,
)

internal class HistoryImportSkip(val name: String, val reason: String, val raw: ByteArray)

private fun historyFileKey(identity: String): String {
    val prefix = identity
        .lowercase()
        .map { char ->
            when {
                char in 'a'..'z' -> char
                char in '0'..'9' -> char
                else -> '_'
            }
        }
        .joinToString("")
        .trim('_')
        .cutText(HISTORY_FILE_KEY_PREFIX_MAX_LENGTH)
        .ifBlank { "entry" }
    return "$prefix-${fnv1a64Hex(identity)}"
}

internal fun fnv1a64Hex(value: String): String = fnv1a64(value.encodeToByteArray()).hex16()

/** One entry file as the manifest is made again from the files. */
private sealed interface RebuiltEntry {
    val key: String
    class Read(override val key: String, val entry: ThreadHistoryEntry) : RebuiltEntry
    class Unread(override val key: String) : RebuiltEntry
}

/** How many entry files the rebuild of the manifest reads in one go. */
private const val HISTORY_FILE_STORE_REBUILD_SLICE = 64

/** Where an unreadable legacy history is kept, as private files the person's data rescue can find. */
internal const val HISTORY_RESCUE_DIRECTORY = "private/history_rescue"

/** The name of a kept history: its content's hash, so the same text is kept once. */
internal fun historyRescueName(raw: String): String = com.valoser.futacha.shared.util.fnv1a64OfUtf16Units(raw).toString(16).padStart(16, '0')
