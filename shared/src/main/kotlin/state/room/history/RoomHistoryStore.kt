package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.classic.toCompatHistoryEntry
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadStatus
import com.valoser.futacha.shared.model.ThreadViewedSnapshot
import com.valoser.futacha.shared.repository.AutoSaveHistoryRegistry
import com.valoser.futacha.shared.state.APP_STATE_HISTORY_MAX_ENTRIES
import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.AppStateHistoryTombstonePersistence
import com.valoser.futacha.shared.state.PersistedHistoryTombstone
import com.valoser.futacha.shared.state.PersistedHistoryTombstones
import com.valoser.futacha.shared.state.PersistedOtherModeOpens
import com.valoser.futacha.shared.state.fnv1a64Hex
import com.valoser.futacha.shared.state.historyEntryIdentity
import com.valoser.futacha.shared.state.withLockOnIo
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * 12-S3 (design part 2, 3-4): futacha's history on the history tables, with the file store's contract.
 *
 * - The snapshot is kept in memory, and [changes] moves once after each write, as the file store does: the screens get
 *   the same lists, the same number of times (no Room Flow or InvalidationTracker, design 1-7).
 * - A write touches only the rows that changed (compared with what the table holds), in one transaction. Opening a
 *   thread in the history again (it moves to the front) rewrites that row's sort_key alone, to (smallest - 1); one
 *   added at the end takes (largest + 1). Only an order that cannot be kept that way (a restore, an archive merge)
 *   numbers every row again.
 * - The tombstones, the full clear, the import ticket and how updateHistory refuses rows are the coordinator's and the
 *   operations' code, unchanged; only where they are kept moved ([tombstonePersistence]).
 * - An identity that occurs twice keeps the first one's place and the last one's contents (the file store's manifest
 *   and entry file do the same).
 */
