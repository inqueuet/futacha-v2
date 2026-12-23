package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeMark

/**
 * Purge cutoffs of one repository root, shared by every [SavedThreadRepository]
 * instance of that root on the same [FileSystem]: a save running through another
 * instance (the background refresh, the history size-limit cleanup, the screen)
 * must see a deletion made through this one instead of indexing the thread again.
 * Guarded by [mutex].
 */
internal class SavedThreadPurgeState {
    val mutex = Mutex()
    var rootCutoffMillis = Long.MIN_VALUE
    val threadCutoffMillis = LinkedHashMap<String, Long>()

    /**
     * Monotonic marks taken when the cutoffs above were recorded (null for one loaded from the
     * persisted marker). They let a cutoff be re-expressed on the current wall clock after the
     * clock was set back; see [effectivePurgeCutoffMillis].
     */
    var rootCutoffMark: TimeMark? = null
    val threadCutoffMarks = HashMap<String, TimeMark>()

    /**
     * Serializes every read-modify-write of the purge marker file (a new purge, the
     * resume of an interrupted one, the migration from the old location). Taken
     * before [mutex], never while waiting for a repository's delete/mutation locks.
     */
    val markerMutex = Mutex()

    /** Advanced by each whole-root purge; a resume of an older purge never writes over a newer one. */
    var markerGeneration = 0L

    /** Whether this process already loaded the marker of an interrupted whole-root purge. */
    var interruptedPurgeResumeChecked = false

    /** Root children an interrupted purge has not deleted yet, with that purge's cutoff. */
    val pendingLeftovers: MutableSet<String> = HashSet()
    var pendingLeftoverCutoffMillis = Long.MIN_VALUE

    /**
     * Whether the index was emptied after the purge that listed [pendingLeftovers] began. Only then does an index row
     * naming a leftover prove a save made after that purge; before it, every row is the deleted list itself.
     */
    var pendingLeftoversIndexCleared = false

    /** Background deletion of [pendingLeftovers], if one was started. */
    var resumeJob: Job? = null
}

/**
 * The folders a save of this process wrote whole (its commit point, while it held the folder's storage lock) since the
 * last whole-root purge of their root began, by storage lock key. The resume of an interrupted purge keeps a leftover
 * found here: a save writes its folder under the lock and indexes it only after letting the lock go, so between the two
 * the folder is a later save that no index row shows yet, and the resume deleted it.
 *
 * In memory only: after a kill, a save that wrote its folder and was not indexed never said it saved, and its folder is
 * deleted with the rest. Cleared for a root when a purge of it begins. Guarded by its own lock, which never covers any
 * disk work; one string per folder written, at most the folders the root holds.
 */
internal object FoldersWrittenSincePurge {
    private val lock = Any()
    private val written = HashSet<String>()

    /** Called by a save at its commit point, while it holds the storage lock of [storageLockKey]. */
    fun note(storageLockKey: String) {
        synchronized(lock) { written += storageLockKey }
    }

    fun wasWritten(storageLockKey: String): Boolean = synchronized(lock) { storageLockKey in written }

    /** Forgets the folders of the root whose storage lock keys start with [rootPrefix]: a purge of it begins. */
    fun purgeBegins(rootPrefix: String) {
        synchronized(lock) { written.removeAll { it.startsWith(rootPrefix) } }
    }
}

internal object SavedThreadPurgeRegistry {
    private val mutex = Mutex()

    // Keyed by file system identity, so separate (test) file systems never share cutoffs.
    private val states = mutableMapOf<FileSystem, MutableMap<String, SavedThreadPurgeState>>()

    suspend fun stateFor(fileSystem: FileSystem, rootKey: String): SavedThreadPurgeState = mutex.withLock {
        states.getOrPut(fileSystem) { mutableMapOf() }.getOrPut(rootKey) { SavedThreadPurgeState() }
    }
}

/**
 * Where the purge marker of the root [baseDirectory] was kept before: a hidden sibling of
 * the root. For a relative root that put it in the public app folder (iOS Documents,
 * which Files shows and backups include; Android's external app folder, which can
 * change with storage availability), with the deleted threads' storage ids in it.
 */
internal fun legacySavedThreadPurgeMarkerPath(baseDirectory: String): String {
    val root = baseDirectory.trim().trimEnd('/')
    val split = root.lastIndexOf('/') + 1
    return "${root.substring(0, split)}.${root.substring(split)}.purge-cutoff"
}

