package com.valoser.futacha.wear.sync

import android.content.Context
import com.valoser.futacha.wear.WearLog
import com.valoser.futacha.shared.util.PreferencesCommit
import com.valoser.futacha.shared.util.commitEdits
import com.valoser.futacha.shared.watch.WatchReadAloudOrder
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchTitlesHiddenWord
import com.valoser.futacha.shared.watch.asAllowedNow
import com.valoser.futacha.shared.watch.compareWithoutClock
import com.valoser.futacha.shared.watch.madeOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * When what the watch shows keeps no thread titles, pictures or previews, kept on disk: the phone clock up to which they
 * are hidden, and where the phone stood among its snapshots when it said its app lock was set ([WatchTitlesHiddenWord]).
 * Everything the watch shows from the phone (the history, by the listener, the Data Layer read-back and the stored load;
 * the watch-word alerts) is decided here.
 *
 * Before, each kept the time in memory only, so a watch process that ended after the phone's word took the earlier
 * history back with its titles from the Data Layer item (the phone in another mode sends no new one), and an alert that
 * arrived late showed its titles. On disk, a new process keeps it.
 *
 * - A history the phone made at or before the order it sent with its lock keeps no titles, whatever its time.
 * - A history with titles made after that order proves the lock was taken off since (the phone sends titles only with no
 *   lock set, and read the order after setting it): it is shown, and the cutoff is cleared, whatever either clock says.
 *   A phone clock that was ahead at the lock and was set right later ends nothing else: everything since then carries an
 *   earlier time.
 * - With no order to compare (an older phone; a lock word in the decimal form, which turns the comparison off until an
 *   ordered word; a history without a full order), only the clock decides: hidden up to the phone clock of the lock, or
 *   of the history held when it came. Never lowered that way, so after a phone clock that was ahead is set right, the
 *   titles stay hidden until the phone clock passes it again (or an ordered word and a later history prove the lock off).
 * - Unknown counts as hidden: a state that cannot be read hides everything and proves nothing, and is read again at each
 *   use until a read succeeds (before, one failed read was kept as read for the whole process, and a real unlock never
 *   showed the titles again without a restart).
 * - A write that fails keeps the state in memory and owed ([owesWrite]): every later piece of the store's work writes it
 *   again until a write takes it. The history already shown is rewritten without titles too, and the phone says it
 *   again when the watch comes back in reach. The failure is logged, never called written.
 *
 * - A word with no order turns the comparison off and is remembered by its phone clock ([offSince], on disk): an ordered
 *   word turns it on again only when the phone did not make it earlier by that clock. An ordered word of an earlier lock delivered
 *   after the decimal word of a later one (the phone sends the decimal form while its capability lookup fails) used to
 *   turn the comparison on with the earlier order, and a history made between the two locks showed its titles.
 *
 * [current], [write] and [load] read the disk (off the main thread); the rest reads memory only and counts a state not
 * loaded yet as hiding everything, so a piece of work that forgot to [load] first hides, never shows.
 */
internal object WatchTitlesHiddenUpTo {
    private const val PREFS_NAME = "futacha_watch_titles_hidden"
    private const val UP_TO_KEY = "up_to_phone_millis"
    private const val ORDER_SESSION_ORDER_KEY = "lock_session_order"
    private const val ORDER_SESSION_ID_KEY = "lock_session_id"
    private const val ORDER_SEQUENCE_KEY = "lock_sequence"
    private const val OFF_SINCE_KEY = "order_off_since_phone_millis"
    private const val NONE = Long.MIN_VALUE
    /** Words told before the state was loaded, laid over it once read; past this many the comparison is turned off. */
    private const val PENDING_MAX = 16

    private val lock = Any()
    // Read and written under [lock]; volatile as every field of a process-wide object.
    @Volatile private var upTo: Long? = null
    @Volatile private var lockOrder: WatchReadAloudOrder? = null
    /** The phone clock of the newest word that turned the comparison off (no order, or none comparable); null when on. */
    @Volatile private var offSince: Long? = null
    @Volatile private var loaded = false
    /** The words told before [loaded], in the order they came. */
    private val pending = mutableListOf<WatchTitlesHiddenWord>()
    /**
     * The asked state and the written one: [changes] counts each change in memory, [writtenChanges] the count a write
     * proved on disk. While they differ the state is owed to the disk ([owesWrite]), and every piece of the store's work
     * writes it again until a write takes it (a refused queue, a failed commit, or a write that never ran left it in
     * memory only, and nothing wrote it again unless the lock was taken off).
     */
    @Volatile private var changes = 0L
    @Volatile private var writtenChanges = 0L
    /** Writes begun so far: a write that another began during proves nothing (either may have reached the disk last). */
    @Volatile private var writesBegun = 0L