internal class RoomHistoryStore(
    private val tables: HistoryTablesAccess,
    /** For the auto-save size limit (R-2b), which keeps the text of the threads in the history. */
    private val fileSystem: FileSystem?,
    private val json: Json,
    private val tag: String,
    override val maxEntries: Int = APP_STATE_HISTORY_MAX_ENTRIES,
) : AppStateHistoryStore {
    private val mutex = Mutex()
    private val _changes = MutableStateFlow(0L)
    override val changes: StateFlow<Long> = _changes
    private val snapshotState = MutableStateFlow<List<ThreadHistoryEntry>?>(null)
    /** What the table holds, by identity; null until the first read. */
    private var rows: HashMap<String, HistoryEntryEntity>? = null
    /**
     * The entry each of [rows] stands for: an entry equal to it keeps its row (only the sort key may change), so a
     * write near the 20,000 limit does not build every row again (the canonical URL and the status JSON).
     */
    private var rowEntries: HashMap<String, ThreadHistoryEntry> = HashMap()

    override fun tombstonePersistence(): AppStateHistoryTombstonePersistence = RoomHistoryTombstones(tables)

    override suspend fun readHistorySnapshot(
        clearLegacyHistoryJson: (suspend () -> Unit)?,
        readLegacyHistoryJson: suspend () -> String?
    ): List<ThreadHistoryEntry> {
        snapshotState.value?.let { return it }
        return mutex.withLockOnIo {
            snapshotState.value ?: withContext(historyDatabaseDispatcher) {
                publish(loadRowsLocked())
            }
        }
    }

    override suspend fun persistHistorySnapshot(history: List<ThreadHistoryEntry>) {
        require(history.size <= maxEntries) { "History contains too many entries" }
        mutex.withLockOnIo {
            withContext(historyDatabaseDispatcher) {
                val current = rows ?: run { loadRowsLocked(); checkNotNull(rows) }
                val (next, nextEntries) = plan(history, current)
                val started = System.nanoTime()
                var written = 0
                tables.inTransaction {
                    if (next.isEmpty()) {
                        // 12-S7 (design 3-1): rows としあき(仮)'s list holds stay, without futacha's values.
                        written = tables.dao.leaveAppSideAll() + tables.dao.deleteAllRowsWithoutCompat()
                        // A full clear drops what the import could not read too (design 3-3).
                        tables.dao.deleteSkipped(HistoryTables.SOURCE)
                        return@inTransaction
                    }
                    val removed = current.keys.filterNot(next::containsKey)
                    written += removed.size
                    removed.chunked(HistoryTablesAccess.MAX_VARIABLES).forEach { tables.dao.leaveAppSide(it); tables.dao.deleteRowsWithoutCompat(it) }
                    // 12-S7 (design 3-1): futacha's columns only; としあき(仮)'s values on the same rows are not written.
                    val inserts = ArrayList<HistoryAppColumns>()
                    val updates = ArrayList<HistoryAppColumns>()
                    next.values.forEach { row ->
                        val old = current[row.identity]
                        when {
                            old == null -> inserts += row.appColumns()
                            old == row -> Unit
                            old.copy(sortKey = row.sortKey) == row -> { tables.dao.setSortKey(row.identity, row.sortKey); written++ }
                            else -> updates += row.appColumns()
                        }
                    }
                    if (updates.isNotEmpty()) check(tables.dao.updateAppColumns(updates) == updates.size) { "a history row to update was missing" }
                    if (inserts.isNotEmpty()) tables.dao.upsertAppColumns(inserts)
                    written += updates.size + inserts.size
                }
                HistoryRowWrites.rows.addAndGet(written)
                HistoryRowWrites.nanos.addAndGet(System.nanoTime() - started)
                rows = next
                rowEntries = nextEntries
                publish(history.toList())
                _changes.value = _changes.value + 1L
            }
        }
    }

    /**
     * Reads the rows into [rows] and [rowEntries]; returns the history they make, in order. Only futacha's side
     * (in_app = 1), without としあき(仮)'s values (12-S7 3-1): those are never written from here.
     */
    private fun loadRowsLocked(): List<ThreadHistoryEntry> {
        val loaded = tables.dao.entries().map { it.withoutCompat() }
        val map = HashMap<String, HistoryEntryEntity>(loaded.size * 2)
        val entries = HashMap<String, ThreadHistoryEntry>(loaded.size * 2)
        val history = loaded.map { row ->
            row.toThreadHistoryEntry(json).also { entry ->
                map[row.identity] = row
                entries[row.identity] = entry
            }
        }
        rows = map
        rowEntries = entries
        return history
    }

    private fun publish(history: List<ThreadHistoryEntry>): List<ThreadHistoryEntry> {
        snapshotState.value = history
        fileSystem?.let { AutoSaveHistoryRegistry.publish(it, history, everyEntryRead = true) }
        return history
    }

    /** The rows [history] becomes, by identity, in order (a LinkedHashMap), with sort keys kept where they can be. */
    private fun plan(
        history: List<ThreadHistoryEntry>,
        current: Map<String, HistoryEntryEntity>,
    ): Pair<LinkedHashMap<String, HistoryEntryEntity>, HashMap<String, ThreadHistoryEntry>> {
        val contents = LinkedHashMap<String, ThreadHistoryEntry>(history.size * 2)
        history.forEachIndexed { index, entry ->
            val identity = historyEntryIdentity(entry).ifBlank { fallbackIdentity(index, entry) }
            contents[identity] = entry // a repeated identity keeps its first place and takes the later contents
        }
        val order = contents.keys.toList()
        val keys = assignSortKeys(order.map { current[it]?.sortKey })
        val next = LinkedHashMap<String, HistoryEntryEntity>(order.size * 2)
        val nextEntries = HashMap<String, ThreadHistoryEntry>(order.size * 2)
        order.forEachIndexed { index, identity ->
            val previous = current[identity]
            val entry = contents.getValue(identity)
            nextEntries[identity] = entry
            next[identity] = if (previous != null && rowEntries[identity] == entry) {
                if (previous.sortKey == keys[index]) previous else previous.copy(sortKey = keys[index])
            } else {
                entry.toHistoryRow(identity = identity, sortKey = keys[index], json = json)
            }
        }
        return next to nextEntries
    }

    private fun fallbackIdentity(index: Int, entry: ThreadHistoryEntry): String =
        "entry::$index::${fnv1a64Hex(json.encodeToString(ThreadHistoryEntry.serializer(), entry))}"

    companion object {
        /**
         * Sort keys for a list whose rows had [previous] keys (null: a new row). The longest run at the end whose old
         * keys still increase keeps them; rows before it take keys below it, new rows after it keys above it. When no
         * row keeps its key, the list is numbered 0, 1, 2, ...
         */
        internal fun assignSortKeys(previous: List<Long?>): LongArray {
            val n = previous.size
            val keys = LongArray(n)
            var tailStart = n
            while (tailStart > 0 && previous[tailStart - 1] == null) tailStart--
            var start = tailStart
            var next: Long? = null
            while (start > 0) {
                val key = previous[start - 1] ?: break
                if (next != null && key >= next) break
                next = key
                start--
            }
            if (start == tailStart) {
                for (i in 0 until n) keys[i] = i.toLong()
                return keys
            }
            for (i in start until tailStart) keys[i] = previous[i]!!
            val low = keys[start]
            for (i in 0 until start) keys[i] = low - (start - i)
            val high = keys[tailStart - 1]
            for (i in tailStart until n) keys[i] = high + (i - tailStart + 1)
            return keys
        }
    }
}