/**
 * The purge marker of [baseDirectory]: the hidden sibling of the root inside the app's
 * private files area (`private/`), which is never shared, backed up through Files, nor
 * moved between storage volumes. A root that is already private or absolute keeps its
 * sibling. Outside the root, so the whole-root delete cannot remove it before it is done.
 */
internal fun savedThreadPurgeMarkerPath(baseDirectory: String): String {
    val root = baseDirectory.trim().trimEnd('/')
    val legacy = legacySavedThreadPurgeMarkerPath(root)
    return if (root.startsWith("/") || root.startsWith("private/")) legacy else "private/$legacy"
}

/**
 * Contents of the purge marker: the cutoff, then the root children present when the purge began. [indexCleared]: the
 * purge emptied the index after writing the marker, so a row of the index names a save made after it. A marker without
 * it (written just before the index was emptied, or by an older build) leaves the index as it was before the purge:
 * every row of it is part of what was deleted, and it proves nothing about a leftover.
 */
internal data class SavedThreadPurgeMarker(
    val cutoffMillis: Long,
    val leftovers: List<String>,
    val indexCleared: Boolean,
)

/** The marker's line saying the index was emptied. A slash keeps it from being a folder name, also to older builds. */
private const val PURGE_MARKER_INDEX_CLEARED_LINE = "/index-cleared"

/**
 * What reading the purge marker found. A marker that is there but cannot be read is not "no marker": read as none, an
 * interrupted whole-root delete was not finished, and its leftovers were served again in that process.
 */
internal sealed interface PurgeMarkerRead {
    data object None : PurgeMarkerRead
    data class Present(val marker: SavedThreadPurgeMarker) : PurgeMarkerRead

    /** [lasting]: the content cannot be decoded (no later read will do better); otherwise the read itself failed. */
    data class Unreadable(val cause: Throwable, val lasting: Boolean) : PurgeMarkerRead
}

internal fun encodeSavedThreadPurgeMarker(marker: SavedThreadPurgeMarker): String =
    buildString {
        append(marker.cutoffMillis)
        if (marker.indexCleared) append('\n').append(PURGE_MARKER_INDEX_CLEARED_LINE)
        marker.leftovers.forEach { append('\n').append(it) }
    }

internal fun decodeSavedThreadPurgeMarker(encoded: String): SavedThreadPurgeMarker? {
    val lines = encoded.split('\n')
    val cutoff = lines.firstOrNull()?.trim()?.toLongOrNull() ?: return null
    val rest = lines.drop(1).map(String::trim)
    return SavedThreadPurgeMarker(
        cutoffMillis = cutoff,
        leftovers = rest.filter(::isRecoverableSavedThreadDirectory).distinct(),
        indexCleared = PURGE_MARKER_INDEX_CLEARED_LINE in rest,
    )
}

/** Wall-clock disagreement smaller than this is jitter, not a clock that was set back. */
private const val PURGE_CUTOFF_CLOCK_TOLERANCE_MILLIS = 2_000L

/**
 * Whether a delete-all at [nowMillis] records itself over the earlier cutoff ([cutoffMillis], taken at [mark]): compared
 * with the earlier one placed on today's clock, not with its raw time. Compared raw, a delete-all after the clock was set
 * back recorded nothing, and a save started between the two delete-alls was indexed again after the second.
 */
internal fun aDeleteAllRecordsItsCutoff(cutoffMillis: Long, mark: TimeMark?, nowMillis: Long): Boolean =
    nowMillis >= effectivePurgeCutoffMillis(cutoffMillis, mark, nowMillis)

/**
 * The purge cutoff on the clock as it reads now. A save counts as started before a purge when
 * its start time is at or before the cutoff, and both are wall-clock times. If the clock was
 * set back after the purge, every later save would be stamped before the cutoff and silently
 * discarded until the clock caught up. The monotonic [mark] shows how long ago the purge
 * really was, which places it correctly on the new clock. A forward step needs no correction:
 * saves that began before the purge carry the older, smaller stamps.
 */
internal fun effectivePurgeCutoffMillis(cutoffMillis: Long, mark: TimeMark?, nowMillis: Long): Long {
    if (mark == null || cutoffMillis == Long.MIN_VALUE) return cutoffMillis
    val purgedAtOnCurrentClock = nowMillis - mark.elapsedNow().inWholeMilliseconds
    return if (purgedAtOnCurrentClock < cutoffMillis - PURGE_CUTOFF_CLOCK_TOLERANCE_MILLIS) {
        purgedAtOnCurrentClock
    } else {
        cutoffMillis
    }
}