    /** Raises the cutoff to [phoneMillis] in memory at once (no disk): what is decided from now on hides up to it. */
    fun raiseInMemory(phoneMillis: Long) {
        synchronized(lock) {
            val next = maxOf(upTo ?: phoneMillis, phoneMillis)
            if (next != upTo) changes += 1
            upTo = next
        }
    }

    /** Whether the state in memory is not yet known to be on disk ([write] takes it). */
    fun owesWrite(): Boolean = synchronized(lock) { changes != writtenChanges }

    /** The phone's lock word, in memory at once (no disk): raises the cutoff and takes its order ([laidOver]). */
    fun tellLockSet(word: WatchTitlesHiddenWord) {
        synchronized(lock) {
            changes += 1
            upTo = maxOf(upTo ?: word.phoneMillis, word.phoneMillis)
            if (loaded) {
                layOver(word)
            } else if (pending.size < PENDING_MAX) {
                pending += word
            } else {
                // Too many to keep: the comparison is turned off from the newest of them.
                val newest = (pending.map { it.phoneMillis } + word.phoneMillis).max()
                pending.clear()
                pending += WatchTitlesHiddenWord(newest, null)
            }
        }
    }

    /**
     * The lock order after [word]; called holding [lock]. None (the decimal form) or one that cannot be compared turns the
     * comparison off, remembered by the word's phone clock; with it off, an ordered word turns it on only when not made
     * earlier by that clock (a late word of an earlier lock keeps it off); a later order replaces the held one; an earlier one (a
     * late word) changes nothing.
     */
    private fun layOver(word: WatchTitlesHiddenWord) {
        val order = word.order
        val held = lockOrder
        val off = offSince
        val compared = if (order != null && held != null) order.compareWithoutClock(held) else null
        when {
            order == null || (held != null && compared == null) -> turnOff(word.phoneMillis)
            held == null && off != null && word.phoneMillis < off -> Unit
            held == null -> { lockOrder = order; offSince = null }
            compared != null && compared > 0 -> lockOrder = order
        }
    }

    private fun turnOff(phoneMillis: Long) {
        lockOrder = null
        offSince = maxOf(offSince ?: phoneMillis, phoneMillis)
    }

    /** The cutoff now: what is on disk and what was raised in this process, whichever is later; null when none. */
    fun current(context: Context): Long? {
        synchronized(lock) { if (loaded) return upTo }
        val onDisk = runCatching {
            val prefs = WatchPreferences.open(context, PREFS_NAME)
            val time = prefs.getLong(UP_TO_KEY, NONE).takeIf { it != NONE }
            val order = WatchReadAloudOrder(
                prefs.getLong(ORDER_SESSION_ORDER_KEY, 0L), prefs.getLong(ORDER_SESSION_ID_KEY, 0L), prefs.getLong(ORDER_SEQUENCE_KEY, -1L),
            ).takeIf { it.sessionOrder > 0L && it.sessionId != 0L && it.sequence >= 0L }
            Triple(time, order, prefs.getLong(OFF_SINCE_KEY, NONE).takeIf { it != NONE })
        }.getOrElse { failure ->
            // Not taken as read: everything stays hidden, and the next use reads again.
            WearLog.failure(TAG, "Reading when the titles were hidden; all are hidden until a read succeeds", failure)
            return Long.MAX_VALUE
        }
        return synchronized(lock) {
            if (!loaded) {
                upTo = listOfNotNull(upTo, onDisk.first).maxOrNull()
                lockOrder = onDisk.second
                offSince = onDisk.third
                pending.forEach(::layOver)
                pending.clear()
                loaded = true
            }
            upTo
        }
    }

    /**
     * Whether an alert the phone detected at its clock [madeAtMillis], at its place [madeOrder] among the phone's snapshots
     * (null from an older phone), keeps no titles. With both the alert's and the lock's order, they decide with no clock:
     * made at or before the lock's order, hidden; after it, shown (the phone sends no alert under its lock). Otherwise the
     * clock decides as before. Reads the disk the first time.
     */
    fun hidden(context: Context, madeAtMillis: Long, madeOrder: WatchReadAloudOrder?): Boolean {
        val cutoff = current(context)
        return when (val placed = placeByOrder(madeOrder)) {
            null -> cutoff?.let { madeAtMillis <= it } ?: false
            else -> placed <= 0
        }
    }