/** 12-S3: the history's tombstones on history_tombstone (side 'app') and history_meta.cleared_at. */
internal class RoomHistoryTombstones(private val tables: HistoryTablesAccess) : AppStateHistoryTombstonePersistence {
    override suspend fun read(): PersistedHistoryTombstones = withContext(historyDatabaseDispatcher) { readNow(tables) }

    override suspend fun write(tombstones: PersistedHistoryTombstones) = withContext(historyDatabaseDispatcher) {
        tables.inTransaction { writeNow(tables, tombstones) }
    }

    override suspend fun readOtherModeOpens(): PersistedOtherModeOpens = withContext(historyDatabaseDispatcher) {
        val stored = tables.dao.meta(HistoryTables.META_OTHER_MODE_OPENS) ?: return@withContext PersistedOtherModeOpens()
        decodeOpens(stored) ?: run {
            // Never written over: kept aside first (a failed keep fails the read, and the next use tries again).
            tables.dao.setMeta(HistoryMetaEntity(HistoryTables.META_OTHER_MODE_OPENS_UNREADABLE, stored))
            PersistedOtherModeOpens()
        }
    }

    override suspend fun writeOtherModeOpens(opens: PersistedOtherModeOpens) = withContext(historyDatabaseDispatcher) { writeOpensNow(tables, opens) }

    companion object {
        fun readNow(tables: HistoryTablesAccess): PersistedHistoryTombstones = PersistedHistoryTombstones(
            clearedAtMillis = tables.dao.meta(HistoryTables.META_CLEARED_AT)?.toLongOrNull() ?: 0L,
            // No row (tables from before it was kept): nothing was known to be dropped.
            droppedBeforeMillis = tables.dao.meta(HistoryTables.META_DROPPED_BEFORE)?.toLongOrNull() ?: 0L,
            entries = tables.dao.tombstones(HistoryTables.SIDE_APP).map { PersistedHistoryTombstone(it.identity, it.deletedAt, it.lastVisitedAt, it.threadUrl) },
        )

        fun writeOpensNow(tables: HistoryTablesAccess, opens: PersistedOtherModeOpens) =
            tables.dao.setMeta(HistoryMetaEntity(HistoryTables.META_OTHER_MODE_OPENS, Json.encodeToString(PersistedOtherModeOpens.serializer(), opens)))

        /** The kept opens as stored; none when there is no row, null when the row cannot be read. */
        fun readOpensNow(tables: HistoryTablesAccess): PersistedOtherModeOpens? =
            tables.dao.meta(HistoryTables.META_OTHER_MODE_OPENS)?.let(::decodeOpens) ?: PersistedOtherModeOpens().takeIf {
                tables.dao.meta(HistoryTables.META_OTHER_MODE_OPENS) == null
            }

        private fun decodeOpens(stored: String): PersistedOtherModeOpens? = try {
            Json.decodeStored(PersistedOtherModeOpens.serializer(), stored)
        } catch (@Suppress("TooGenericExceptionCaught") unreadable: Exception) { // any decoding failure
            Logger.w("RoomHistoryTombstones", "Unreadable opens kept for the other mode: ${unreadable.message}")
            null
        }

        /** Inside a transaction. A key that occurs twice keeps its last values (as loading them into the map does). */
        fun writeNow(tables: HistoryTablesAccess, tombstones: PersistedHistoryTombstones) {
            tables.dao.deleteTombstones(HistoryTables.SIDE_APP)
            val byKey = LinkedHashMap<String, PersistedHistoryTombstone>()
            tombstones.entries.forEach { byKey[it.key] = it }
            if (byKey.isNotEmpty()) {
                tables.dao.insertTombstones(byKey.values.map { HistoryTombstoneEntity(HistoryTables.SIDE_APP, it.key, it.atMillis, it.lastVisitedEpochMillis, it.threadUrl) })
            }
            tables.dao.setMeta(HistoryMetaEntity(HistoryTables.META_CLEARED_AT, tombstones.clearedAtMillis.toString()))
            tables.dao.setMeta(HistoryMetaEntity(HistoryTables.META_DROPPED_BEFORE, tombstones.droppedBeforeMillis.toString()))
        }
    }
}

/**
 * Every field of [ThreadHistoryEntry] (its serial names) and the columns that keep it. HistoryEntitySchemaTest fails
 * when the model gains a field this map does not name, so a new field cannot be dropped without a word.
 */
