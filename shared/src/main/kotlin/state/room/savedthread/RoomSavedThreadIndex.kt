package com.valoser.futacha.shared.state.room.savedthread

import com.valoser.futacha.shared.repository.SavedThreadFolderIdentityTable
import com.valoser.futacha.shared.repository.SavedThreadIndexTable

import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadIndex
import com.valoser.futacha.shared.repository.resolveSavedThreadStorageId
import com.valoser.futacha.shared.repository.autoSaveRetentionKey
import com.valoser.futacha.shared.state.room.history.RoomHistoryStore
import com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher
import kotlinx.coroutines.withContext

/**
 * 12-S2 (design part 2, 4-2): the auto-save index kept in saved_thread / saved_thread_meta instead of
 * `autosaved_threads/index.json`, with what SavedThreadRepository reads and writes there: the whole [SavedThreadIndex]
 * (threads in order, totalSize, lastUpdated).
 *
 * SavedThreadRepository keeps every rule of the index as it was - the limits (20,000 entries, 32 MiB counted on the
 * index's JSON), the size eviction, R-1 and R-2b, the repair on read - and hands this class the index it decided on.
 * [write] writes only the rows that changed, in ONE transaction: an add near the limit is a row or two and the sort
 * keys kept where they can be ([RoomHistoryStore.assignSortKeys]: a save that goes to the front takes (smallest - 1)).
 *
 * Called with the repository's index lock held; [read] and [write] keep the rows they last saw in memory, valid while
 * the process-wide revision of the index (SavedThreadIndexRevisionRegistry, advanced by every write under the same
 * lock) is the one they saw, so several repository instances on these tables never use a stale copy.
 */
internal class RoomSavedThreadIndex(val tables: SavedThreadTablesAccess) : SavedThreadIndexTable {
    private var rows: HashMap<String, SavedThreadEntity>? = null
    /** The thread each row was made from (or read as): a thread handed back unchanged is not made into a row again. */
    private var threadsById: HashMap<String, SavedThread> = HashMap()
    private var index: SavedThreadIndex? = null
    private var revision = Long.MIN_VALUE
    /** The order the rows were read in. */
    private var rowOrder: List<String> = emptyList()

    /** The index as the tables hold it; [currentRevision] is the revision read before (see the class). */
    override suspend fun read(currentRevision: Long, nowMillis: () -> Long): SavedThreadIndex {
        if (revision == currentRevision) index?.let { return it }
        return withContext(historyDatabaseDispatcher) { load(currentRevision, nowMillis) }
    }

    private fun load(currentRevision: Long, nowMillis: () -> Long): SavedThreadIndex {
        val loaded = tables.dao.rows()
        val map = HashMap<String, SavedThreadEntity>(loaded.size * 2)
        val byId = HashMap<String, SavedThread>(loaded.size * 2)
        val threads = loaded.map { row -> map[row.resolvedStorageId] = row; row.toSavedThread().also { byId[row.resolvedStorageId] = it } }
        val totalSize = tables.dao.meta(SavedThreadTables.META_TOTAL_SIZE)?.toLongOrNull() ?: threads.sumOf { it.totalSize }
        val lastUpdated = tables.dao.meta(SavedThreadTables.META_LAST_UPDATED)?.toLongOrNull() ?: nowMillis()
        val read = SavedThreadIndex(threads, totalSize, lastUpdated)
        rows = map
        threadsById = byId
        rowOrder = loaded.map { it.resolvedStorageId }
        index = read
        revision = currentRevision
        return read
    }

