package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.CopiedDecode
import com.valoser.futacha.shared.util.CopiedFile
import com.valoser.futacha.shared.util.CopiedRead
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * History deletions kept across restarts (plan 1-5 of docs/shared-history-tabs-plan-2026-11-09.md, audit F3).
 *
 * Kept outside the split store's folder and manifest so that rebuilding or downgrading the manifest cannot lose it,
 * and so its size never counts toward the manifest's limit. A full clear is [clearedAtMillis] alone.
 */
@Serializable
internal data class PersistedHistoryTombstones(
    /** 2 since the deletions keep their thread URL ([PersistedHistoryTombstone.threadUrl]); 1 before. */
    val version: Int = PERSISTED_HISTORY_TOMBSTONES_VERSION,
    val clearedAtMillis: Long = 0L,
    val entries: List<PersistedHistoryTombstone> = emptyList(),
    /**
     * The newest deletion time among the records dropped to keep the list short (the cap and the 90 days): a copy from
     * another mode visited at or before it may be one of those rows, so it is not brought back by itself (the person
     * opens it again). 0 in a record from before it was kept, and while nothing was dropped.
     */
    val droppedBeforeMillis: Long = 0L,
)

@Serializable
internal data class PersistedHistoryTombstone(
    val key: String,
    val atMillis: Long,
    /** The deleted row's last visit: ties in [atMillis] keep the most recently read rows. */
    val lastVisitedEpochMillis: Long = 0L,
    /**
     * The deleted row's thread URL ([historyThreadUrl]), matched as well as [key]. Null in a record of version 1 and for
     * a board that is not a known site board: such a deletion matches by [key] alone (no URL is guessed for it).
     */
    val threadUrl: String? = null,
)

internal const val PERSISTED_HISTORY_TOMBSTONES_VERSION = 2

internal interface AppStateHistoryTombstonePersistence {
    suspend fun read(): PersistedHistoryTombstones
    suspend fun write(tombstones: PersistedHistoryTombstones)

    /**
     * The opens kept for としあき(仮)'s store ([PersistedOtherModeOpens]): written apart from the deletions (a small
     * write on each open), read with them. An unreadable record reads as none and is kept aside, never written over.
     */
    suspend fun readOtherModeOpens(): PersistedOtherModeOpens
    suspend fun writeOtherModeOpens(opens: PersistedOtherModeOpens)
}

/**
 * The thread URLs ([historyThreadUrl]) of rows the person opened or brought back here, oldest first, that としあき(仮)'s
 * store has not taken yet: their deletion is forgotten there and the row copied, then they are removed. Kept so the notice
 * is lost neither before the other side listens, past a queue's size, when applying it failed, nor at a restart.
 */
@Serializable
internal data class PersistedOtherModeOpens(val version: Int = 1, val urls: List<String> = emptyList())

/** Opens kept for the other mode at most; past it the oldest go, logged (they are applied whenever a screen is shown). */
internal const val MAX_PENDING_OTHER_MODE_OPENS = 4_096

/** What a read keeps of [opens]: no blank or overlong URL, a repeat at its last place, the newest [MAX_PENDING_OTHER_MODE_OPENS]. */
internal fun loadOtherModeOpens(opens: PersistedOtherModeOpens): List<String> =
    opens.urls.filter { it.isNotBlank() && it.length <= MAX_HISTORY_TOMBSTONE_KEY_LENGTH }
        .lastOccurrences().takeLast(MAX_PENDING_OTHER_MODE_OPENS)

/** Each value once, at the place it last had (A, B, A is B, A): a repeat is a newer open, not an older one. */
internal fun <T> List<T>.lastOccurrences(): List<T> = asReversed().distinct().asReversed()

internal const val MAX_PERSISTED_HISTORY_TOMBSTONES = 1_024

internal const val PERSISTED_HISTORY_TOMBSTONE_RETENTION_MILLIS = 90L * 24 * 60 * 60 * 1_000

/**
 * The tombstones worth keeping: newer than [nowMillis] − 90 days and than the last clear (a clear already hides what
 * it removed), newest first (ties: most recently read row first), at most [MAX_PERSISTED_HISTORY_TOMBSTONES].
 */