internal val HISTORY_FIELD_COLUMNS: Map<String, List<String>> = mapOf(
    "threadId" to listOf("thread_id"),
    "boardId" to listOf("board_id"),
    "title" to listOf("title"),
    "titleImageUrl" to listOf("title_image_url"),
    "boardName" to listOf("board_name"),
    "boardUrl" to listOf("board_url"),
    "lastVisitedEpochMillis" to listOf("last_visited_at"),
    "replyCount" to listOf("reply_count"),
    "lastReadItemIndex" to listOf("last_read_item_index"),
    "lastReadItemOffset" to listOf("last_read_item_offset"),
    "lastReadPostId" to listOf("last_read_post_id"),
    "hasAutoSave" to listOf("has_auto_save"),
    "isAutoRefreshDisabled" to listOf("auto_refresh_disabled"),
    "lastConfirmedAliveEpochMillis" to listOf("last_confirmed_alive_at"),
    "hasSelfPost" to listOf("has_self_post"),
    "lastSelfPostEpochMillis" to listOf("last_self_post_at"),
    "threadStatus" to listOf("thread_status"),
    "lastViewedSnapshot" to listOf("viewed_post_count", "viewed_last_post_id", "viewed_at"),
)

/** futacha's row of this entry: in_app 1, none of としあき(仮)'s values (the entity's defaults). */
internal fun ThreadHistoryEntry.toHistoryRow(identity: String, sortKey: Long, json: Json) = HistoryEntryEntity(
    identity = identity,
    sortKey = sortKey,
    threadId = threadId,
    boardId = boardId,
    boardUrl = boardUrl,
    boardName = boardName,
    title = title,
    titleImageUrl = titleImageUrl,
    lastVisitedAt = lastVisitedEpochMillis,
    replyCount = replyCount,
    lastReadItemIndex = lastReadItemIndex,
    lastReadItemOffset = lastReadItemOffset,
    lastReadPostId = lastReadPostId,
    hasAutoSave = if (hasAutoSave) 1 else 0,
    autoRefreshDisabled = if (isAutoRefreshDisabled) 1 else 0,
    lastConfirmedAliveAt = lastConfirmedAliveEpochMillis,
    hasSelfPost = if (hasSelfPost) 1 else 0,
    lastSelfPostAt = lastSelfPostEpochMillis,
    threadStatus = threadStatus?.let { json.encodeToString(ThreadStatus.serializer(), it) },
    viewedPostCount = lastViewedSnapshot?.postCount,
    viewedLastPostId = lastViewedSnapshot?.lastPostId,
    viewedAt = lastViewedSnapshot?.viewedAtEpochMillis,
    canonicalThreadUrl = runCatching { toCompatHistoryEntry()?.canonicalUrl }.getOrNull(),
)

internal fun HistoryEntryEntity.toThreadHistoryEntry(json: Json) = ThreadHistoryEntry(
    threadId = threadId,
    boardId = boardId,
    title = title,
    titleImageUrl = titleImageUrl,
    boardName = boardName,
    boardUrl = boardUrl,
    lastVisitedEpochMillis = lastVisitedAt,
    replyCount = replyCount,
    lastReadItemIndex = lastReadItemIndex,
    lastReadItemOffset = lastReadItemOffset,
    lastReadPostId = lastReadPostId,
    hasAutoSave = hasAutoSave != 0,
    isAutoRefreshDisabled = autoRefreshDisabled != 0,
    lastConfirmedAliveEpochMillis = lastConfirmedAliveAt,
    hasSelfPost = hasSelfPost != 0,
    lastSelfPostEpochMillis = lastSelfPostAt,
    // An unreadable status is left out, not thrown: it ended the history flow (audit 2026-12-08 S03-03).
    threadStatus = threadStatus?.let { runCatching { json.decodeFromString(ThreadStatus.serializer(), it) }.getOrNull() },
    lastViewedSnapshot = if (viewedPostCount == null || viewedAt == null) null
    else ThreadViewedSnapshot(postCount = viewedPostCount, lastPostId = viewedLastPostId, viewedAtEpochMillis = viewedAt),
)

/**
 * The history rows the table store wrote (inserted, updated, re-sorted or deleted) and the time its transactions took,
 * process-wide: what the instrumented write-cost test counts in place of the file store's entry files.
 */
object HistoryRowWrites {
    val rows = java.util.concurrent.atomic.AtomicInteger()
    val nanos = java.util.concurrent.atomic.AtomicLong()
}
