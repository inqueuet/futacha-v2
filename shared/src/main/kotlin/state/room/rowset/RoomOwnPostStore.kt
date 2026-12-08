package com.valoser.futacha.shared.state.room.rowset

import com.valoser.futacha.shared.state.room.history.historyDatabaseDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * 12-S4 (design part 2, 5-1): futacha's own-post marks on own_post, with the DataStore value's interface - the map's
 * JSON as today's writer encodes it - so every rule of today stays where it is (AppStateStore's merge, the 10,000 per
 * thread, the 20 of the old aggregated list, the 2 MB read limit counted on the JSON, the strict reader of edits).
 *
 * The rows read once are kept in memory, and each write changes only the rows that differ (OwnPostRows.plan), in one
 * transaction. [json] gives what was written last, as DataStore's flow does: the value written, or - after a restart -
 * the map the rows make, encoded the same way (null when there are none, as an absent DataStore value).
 */
internal class RoomOwnPostStore(private val tables: RowSetTablesAccess) {
    private val mutex = Mutex()
    private var rows: List<OwnPostEntity>? = null
    private val state = MutableStateFlow<String?>(null)
    @Volatile private var loaded = false

    val json: Flow<String?> = flow {
        ensureLoaded()
        emitAll(state)
    }

    suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock {
            if (loaded) return
            val read = onDatabase { tables.dao.ownPosts() }
            rows = read
            state.value = OwnPostRows.toMap(read).takeIf { it.isNotEmpty() }?.let(::encode)
            loaded = true
        }
    }

    /** [value]: the map's JSON (AppStateStore's writer). The rows change, then what [json] gives. */
    suspend fun write(value: String) {
        ensureLoaded()
        mutex.withLock {
            val decoded = codec.decodeFromString(serializer, value)
            val plan = OwnPostRows.plan(checkNotNull(rows), decoded)
            val kept = OwnPostRows.normalize(decoded)
            val published = if (kept == decoded) value else encode(kept)
            if (plan.deletes.isNotEmpty() || plan.inserts.isNotEmpty()) {
                onDatabase {
                    tables.inTransaction {
                        plan.deletes.forEach { tables.dao.deleteOwnPost(it.threadKey, it.postNo) }
                        if (plan.inserts.isNotEmpty()) tables.dao.insertOwnPosts(plan.inserts)
                    }
                    // R-1: set with the commit, on the database thread. Set after withContext, a cancel arriving while
                    // the transaction ran skipped them: the rows kept the old plan, and every later write inserted rows
                    // that were already there and failed on the primary key (ABORT) for the rest of the process.
                    rows = plan.rows
                    state.value = published
                }
            } else {
                rows = plan.rows
                state.value = published
            }
        }
    }

    private suspend fun <T> onDatabase(block: () -> T): T = withContext(historyDatabaseDispatcher) { block() }

    companion object {
        private val codec = Json { ignoreUnknownKeys = true }
        private val serializer = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

        /** As AppStateStore's writer encodes the map (persistAppStateSelfPostIdentifierMap). */
        fun encode(map: Map<String, List<String>>): String = codec.encodeToString(serializer, map)
    }
}