    /**
     * Where [madeOrder] stands against the lock's order with no clock (positive: after it), from memory; null when either
     * has none, they cannot be compared, or the state is not loaded yet (the clock then decides, which hides everything
     * until it is loaded).
     */
    fun placeByOrder(madeOrder: WatchReadAloudOrder?): Int? = synchronized(lock) {
        if (!loaded) return null
        madeOrder?.let { made -> lockOrder?.let { made.compareWithoutClock(it) } }
    }

    /** Reads the state from disk once, off the caller's thread. */
    suspend fun load(context: Context) {
        val _ = withContext(Dispatchers.IO) { current(context) }
    }

    /** The cutoff from memory: [Long.MAX_VALUE] (everything hidden) until it was loaded. */
    fun upToKnown(): Long? = synchronized(lock) { if (loaded) upTo else Long.MAX_VALUE }

    /**
     * [incoming] as it may be shown now, from memory only: without titles when the phone made it at or before its lock's
     * order, or (with no order to compare) at or before the cutoff. One with titles made after the lock's order clears
     * the state in memory (the lock was taken off since): true in the answer, and the caller writes it ([write]).
     */
    fun allowedNow(incoming: WatchSnapshot): Pair<WatchSnapshot, Boolean> = synchronized(lock) {
        if (!loaded) return incoming.asAllowedNow(titlesHiddenNow = true) to false
        val held = lockOrder
        val compared = incoming.madeOrder?.let { made -> held?.let { made.compareWithoutClock(it) } }
        when {
            compared == null -> incoming.asAllowedNow(titlesHiddenNow = upTo?.let { incoming.generatedAtMillis <= it } ?: false) to false
            compared <= 0 -> incoming.asAllowedNow(titlesHiddenNow = true) to false
            // Made after the lock's order: with titles, the phone had no lock set then; without, it hid them itself.
            incoming.asAllowedNow(titlesHiddenNow = true) != incoming -> {
                upTo = null
                lockOrder = null
                offSince = null
                changes += 1
                incoming to true
            }
            else -> incoming to false
        }
    }

    /** Writes the state now to disk; true only when the commit says it is there. A state that could not be read: false. */
    fun write(context: Context): Boolean {
        if (current(context) == Long.MAX_VALUE) return false
        // The state and its count read together: what is written is exactly the state of that count.
        val (value, order, off, count, begun) = synchronized(lock) { WriteStart(upTo, lockOrder, offSince, changes, ++writesBegun) }
        // Not written: the memory may hold it (reads prove nothing); the next write commits it again.
        val answer = try {
            WatchPreferences.open(context, PREFS_NAME).commitEdits {
                if (value == null) remove(UP_TO_KEY) else putLong(UP_TO_KEY, value)
                if (off == null) remove(OFF_SINCE_KEY) else putLong(OFF_SINCE_KEY, off)
                if (order == null) {
                    remove(ORDER_SESSION_ORDER_KEY).remove(ORDER_SESSION_ID_KEY).remove(ORDER_SEQUENCE_KEY)
                } else {
                    putLong(ORDER_SESSION_ORDER_KEY, order.sessionOrder).putLong(ORDER_SESSION_ID_KEY, order.sessionId)
                        .putLong(ORDER_SEQUENCE_KEY, order.sequence)
                }
            }
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // opening the file (never on the main thread)
            PreferencesCommit.NotWritten(failure)
        }
        if (answer is PreferencesCommit.NotWritten) {
            WearLog.failure(TAG, "Writing when the titles were hidden; kept for this process", answer.cause)
        }
        val written = answer == PreferencesCommit.Written
        // Taken only when no other write began meanwhile: either could have reached the disk last, so it stays owed and
        // the next write commits the state as it is then.
        if (written) synchronized(lock) { if (writesBegun == begun) writtenChanges = count }
        return written
    }

    private data class WriteStart(val upTo: Long?, val order: WatchReadAloudOrder?, val offSince: Long?, val count: Long, val begun: Long)

    /** Tests: as a new process (the disk stays). */
    internal fun forgetForTest() {
        synchronized(lock) {
            upTo = null
            lockOrder = null
            offSince = null
            pending.clear()
            loaded = false
            changes = 0L
            writtenChanges = 0L
            writesBegun = 0L
        }
    }

    private const val TAG = "WatchTitlesHidden"
}