internal fun selectPersistedHistoryTombstones(
    tombstones: Map<String, HistoryTombstone>,
    clearedAtMillis: Long,
    droppedBeforeMillis: Long,
    nowMillis: Long
): PersistedHistoryTombstones {
    val keepAfter = nowMillis - PERSISTED_HISTORY_TOMBSTONE_RETENTION_MILLIS
    // What a clear covers needs no record; the rest is kept newest first, and what does not fit raises the floor.
    val (old, recent) = tombstones.entries
        .filter { (key, value) -> key.isNotBlank() && value.atMillis > clearedAtMillis }
        .partition { it.value.atMillis <= keepAfter }
    val sorted = recent.sortedWith(
        compareByDescending<Map.Entry<String, HistoryTombstone>> { it.value.atMillis }
            .thenByDescending { it.value.entryLastVisitedEpochMillis }
            .thenBy { it.key }
    )
    val dropped = old + sorted.drop(MAX_PERSISTED_HISTORY_TOMBSTONES)
    val entries = sorted.take(MAX_PERSISTED_HISTORY_TOMBSTONES)
        .map { (key, value) -> PersistedHistoryTombstone(key, value.atMillis, value.entryLastVisitedEpochMillis, value.threadUrl) }
    return PersistedHistoryTombstones(
        clearedAtMillis = clearedAtMillis.coerceAtLeast(0L),
        entries = entries,
        droppedBeforeMillis = maxOf(droppedBeforeMillis.coerceAtLeast(0L), dropped.maxOfOrNull { it.value.atMillis } ?: 0L),
    )
}

/**
 * Loaded tombstones as the in-memory map: sequence 0 (the deletion counter restarts with the process, so a restarted
 * archive import is not refused), times in the future clamped to now (a clock set back must not hide rows forever).
 */
/** Loaded deletions: the map, the last clear and the floor of what was dropped (both clamped to now). */
internal data class LoadedHistoryTombstones(val tombstones: Map<String, HistoryTombstone>, val clearedAtMillis: Long, val droppedBeforeMillis: Long)

internal fun loadHistoryTombstones(
    persisted: PersistedHistoryTombstones,
    nowMillis: Long
): LoadedHistoryTombstones {
    val map = LinkedHashMap<String, HistoryTombstone>()
    // Every row is checked before any is dropped: the newest valid ones are kept (one per key), and what does not fit
    // raises the floor, as at a write. Taking the first rows let blank keys or repeats push valid ones out unseen.
    val valid = persisted.entries
        .filter { it.key.isNotBlank() && it.key.length <= MAX_HISTORY_TOMBSTONE_KEY_LENGTH }
        .sortedWith(compareByDescending<PersistedHistoryTombstone> { it.atMillis }.thenByDescending { it.lastVisitedEpochMillis }.thenBy { it.key })
        .distinctBy { it.key }
    val dropped = valid.drop(MAX_PERSISTED_HISTORY_TOMBSTONES)
    valid.take(MAX_PERSISTED_HISTORY_TOMBSTONES).forEach { entry ->
        map[entry.key] = HistoryTombstone(
            atMillis = entry.atMillis.coerceAtMost(nowMillis),
            sequence = 0L,
            entryLastVisitedEpochMillis = entry.lastVisitedEpochMillis,
            threadUrl = entry.threadUrl?.takeIf { it.isNotBlank() && it.length <= MAX_HISTORY_TOMBSTONE_KEY_LENGTH },
        )
    }
    val floor = maxOf(persisted.droppedBeforeMillis, dropped.maxOfOrNull { it.atMillis } ?: 0L)
    return LoadedHistoryTombstones(map, persisted.clearedAtMillis.coerceIn(0L, nowMillis), floor.coerceIn(0L, nowMillis))
}

internal const val MAX_HISTORY_TOMBSTONE_KEY_LENGTH = 8_192

private const val HISTORY_TOMBSTONE_PATH = "private/history_tombstones.json"

private const val OTHER_MODE_OPENS_PATH = "private/history_other_mode_opens.json"

private const val OTHER_MODE_OPENS_MAX_BYTES = 1024L * 1024L

private const val HISTORY_TOMBSTONE_MAX_BYTES = 4L * 1024L * 1024L

