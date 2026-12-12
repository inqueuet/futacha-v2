package com.valoser.futacha.shared.state.room.savedthread

import com.valoser.futacha.shared.repository.SavedThreadFolderIdentityTable

import com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher
import com.valoser.futacha.shared.util.Logger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withContext

/**
 * 12-S2 (design part 2, 0-2 5 and 4-5): what the orphan scan of the auto-save folder learnt - which thread each folder's
 * metadata.json belongs to - kept in saved_thread_folder_identity, so a new process does not read every metadata.json
 * again: a folder whose metadata.json still has the time it had when it was read keeps its identity; any other is read
 * again. Folders that went leave the table. The table only spares reads: a failure to read or write it is logged and
 * the scan reads the files as before.
 *
 * Used under SavedThreadRepository's orphan scan Mutex, one instance per repository.
 */
internal class SavedThreadFolderIdentities(private val tables: SavedThreadTablesAccess) : SavedThreadFolderIdentityTable {
    private var known: HashMap<String, SavedThreadFolderIdentityEntity>? = null
    private val changed = LinkedHashMap<String, SavedThreadFolderIdentityEntity>()

    /** The identity kept for [storageId], when its metadata.json's time is still [metadataMtime]. */
    override suspend fun identityIfUnchanged(storageId: String, metadataMtime: Long?): String? {
        if (metadataMtime == null) return null
        val row = loaded()[storageId] ?: return null
        return row.purgeIdentity.takeIf { row.metadataMtime == metadataMtime }
    }

    /** [storageId]'s metadata.json was read: [identity], as of [metadataMtime] (null: the time is not known, nothing kept). */
    override fun learnt(storageId: String, identity: String, metadataMtime: Long?) {
        if (metadataMtime == null) return
        val row = SavedThreadFolderIdentityEntity(storageId, identity, metadataMtime)
        if (known?.get(storageId) != row) changed[storageId] = row
    }

    /**
     * After a scan that listed [children] (every folder when [complete]): writes what changed, and drops the folders
     * that are gone, in one transaction.
     */
    override suspend fun finishScan(children: Set<String>, complete: Boolean) {
        val current = loaded()
        val gone = if (complete) current.keys.filterNot(children::contains) else emptyList()
        if (changed.isEmpty() && gone.isEmpty()) return
        val put = changed.values.toList()
        try {
            withContext(historyDatabaseDispatcher) {
                tables.inTransaction {
                    if (put.isNotEmpty()) put.chunked(SavedThreadTablesAccess.MAX_VARIABLES / 3).forEach(tables.dao::putFolderIdentities)
                    gone.chunked(SavedThreadTablesAccess.MAX_VARIABLES).forEach { tables.dao.deleteFolderIdentities(it) }
                }
            }
            put.forEach { current[it.storageId] = it }
            gone.forEach(current::remove)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w(TAG, "Keeping the folders' identities failed; the next scan reads them again: ${failure.message}")
            known = null
        } finally {
            changed.clear()
        }
    }

    private suspend fun loaded(): HashMap<String, SavedThreadFolderIdentityEntity> {
        known?.let { return it }
        val rows = try {
            withContext(historyDatabaseDispatcher) { tables.dao.folderIdentities() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w(TAG, "Reading the folders' identities failed; the scan reads the files: ${failure.message}")
            emptyList()
        }
        return HashMap<String, SavedThreadFolderIdentityEntity>(rows.size * 2).also { map ->
            rows.forEach { map[it.storageId] = it }
            known = map
        }
    }

    private companion object {
        const val TAG = "SavedThreadFolderIdentities"
    }
}