    /**
     * Writes [next] (what index.json would have been written as). [inTransaction] runs first inside the transaction,
     * before any row is written; throwing there rolls the write back (design 4-3: the deletion mark is read there).
     * [writtenRevision] is the revision the caller advanced to for this write.
     */
    override suspend fun write(next: SavedThreadIndex, currentRevision: Long, inTransaction: () -> Unit): Unit =
        withContext(historyDatabaseDispatcher) {
            val current = if (revision == currentRevision && rows != null) checkNotNull(rows) else {
                load(currentRevision) { next.lastUpdated }
                checkNotNull(rows)
            }
            // A storage id that occurs twice keeps the newer save, in the place of the first (today's reader repairs
            // index.json the same way when it next reads it).
            val byId = LinkedHashMap<String, SavedThread>(next.threads.size * 2)
            next.threads.forEach { thread ->
                val id = resolveSavedThreadStorageId(thread)
                val kept = byId[id]
                if (kept == null || thread.savedAt > kept.savedAt) byId[id] = thread
            }
            val order = byId.keys.toList()
            val keys = RoomHistoryStore.assignSortKeys(order.map { current[it]?.sortKey })
            val planned = LinkedHashMap<String, SavedThreadEntity>(order.size * 2)
            order.forEachIndexed { position, id ->
                val thread = byId.getValue(id)
                val old = current[id]
                planned[id] = if (old != null && old.sortKey == keys[position] && threadsById[id] === thread) old else thread.toSavedThreadRow(id, keys[position])
            }
            tables.inTransaction {
                inTransaction()
                val removed = current.keys.filterNot(planned::containsKey)
                removed.chunked(SavedThreadTablesAccess.MAX_VARIABLES).forEach { tables.dao.deleteRows(it) }
                val inserts = ArrayList<SavedThreadEntity>()
                val updates = ArrayList<SavedThreadEntity>()
                planned.values.forEach { row ->
                    val old = current[row.resolvedStorageId]
                    when {
                        old == null -> inserts += row
                        old == row -> Unit
                        old.copy(sortKey = row.sortKey) == row -> tables.dao.setSortKey(row.resolvedStorageId, row.sortKey)
                        else -> updates += row
                    }
                }
                if (updates.isNotEmpty()) check(tables.dao.updateRows(updates) == updates.size) { "an index row to update was missing" }
                if (inserts.isNotEmpty()) tables.dao.insertRows(inserts)
                tables.dao.setMeta(SavedThreadMetaEntity(SavedThreadTables.META_TOTAL_SIZE, next.totalSize.toString()))
                tables.dao.setMeta(SavedThreadMetaEntity(SavedThreadTables.META_LAST_UPDATED, next.lastUpdated.toString()))
            }
            rows = HashMap(planned)
            threadsById = HashMap(byId)
            rowOrder = order
            index = if (order.size == next.threads.size) next else next.copy(threads = byId.values.toList())
        }

    /** The index as last read or written (what [read] returns while the revision holds). */
    override val current: SavedThreadIndex? get() = index

    /** After a write under [revision]: the copy in memory stands for that revision. */
    override fun markWritten(writtenRevision: Long) {
        revision = writtenRevision
    }

    /** Forgets the copy in memory (a write that failed, whose rows are not known). */
    override fun forget() {
        rows = null
        threadsById = HashMap()
        index = null
        revision = Long.MIN_VALUE
    }

    override fun folderIdentities(): SavedThreadFolderIdentityTable = SavedThreadFolderIdentities(tables)
}

/**
 * Every field of [SavedThread] (its serial names) and the column that keeps it. SavedThreadEntitySchemaTest fails when
 * the model gains a field this map does not name, so a new field cannot be dropped without a word.
 */
internal val SAVED_THREAD_FIELD_COLUMNS: Map<String, String> = mapOf(
    "threadId" to "thread_id",
    "boardId" to "board_id",
    "boardName" to "board_name",
    "title" to "title",
    "storageId" to "storage_id",
    "thumbnailPath" to "thumbnail_path",
    "savedAt" to "saved_at",
    "postCount" to "post_count",
    "imageCount" to "image_count",
    "videoCount" to "video_count",
    "totalSize" to "total_size",
    "status" to "status",
    "incompleteMediaCount" to "incomplete_media_count",
    "isHtmlMissing" to "html_missing",
    "autoSaveContinuationStalledAtMillis" to "continuation_stalled_at",
    "mediaSize" to "media_size",
    "mediaEvicted" to "media_evicted",
)

internal fun SavedThread.toSavedThreadRow(resolvedStorageId: String, sortKey: Long) = SavedThreadEntity(
    resolvedStorageId = resolvedStorageId,
    sortKey = sortKey,
    threadId = threadId,
    boardId = boardId,
    boardName = boardName,
    title = title,
    storageId = storageId,
    thumbnailPath = thumbnailPath,
    savedAt = savedAt,
    postCount = postCount,
    imageCount = imageCount,
    videoCount = videoCount,
    totalSize = totalSize,
    status = status.name,
    incompleteMediaCount = incompleteMediaCount,
    htmlMissing = if (isHtmlMissing) 1 else 0,
    continuationStalledAt = autoSaveContinuationStalledAtMillis,
    mediaSize = mediaSize,
    mediaEvicted = if (mediaEvicted) 1 else 0,
    purgeIdentity = autoSaveRetentionKey(threadId, boardId),
)

internal fun SavedThreadEntity.toSavedThread() = SavedThread(
    threadId = threadId,
    boardId = boardId,
    boardName = boardName,
    title = title,
    storageId = storageId,
    thumbnailPath = thumbnailPath,
    savedAt = savedAt,
    postCount = postCount,
    imageCount = imageCount,
    videoCount = videoCount,
    totalSize = totalSize,
    status = SaveStatus.valueOf(status),
    incompleteMediaCount = incompleteMediaCount,
    isHtmlMissing = htmlMissing != 0,
    autoSaveContinuationStalledAtMillis = continuationStalledAt,
    mediaSize = mediaSize,
    mediaEvicted = mediaEvicted != 0,
)