/**
 * The deletions and the opens kept for the other mode, each a [CopiedFile]. A read that fails (an I/O failure) is thrown:
 * the history tries again at its next change, and the move to the tables does not happen (it used to read such a file as
 * no deletions and move that). A damaged file is set aside and read as nothing kept, on the safe side: the deletions
 * start with their floor ([PersistedHistoryTombstones.droppedBeforeMillis]) at now, so no copy from another mode visited
 * before it comes back by itself. A write is trimmed, oldest first, to what a read accepts.
 *
 * No lock: the history's change queue calls these one at a time (and the move to the tables reads them before that queue
 * starts), so no disk work waits under a lock here.
 */
internal class AppStateHistoryTombstoneFile(
    fileSystem: FileSystem,
    private val json: Json,
    private val tag: String,
    private val nowMillis: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() },
) : AppStateHistoryTombstonePersistence {
    private val deletions = CopiedFile(
        fileSystem, HISTORY_TOMBSTONE_PATH, HISTORY_TOMBSTONE_MAX_BYTES, tag,
        decode = { text ->
            decodeOrBad { json.decodeStored(PersistedHistoryTombstones.serializer(), text) }
                .let { if (it is CopiedDecode.Ok && it.value.version > PERSISTED_HISTORY_TOMBSTONES_VERSION) CopiedDecode.Newer(it.value.version) else it }
        },
        encode = { json.encodeToString(PersistedHistoryTombstones.serializer(), it) },
    )

    private val opens = CopiedFile(
        fileSystem, OTHER_MODE_OPENS_PATH, OTHER_MODE_OPENS_MAX_BYTES, tag,
        decode = { text ->
            decodeOrBad { json.decodeStored(PersistedOtherModeOpens.serializer(), text) }
                .let { if (it is CopiedDecode.Ok && it.value.version > 1) CopiedDecode.Newer(it.value.version) else it }
        },
        encode = { json.encodeToString(PersistedOtherModeOpens.serializer(), it) },
    )

    override suspend fun read(): PersistedHistoryTombstones = withContext(AppDispatchers.io) {
        when (val read = deletions.read().getOrThrow()) {
            CopiedRead.Missing -> PersistedHistoryTombstones()
            is CopiedRead.Read -> read.value
            is CopiedRead.SetAside -> PersistedHistoryTombstones(droppedBeforeMillis = nowMillis())
        }
    }

    override suspend fun write(tombstones: PersistedHistoryTombstones) = withContext(AppDispatchers.io) {
        run {
            var kept = tombstones
            while (!deletions.fits(kept) && kept.entries.isNotEmpty()) {
                // Newest first: the oldest go, and the floor rises over them so they still stop their rows.
                val cut = kept.entries.size - maxOf(1, kept.entries.size / 8)
                val gone = kept.entries.drop(cut)
                kept = kept.copy(entries = kept.entries.take(cut), droppedBeforeMillis = maxOf(kept.droppedBeforeMillis, gone.maxOf { it.atMillis }))
            }
            if (kept !== tombstones) Logger.w(tag, "History deletions trimmed to ${kept.entries.size} to fit the file")
            deletions.write(kept).getOrThrow()
        }
    }

    override suspend fun readOtherModeOpens(): PersistedOtherModeOpens = withContext(AppDispatchers.io) {
        when (val read = opens.read().getOrThrow()) {
            CopiedRead.Missing -> PersistedOtherModeOpens()
            is CopiedRead.Read -> read.value
            // A lost notice only leaves a row unshown in the other mode until the person opens it again there.
            is CopiedRead.SetAside -> PersistedOtherModeOpens()
        }
    }

    override suspend fun writeOtherModeOpens(opens: PersistedOtherModeOpens) = withContext(AppDispatchers.io) {
        var kept = opens
        while (!this@AppStateHistoryTombstoneFile.opens.fits(kept) && kept.urls.isNotEmpty()) {
            kept = kept.copy(urls = kept.urls.drop(maxOf(1, kept.urls.size / 8)))
        }
        if (kept !== opens) Logger.w(tag, "Opens kept for the other mode trimmed to ${kept.urls.size} to fit the file")
        this@AppStateHistoryTombstoneFile.opens.write(kept).getOrThrow()
    }
}

private inline fun <T> decodeOrBad(decode: () -> T): CopiedDecode<T> =
    try {
        CopiedDecode.Ok(decode())
    } catch (_: kotlinx.serialization.SerializationException) {
        CopiedDecode.Bad
    } catch (_: IllegalArgumentException) {
        CopiedDecode.Bad
    }
