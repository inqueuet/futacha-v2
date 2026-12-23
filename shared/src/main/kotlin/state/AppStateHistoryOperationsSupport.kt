package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.historyThreadUrl
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.WorkQueue
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one owner of the history: its rows ([AppStateHistoryCoordinator]) and the deletions kept beside them.
 *
 * Every change runs in [changes], one at a time, from its read to the end of its write, and follows one order:
 * 1. read the kept deletions (when the change needs them) and the rows as last written; either unreadable: nothing is
 *    changed, and the change says [HistoryChange.Unavailable] (never a deletion done);
 * 2. plan on them, without changing anything (a plan may run and be thrown away);
 * 3. from here on the change goes to its end whatever happens to its caller (the queue's commit): keep the deletions it
 *    adds (refused: nothing written), write the rows (refused: nothing kept, the next change reads the disk again);
 * 4. only once the rows are written: forget the deletions of the rows it brought in, and tell the other modes of those
 *    rows (only rows now on disk).
 *
 * Before 2026-12-15 the cache was replaced while a change was prepared, a second lock covered the write and a third
 * only some of the changes: a change cancelled before its write, or refused while another was prepared on it, was
 * written by the next one; deletions were forgotten before the rows they hid were written; and a history that could not
 * be read was told as a deletion done (HistoryOwnerTest).
 */
@MustUseReturnValues
@OptIn(ExperimentalAtomicApi::class)
internal class AppStateHistoryOperations(
    private val tag: String,
    private val historyCoordinator: AppStateHistoryCoordinator,
    private val scrollPersistenceCoordinator: AppStateHistoryScrollPersistenceCoordinator,
    /** Where deletions are kept across restarts (null: memory only, as before 2026-11-09). */
    private val tombstonePersistence: AppStateHistoryTombstonePersistence? = null,
    /** The wall clock (tests move it past the deletions' retention). */
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /**
     * The history's changes, in the order asked. A caller cancelled before its change's commit takes it out (nothing of
     * it ran but reads); after it, the change goes to its end alone (FreeAtOnce: the callers let go of nothing it uses).
     */
    private val changes = WorkQueue("history", MAX_WAITING_CHANGES)

    // Touched only inside [changes]. Read only through [deletionsOf] (WholeThreadDeletionMatchArchitectureTest).
    private val deletedHistoryAtByKey = mutableMapOf<String, HistoryTombstone>()

    /** The keys of [deletedHistoryAtByKey] by their thread URL, rebuilt whenever it changes ([indexDeletions]). */
    private val deletedKeysByUrl = HashMap<String, MutableSet<String>>()
    private var lastClearAtMillis: Long = 0L

    /**
     * The newest deletion time among the deletions dropped to keep the list short (here or in the kept record): a copy
     * visited at or before it may be a dropped deletion's row, so it is not brought back by itself, as after a clear.
     */
    private var droppedBeforeMillis: Long = 0L

    /**
     * The highest deletion number dropped from memory: an open or a reopen asked before it can no longer tell whether
     * its row was deleted since, so it is refused (the person's next open is a new request). Numbers, not times: a
     * clock set forward cannot make an old request pass.
     */
    private var trimmedThroughSequence: Long = 0L

    /**
     * The opens kept for としあき(仮)'s store ([PersistedOtherModeOpens]) by thread URL, oldest first, each with a mark
     * that is new whenever the URL is kept again: an acknowledgement removes only what it read, never a later open of
     * the same thread. Read once, on first use.
     */
    private val otherModeOpens = LinkedHashMap<String, Long>()
    private var otherModeOpenMarks = 0L
    private var otherModeOpensLoaded = false

    // Orders deletions for imports and opens. Wall-clock times can go backwards or tie, so "deleted after it was asked"
    // is decided by this counter.
    private var deletionSequence: Long = 0L
    private var lastClearSequence: Long = 0L
    private val activeImports = mutableSetOf<HistoryImportTicket>()
    private var tombstonesLoaded = false

    /**
     * Rows another mode is about to write (としあき(仮)'s visit), keyed by identity, with when the reopen was asked: their
     * deletion is forgotten when the row comes in (through [updateHistory]), never before. Memory only and bounded: a
     * row that never comes keeps its deletion, also after a restart.
     */
    private val awaitedReopens = LinkedHashMap<String, Long>()

    /** [awaitedReopens] by thread URL: a reopen of the same thread under another board id is the same reopen. */
    private val awaitedReopensByUrl = LinkedHashMap<String, Long>()

    /** [deletionSequence] for [askOpen], which a screen calls without suspending. */
    private val publishedDeletionSequence = AtomicLong(0L)

    private val openedRows = MutableSharedFlow<List<ThreadHistoryEntry>>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    /**
     * Rows the person opened or chose to bring in (an open, an import, a restore), written and whose deletion is
     * forgotten here. The shared history copy (compat/shared/SharedHistory.kt) forgets it in としあき(仮)'s store too.
     */
    val historyOpens: SharedFlow<List<ThreadHistoryEntry>> = openedRows.asSharedFlow()

    /** What a change asks, planned on the rows read and the deletions kept; nothing in it has happened yet. */
    private class Plan<T>(
        /** The rows to write; null: none to write. */
        val rows: List<ThreadHistoryEntry>?,
        val result: T,
        /** Deletions to keep before the rows are written. */
        val deletions: List<DeletedRow> = emptyList(),
        /** A clear: its time is kept before the rows are written. */
        val clear: Boolean = false,
        /** Rows brought in: their deletion is forgotten and the other modes are told, once the rows are written. */
        val broughtIn: Collection<ThreadHistoryEntry> = emptyList(),
        /** Whether to tell the other modes of [broughtIn]. */
        val tell: Boolean = true,
        /**
         * Runs inside the change once the history is as planned (written, or already so), before the next change. Only
         * for a change that runs alone (one that needs the deletions).
         */
        val onDone: (() -> Unit)? = null,
    )

    /** A change asked and not yet taken by a run of the queue; [answer] is completed once it is taken. */
    private class Ask<T>(
        /** The plan reads or changes the kept deletions: it runs alone (see [takeAsks]). */
        val needsDeletions: Boolean,
        val plan: (List<ThreadHistoryEntry>) -> Plan<T>?,
    ) {
        val answer = CompletableDeferred<HistoryChange<T>>()
    }

    // Changes asked and not yet taken, in the order asked. Touched only in short sections under [asksLock], with no I/O.
    private val asksLock = Any()
    private val asks = ArrayDeque<Ask<*>>()

    /**
     * Runs one change: see the class's order. [needsDeletions]: the plan reads the kept deletions (they are read first,
     * and an unreadable set refuses the change instead of planning, or later writing, on a partial one).
     *
     * Changes that wait together are written together (as before 2026-12-15, when a write running let the next ones
     * join one write): a run of the queue takes every change waiting at its front that needs no deletions, plans them one
     * after another on the same rows and writes once; all are written, or all are refused. A change that needs the
     * deletions runs alone, so a deletion is never planned around by another change of the same write. A caller cancelled
     * before a run took its change withdraws it (nothing of it happens); once taken, it is past its commit point and goes
     * to its end.
     */
    private suspend fun <T> change(needsDeletions: Boolean, plan: (List<ThreadHistoryEntry>) -> Plan<T>?): HistoryChange<T> {
        val ask = Ask(needsDeletions, plan)
        synchronized(asksLock) { asks.addLast(ask) }
        val ran = try {
            betweenAskAndRunForTest?.invoke()
            changes.run(WorkQueue.CallerCancel.FreeAtOnce) { commit { do runAsks() while (isWaiting(ask)) } }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Not taken yet: nothing of it happens. Taken: it is past its commit point and goes to its end. Either way the
            // cancel goes on.
            val _ = withdraw(ask)
            throw cancelled
        }
        ran.exceptionOrNull()?.let { refused -> if (withdraw(ask)) return HistoryChange.Refused(refused) }
        // Taken by this run or an earlier one, which answered it before it ended.
        return ask.answer.await()
    }

    /**
     * Whether no run took [ask] yet. A run goes on until its own change is taken: an ask and its run are added in two steps,
     * so a run may find another change at the front, and the run of that one may be gone (its caller was cancelled). A run
     * that then ended left its own change with no run, waited for until another change came.
     */
    private fun isWaiting(ask: Ask<*>): Boolean = synchronized(asksLock) { ask in asks }

    /** Tests: runs between adding a change and adding its run, the two steps other changes may come between. */
    @Volatile internal var betweenAskAndRunForTest: (suspend () -> Unit)? = null

    /** Takes [ask] back if no run took it yet; whether it did. */
    private fun withdraw(ask: Ask<*>): Boolean = synchronized(asksLock) { asks.remove(ask) }

    /** The changes the next write makes: the first waiting one when it needs the deletions, else every one at the front that does not. */
    private fun takeAsks(): List<Ask<*>> = synchronized(asksLock) {
        val first = asks.firstOrNull() ?: return@synchronized emptyList()
        if (first.needsDeletions) {
            listOf(asks.removeFirst())
        } else {
            buildList { while (asks.firstOrNull()?.needsDeletions == false) add(asks.removeFirst()) }
        }
    }

    /** One run of the queue, inside its commit: answers every change it takes, whatever happens. */
    private suspend fun runAsks() {
        val taken = takeAsks()
        if (taken.isEmpty()) return
        try {
            if (taken.size == 1 && taken[0].needsDeletions) runAlone(taken[0]) else runTogether(taken)
        } finally {
            taken.forEach { it.answer.complete(HistoryChange.Refused(IllegalStateException("The history change was not answered"))) }
        }
    }

    private suspend fun <T> runAlone(ask: Ask<T>) {
        val answer: HistoryChange<T> = run {
            loadDeletions()?.let { return@run HistoryChange.Unavailable(it) }
            val rows = when (val read = historyCoordinator.current()) {
                is HistoryRead.Read -> read.rows
                is HistoryRead.Unavailable -> return@run HistoryChange.Unavailable(read.reason)
            }
            val planned = ask.plan(rows) ?: return@run HistoryChange.Unchanged(null)
            apply(rows, planned)
        }
        ask.answer.complete(answer)
    }

    /** Changes that need no deletions, planned one after another on the same rows and written once. */
    private suspend fun runTogether(taken: List<Ask<*>>) {
        val rows = when (val read = historyCoordinator.current()) {
            is HistoryRead.Read -> read.rows
            is HistoryRead.Unavailable -> {
                taken.forEach { it.answer.complete(HistoryChange.Unavailable(read.reason)) }
                return
            }
        }
        var planned = rows
        val answers = taken.map { ask -> planTogether(ask, planned).also { (next, _) -> planned = next }.second }
        if (planned == rows) {
            answers.forEach { it.unchanged() }
            return
        }
        val change = apply(rows, Plan(planned, Unit))
        answers.forEach { answer ->
            when (change) {
                is HistoryChange.Committed -> answer.done(change.written)
                is HistoryChange.Unchanged -> answer.unchanged()
                is HistoryChange.Unavailable -> answer.failed(change)
                is HistoryChange.Refused -> answer.failed(change)
            }
        }
    }

    /** What one change of a write together answers, once the write is known. */
    private class Pending<T>(val ask: Ask<T>, val result: T?, val changed: Boolean) {
        fun done(written: List<ThreadHistoryEntry>) {
            @Suppress("UNCHECKED_CAST") // result is the plan's T whenever changed is true
            ask.answer.complete(if (changed) HistoryChange.Committed(result as T, written) else HistoryChange.Unchanged(result))
        }

        fun unchanged() {
            ask.answer.complete(HistoryChange.Unchanged(result))
        }

        fun failed(failure: HistoryChange<Nothing>) {
            ask.answer.complete(failure)
        }
    }

    private fun <T> planTogether(ask: Ask<T>, rows: List<ThreadHistoryEntry>): Pair<List<ThreadHistoryEntry>, Pending<T>> {
        val plan = ask.plan(rows) ?: return rows to Pending(ask, null, changed = false)
        check(plan.deletions.isEmpty() && !plan.clear && plan.broughtIn.isEmpty() && plan.onDone == null) {
            "a change written together with others must not touch the deletions"
        }
        val next = plan.rows ?: rows
        return next to Pending(ask, plan.result, changed = next != rows)
    }

    /** Steps 3 and 4 of a change, inside the queue's commit. */
    private suspend fun <T> apply(rows: List<ThreadHistoryEntry>, plan: Plan<T>): HistoryChange<T> {
        if (plan.deletions.isNotEmpty() || plan.clear) {
            keepDeletions(plan.deletions, plan.clear)?.let { return HistoryChange.Refused(it) }
        }
        val toWrite = plan.rows?.takeIf { it != rows }
        if (plan.tell) keepOtherModeOpens(plan.broughtIn)
        val written = if (toWrite == null) {
            rows
        } else {
            val current = rows.mapTo(HashSet(), ::historyEntryIdentity)
            val added = toWrite.map(::historyEntryIdentity).filterTo(HashSet()) { it !in current }
            val (bounded, trimmed) = historyCoordinator.bounded(toWrite, added)
            try {
                historyCoordinator.write(bounded)
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // any storage failure refuses the change; a cancellation goes on
                if (e is kotlinx.coroutines.CancellationException) throw e
                Logger.e(tag, "Failed to write the history", e)
                return HistoryChange.Refused(e)
            }
            historyCoordinator.reportTrimmed(trimmed)
            bounded
        }
        if (plan.broughtIn.isNotEmpty()) {
            val onDisk = written.mapTo(HashSet(), ::historyEntryIdentity)
            val brought = plan.broughtIn.filter { historyEntryIdentity(it) in onDisk }
            forgetDeletions(brought)
            if (plan.tell && brought.isNotEmpty()) openedRows.tryEmit(brought)
        }
        plan.onDone?.invoke()
        return if (toWrite == null) HistoryChange.Unchanged(plan.result) else HistoryChange.Committed(plan.result, written)
    }

    /** Reads the opens kept for the other mode once; their failure (null when read), tried again by the next use. */
    private suspend fun loadOtherModeOpens(): Throwable? {
        if (otherModeOpensLoaded) return null
        val persistence = tombstonePersistence ?: run { otherModeOpensLoaded = true; return null }
        return try {
            val kept = loadOtherModeOpens(persistence.readOtherModeOpens())
            val meanwhile = otherModeOpens.toMap()
            otherModeOpens.clear()
            kept.forEach { otherModeOpens[it] = ++otherModeOpenMarks }
            // An open made meanwhile is newer than the kept one: it moves to the end.
            meanwhile.forEach { (url, mark) -> otherModeOpens.remove(url); otherModeOpens[url] = mark }
            otherModeOpensLoaded = true
            null
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) { // any storage failure; a cancellation goes on
            if (error is kotlinx.coroutines.CancellationException) throw error
            Logger.w(tag, "Failed to load the opens kept for the other mode: ${error.message}")
            error
        }
    }

    /**
     * Keeps the thread URLs of [rows] for the other mode before they are written, so a kill after the write cannot lose
     * the notice. The other side applies a URL only when this history holds its thread then, so a write that fails after
     * this leaves a notice it drops. When the kept list cannot be read or written it is logged and the notice still goes
     * out in this run ([historyOpens]); it is not kept over the list it could not read.
     */
    private suspend fun keepOtherModeOpens(rows: Collection<ThreadHistoryEntry>) {
        val urls = rows.mapNotNull { it.historyThreadUrl() }
        if (urls.isEmpty()) return
        val unreadable = loadOtherModeOpens()
        urls.forEach { url -> otherModeOpens.remove(url); otherModeOpens[url] = ++otherModeOpenMarks }
        while (otherModeOpens.size > MAX_PENDING_OTHER_MODE_OPENS) {
            Logger.w(tag, "Too many opens kept for the other mode; the oldest goes")
            otherModeOpens.remove(otherModeOpens.keys.first())
        }
        if (unreadable == null) writeOtherModeOpens()
    }

    private suspend fun writeOtherModeOpens() {
        val persistence = tombstonePersistence ?: return
        try {
            persistence.writeOtherModeOpens(PersistedOtherModeOpens(urls = otherModeOpens.keys.toList()))
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) { // any storage failure; a cancellation goes on
            if (error is kotlinx.coroutines.CancellationException) throw error
            Logger.w(tag, "Failed to keep the opens for the other mode: ${error.message}")
        }
    }

    /** The opens kept for the other mode, oldest first; read in the change queue, so every open in it has been written. */
    suspend fun otherModeOpens(): Result<List<OtherModeOpen>> = changes.run(WorkQueue.CallerCancel.FreeAtOnce) {
        loadOtherModeOpens()?.let { throw AppStateHistoryUnavailableException(it) }
        otherModeOpens.map { (url, mark) -> OtherModeOpen(url, mark) }
    }

    /** The other side took [opens] (or found their rows gone): they go, unless their thread was opened again since. */
    suspend fun otherModeOpensApplied(opens: Collection<OtherModeOpen>): Result<Unit> = changes.run(WorkQueue.CallerCancel.FreeAtOnce) {
        loadOtherModeOpens()?.let { throw AppStateHistoryUnavailableException(it) }
        if (opens.count { open -> otherModeOpens.remove(open.threadUrl, open.mark) } > 0) writeOtherModeOpens()
    }

    /** Reads the kept deletions once; their failure (null when read). A failed read is tried again by the next change. */
    private suspend fun loadDeletions(): Throwable? {
        if (tombstonesLoaded) return null
        val persistence = tombstonePersistence ?: run { tombstonesLoaded = true; return null }
        return try {
            val loaded = loadHistoryTombstones(persistence.read(), nowMillis())
            loaded.tombstones.forEach { (key, value) -> if (key !in deletedHistoryAtByKey) deletedHistoryAtByKey[key] = value }
            indexDeletions()
            lastClearAtMillis = maxOf(lastClearAtMillis, loaded.clearedAtMillis)
            droppedBeforeMillis = maxOf(droppedBeforeMillis, loaded.droppedBeforeMillis)
            tombstonesLoaded = true
            null
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) { // any storage failure; a cancellation goes on
            if (error is kotlinx.coroutines.CancellationException) throw error
            Logger.w(tag, "Failed to load history tombstones: ${error.message}")
            error
        }
    }

    /**
     * Keeps [deletions] (and a clear) before the rows go: written first, so a kill after cannot bring an old copy back.
     * Kept in memory only once written: a refused write leaves the deletions as they were. The failure, null when kept.
     */
    private suspend fun keepDeletions(deletions: List<DeletedRow>, clear: Boolean): Throwable? {
        val now = nowMillis()
        val next = HashMap(deletedHistoryAtByKey)
        var sequence = deletionSequence
        var clearSequence = lastClearSequence
        if (clear) clearSequence = ++sequence
        deletions.forEach { row -> next[row.key] = HistoryTombstone(now, ++sequence, row.lastVisit, row.threadUrl) }
        val trimmed = trimDeletedHistoryTombstones(next, now)
        val clearedAt = if (clear) maxOf(lastClearAtMillis, now) else lastClearAtMillis
        val kept = selectPersistedHistoryTombstones(next, clearedAt, maxOf(droppedBeforeMillis, trimmed.newestAtMillis), now)
        val persistence = tombstonePersistence
        if (persistence != null) {
            try {
                persistence.write(kept)
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) { // any storage failure; a cancellation goes on
                if (error is kotlinx.coroutines.CancellationException) throw error
                Logger.w(tag, "Failed to save history tombstones: ${error.message}")
                return error
            }
        }
        deletedHistoryAtByKey.clear()
        deletedHistoryAtByKey.putAll(next)
        indexDeletions()
        lastClearAtMillis = clearedAt
        droppedBeforeMillis = kept.droppedBeforeMillis
        trimmedThroughSequence = maxOf(trimmedThroughSequence, trimmed.highestSequence)
        lastClearSequence = clearSequence
        deletionSequence = sequence
        publishedDeletionSequence.store(sequence)
        return null
    }

    /**
     * Forgets the deletions of [rows] (rows now on disk), by their key and by their thread URL. A failed write is logged:
     * the rows are there, the kept deletion only stops old copies of rows already present.
     */
    private suspend fun forgetDeletions(rows: Collection<ThreadHistoryEntry>) {
        val identities = rows.map(::HistoryThreadIdentity)
        identities.forEach { id ->
            awaitedReopens.remove(id.key)
            id.url?.let(awaitedReopensByUrl::remove)
        }
        val keys = identities.flatMapTo(HashSet()) { id -> deletionKeysOf(id) }
        if (keys.count { deletedHistoryAtByKey.remove(it) != null } == 0) return
        indexDeletions()
        val persistence = tombstonePersistence ?: return
        try {
            val kept = selectPersistedHistoryTombstones(deletedHistoryAtByKey, lastClearAtMillis, droppedBeforeMillis, nowMillis())
            persistence.write(kept)
            droppedBeforeMillis = kept.droppedBeforeMillis
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) { // any storage failure; a cancellation goes on
            if (error is kotlinx.coroutines.CancellationException) throw error
            Logger.w(tag, "Failed to save history tombstones: ${error.message}")
        }
    }

    /**
     * としあき(仮) reopened [entries] and writes them in its own store; their deletion is forgotten here when they come in
     * (through [updateHistory]), never before: a visit write that never comes leaves the deletion kept. A deletion or a
     * clear made after [request] was asked still wins.
     */
    suspend fun forgetHistoryTombstones(entries: Collection<ThreadHistoryEntry>, request: HistoryOpenRequest) {
        if (entries.isEmpty()) return
        val asked = request.asked()
        val identities = entries.map(::HistoryThreadIdentity).filter { it.key.isNotBlank() }
        // Refused or full: the deletions stay, the safe side (the row comes in at the person's next open).
        val _ = changes.run(WorkQueue.CallerCancel.FreeAtOnce) {
            identities.forEach { id ->
                awaitedReopens.remove(id.key)
                awaitedReopens[id.key] = asked.at
                id.url?.let { url ->
                    awaitedReopensByUrl.remove(url)
                    awaitedReopensByUrl[url] = asked.at
                }
            }
            while (awaitedReopens.size > MAX_AWAITED_REOPENS) awaitedReopens.remove(awaitedReopens.keys.first())
            while (awaitedReopensByUrl.size > MAX_AWAITED_REOPENS) awaitedReopensByUrl.remove(awaitedReopensByUrl.keys.first())
        }
    }

    /** An open of the thread [key] names, asked now. */
    fun askOpen(threadId: String, boardId: String, boardUrl: String): HistoryOpenRequest =
        AskedHistoryOpen(historyEntryIdentity(threadId, boardId, boardUrl), publishedDeletionSequence.load())

    /** A reopen of rows known only later (a restored tab, a tab shown in としあき(仮)), asked now. */
    fun askReopen(): HistoryOpenRequest = AskedHistoryOpen(key = null, at = publishedDeletionSequence.load())

    // When each thread's scroll position was last written. The throttle cannot use
    // lastVisitedEpochMillis because scrolling no longer updates it.
    private val scrollPersistGate = Mutex()
    private val lastScrollPersistAtByKey = LinkedHashMap<String, Long>()

    /** Tests only: replaces the whole history (no product path calls it), forgetting the deletions of its rows. */
    suspend fun setHistory(history: List<ThreadHistoryEntry>): HistoryChange<Unit> =
        change(needsDeletions = true) { _ -> Plan(rows = history, result = Unit, broughtIn = history, tell = false) }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearHistory(): HistoryChange<Int> {
        scrollPersistenceCoordinator.cancelAllPending()
        // The clear time is kept before the rows go (audit F3): a copy read before the clear must not come back after a
        // restart. Each row's deletion too, ordered by its last visit.
        return change(needsDeletions = true) { current ->
            Plan(
                rows = emptyList(),
                result = current.size,
                deletions = current.deletionsOf(),
                clear = true,
            )
        }
    }

    /** Checks the archive coverage inside the same change that removes the rows; the rows removed, null when not covered. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun clearHistoryIf(covered: (List<ThreadHistoryEntry>) -> Boolean): HistoryChange<List<ThreadHistoryEntry>> =
        change(needsDeletions = true) { current ->
            // The deletions before the rows go (before 2026-12-15 they were kept after: a kill between let them back).
            if (covered(current)) Plan(rows = emptyList(), result = current, deletions = current.deletionsOf()) else null
        }

    /**
     * An automatic change (the shared history copy, a refresh): rows [transform] adds come in only when newer than their
     * deletion and than the last clear, or when としあき(仮) asked to reopen them ([forgetHistoryTombstones]).
     */
    suspend fun updateHistory(transform: (List<ThreadHistoryEntry>) -> List<ThreadHistoryEntry>): HistoryChange<Unit> =
        change(needsDeletions = true) { currentHistory ->
            val currentKeys = currentHistory.mapTo(mutableSetOf(), ::historyEntryIdentity)
            val brought = mutableListOf<ThreadHistoryEntry>()
            val updated = transform(currentHistory).filter { candidate ->
                val id = HistoryThreadIdentity(candidate)
                if (id.key in currentKeys) return@filter true
                // Every deletion of the thread, under its key or its URL: each one must let it in.
                val tombstones = deletionsOf(id)
                val reopenAskedAt = listOfNotNull(awaitedReopens[id.key], id.url?.let(awaitedReopensByUrl::get)).maxOrNull()
                val reopened = reopenAskedAt != null && lastClearSequence <= reopenAskedAt &&
                    trimmedThroughSequence <= reopenAskedAt && tombstones.all { it.sequence <= reopenAskedAt }
                val newer = candidate.lastVisitedEpochMillis > lastClearAtMillis &&
                    candidate.lastVisitedEpochMillis > droppedBeforeMillis &&
                    tombstones.all { candidate.lastVisitedEpochMillis > it.atMillis }
                (reopened || newer).also { comes -> if (comes && (tombstones.isNotEmpty() || reopened)) brought += candidate }
            }
            if (updated == currentHistory) null else Plan(rows = updated, result = Unit, broughtIn = brought, tell = false)
        }

    /**
     * The rows here under the board they now belong to ([move] names each row's new board; the same row when it does
     * not move). Every row stays: [updateHistory] takes a row under a new key for one brought in, and refused it when
     * its last visit was before the last clear or an old deletion. Two rows that become one thread are one row, the
     * later visit's, at the first one's place.
     */
    suspend fun rekeyHistory(move: (ThreadHistoryEntry) -> ThreadHistoryEntry): HistoryChange<Unit> =
        change(needsDeletions = true) { current ->
            val moved = LinkedHashMap<String, ThreadHistoryEntry>()
            current.map(move).forEach { row ->
                val key = historyEntryIdentity(row)
                val held = moved[key]
                if (held == null || held.lastVisitedEpochMillis < row.lastVisitedEpochMillis) moved[key] = row
            }
            val updated = moved.values.toList()
            if (updated == current) null else Plan(rows = updated, result = Unit)
        }

    /**
     * A restore the person chose (a settings backup): like [updateHistory], but a row [transform] adds comes in whatever
     * its time, and its deletion is forgotten once it is written. Rows that do not fit in the history's limit stay out,
     * the oldest visited first; the restore counts what is there afterwards. The rows already here are not pushed out.
     */
    suspend fun restoreHistory(transform: (List<ThreadHistoryEntry>) -> List<ThreadHistoryEntry>): HistoryChange<Unit> =
        change(needsDeletions = true) { currentHistory ->
            val currentKeys = currentHistory.mapTo(mutableSetOf(), ::historyEntryIdentity)
            val asked = transform(currentHistory)
            val added = asked.filter { historyEntryIdentity(it) !in currentKeys }
                .sortedByDescending { it.lastVisitedEpochMillis }
                .take((historyCoordinator.maxEntries - currentKeys.size).coerceAtLeast(0))
            val comesIn = added.mapTo(HashSet(), ::historyEntryIdentity)
            val updated = asked.filter { row -> historyEntryIdentity(row).let { it in currentKeys || it in comesIn } }
            if (updated == currentHistory) null else Plan(rows = updated, result = Unit, broughtIn = added)
        }

    suspend fun upsertHistoryEntry(entry: ThreadHistoryEntry): HistoryChange<String> =
        change(needsDeletions = false) { current ->
            resolveAppStateHistoryUpsertPlan(current, entry)?.let { Plan(it.updatedHistory, it.metadata) }
        }

    /**
     * A person's open: the row goes in whatever its time (a row the person deleted comes back when they open it
     * again), unless the row or the whole history was deleted after [request] was asked: then the deletion wins, so a
     * late write cannot bring back a row deleted just after opening. The other modes are told only of a saved row. A
     * reopen request opens only the row it first saved.
     */
    suspend fun prependOrReplaceHistoryEntry(entry: ThreadHistoryEntry, request: HistoryOpenRequest): HistoryOpenOutcome {
        val asked = request.asked()
        val key = historyEntryIdentity(entry)
        if (!asked.mayOpen(key)) {
            Logger.w(tag, "Skipping a history open asked for another thread")
            return HistoryOpenOutcome.OtherThread
        }
        var deletedSince = false
        var otherThread = false
        val change = change(needsDeletions = true) { current ->
            if (!asked.mayOpen(key)) {
                otherThread = true
                return@change null
            }
            if (deletionsOf(HistoryThreadIdentity(entry)).any { it.sequence > asked.at } || lastClearSequence > asked.at ||
                trimmedThroughSequence > asked.at
            ) {
                deletedSince = true
                return@change null
            }
            // A reopen request is bound to its first row inside the change, so two writes of one request cannot both
            // pass the check above before either is bound.
            resolveAppStateHistoryPrependPlan(current, entry)?.let {
                Plan(it.updatedHistory, key, broughtIn = listOf(entry), onDone = { asked.bind(key) })
            }
        }
        return when (change) {
            is HistoryChange.Committed -> HistoryOpenOutcome.Saved
            is HistoryChange.Unchanged -> when {
                otherThread -> HistoryOpenOutcome.OtherThread
                deletedSince -> HistoryOpenOutcome.DeletedSince.also { Logger.i(tag, "Skipping a history open deleted since it started") }
                change.result != null -> HistoryOpenOutcome.Saved // already as asked
                else -> HistoryOpenOutcome.NotSaved.also { Logger.w(tag, "Skipping history prepend due to invalid identity") }
            }
            is HistoryChange.Unavailable -> HistoryOpenOutcome.NotSaved
            is HistoryChange.Refused -> HistoryOpenOutcome.NotSaved
        }
    }

    /** Rows the person chose to bring in (ふたったー風's `.ftt`): they go in even when deleted before, as an open would. */
    suspend fun prependOrReplaceHistoryEntries(entries: List<ThreadHistoryEntry>): HistoryChange<Int> {
        if (entries.isEmpty()) return HistoryChange.Unchanged(0)
        return change(needsDeletions = true) { current ->
            resolveAppStateHistoryBatchPrependPlan(current, entries)?.let { Plan(it.updatedHistory, it.metadata, broughtIn = entries) }
        }
    }

    suspend fun mergeHistoryEntries(entries: Collection<ThreadHistoryEntry>): HistoryChange<Int> {
        if (entries.isEmpty()) return HistoryChange.Unchanged(0)
        return change(needsDeletions = false) { current ->
            resolveAppStateHistoryMergePlan(current, entries)?.let { plan ->
                if (plan.droppedUpdateCount > 0) Logger.i(tag, "Dropped ${plan.droppedUpdateCount} stale history update(s) during merge")
                Plan(plan.updatedHistory, plan.droppedUpdateCount)
            }
        }
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun removeHistoryEntry(entry: ThreadHistoryEntry): HistoryChange<String> {
        scrollPersistenceCoordinator.cancelPendingForHistoryEntry(
            threadId = entry.threadId,
            boardId = entry.boardId,
            boardUrl = entry.boardUrl
        )
        val key = historyEntryIdentity(entry)
        if (key.isBlank()) return HistoryChange.Unchanged(null)
        return change(needsDeletions = true) { current ->
            // The deletion is kept even when this store does not hold the row: an old copy must not bring it in.
            val removed = resolveAppStateHistoryRemovalPlan(current, entry)
            Plan(removed?.updatedHistory, entry.threadId, deletions = listOf(entry).deletionsOf())
        }
    }

    /** Removes several entries with one write. Each removed entry gets a tombstone, as with [removeHistoryEntry]. */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    suspend fun removeHistoryEntries(entries: Collection<ThreadHistoryEntry>): HistoryChange<Int> {
        if (entries.isEmpty()) return HistoryChange.Unchanged(0)
        entries.forEach { entry ->
            scrollPersistenceCoordinator.cancelPendingForHistoryEntry(
                threadId = entry.threadId,
                boardId = entry.boardId,
                boardUrl = entry.boardUrl
            )
        }
        val keys = entries.map(::historyEntryIdentity).filterTo(mutableSetOf(), String::isNotBlank)
        if (keys.isEmpty()) return HistoryChange.Unchanged(0)
        return change(needsDeletions = true) { current ->
            val updated = current.filterNot { historyEntryIdentity(it) in keys }
            Plan(
                rows = updated.takeIf { it.size != current.size },
                result = current.size - updated.size,
                deletions = entries.deletionsOf(),
            )
        }
    }

    suspend fun cancelAllPendingScrollUpdates() {
        scrollPersistenceCoordinator.cancelAllPending()
    }

    suspend fun markHistorySelfPost(threadId: String, boardId: String?, postedAtMillis: Long): HistoryChange<String> =
        change(needsDeletions = false) { current ->
            resolveAppStateHistorySelfPostPlan(
                currentHistory = current,
                threadId = threadId,
                boardId = boardId,
                postedAtMillis = postedAtMillis
            )?.let { Plan(it.updatedHistory, it.metadata) }
        }

    suspend fun scheduleHistoryScrollPositionUpdate(request: AppStateHistoryScrollUpdateRequest) {
        scrollPersistenceCoordinator.schedule(request)
    }

    suspend fun updateHistoryScrollPositionImmediate(request: AppStateHistoryScrollUpdateRequest): HistoryChange<String> {
        scrollPersistenceCoordinator.cancelPending(request)
        return persistHistoryScrollPosition(request)
    }

    /**
     * Writes a scroll position without touching pending debounced writes. The debounced job itself calls this; calling
     * [updateHistoryScrollPositionImmediate] from there cancelled the running job before its file write.
     */
    suspend fun persistHistoryScrollPosition(request: AppStateHistoryScrollUpdateRequest): HistoryChange<String> {
        val persistKey = buildHistoryScrollJobKey(request.threadId, request.boardId, request.boardUrl)
        val lastPersistedAtMillis = scrollPersistGate.withLock { lastScrollPersistAtByKey[persistKey] }
        val nowMillis = Clock.System.now().toEpochMilliseconds()
        val change = change(needsDeletions = false) { current ->
            resolveAppStateHistoryScrollUpdatePlan(
                currentHistory = current,
                threadId = request.threadId,
                index = request.index,
                offset = request.offset,
                postId = request.postId,
                boardId = request.boardId,
                title = request.title,
                titleImageUrl = request.titleImageUrl,
                boardName = request.boardName,
                boardUrl = request.boardUrl,
                replyCount = request.replyCount,
                nowMillis = nowMillis,
                forcePersist = request.forcePersist,
                lastPersistedAtMillis = lastPersistedAtMillis
            )?.let { Plan(it.updatedHistory, it.metadata) }
        }
        if (change is HistoryChange.Committed) {
            scrollPersistGate.withLock {
                lastScrollPersistAtByKey.remove(persistKey)
                lastScrollPersistAtByKey[persistKey] = nowMillis
                while (lastScrollPersistAtByKey.size > MAX_SCROLL_PERSIST_TIMESTAMPS) {
                    lastScrollPersistAtByKey.remove(lastScrollPersistAtByKey.keys.first())
                }
            }
        }
        return change
    }

    private fun Collection<ThreadHistoryEntry>.deletionsOf(): List<DeletedRow> =
        map(::HistoryThreadIdentity).zip(this).filter { (id, _) -> id.key.isNotBlank() }
            .associateBy({ (id, _) -> id.key }, { (id, entry) -> DeletedRow(id.key, id.url, entry.lastVisitedEpochMillis) })
            .values.toList()

    /** The keys of the kept deletions of [id]'s thread: its own key, and every key kept with its thread URL. */
    private fun deletionKeysOf(id: HistoryThreadIdentity): Set<String> = buildSet {
        if (id.key in deletedHistoryAtByKey) add(id.key)
        id.url?.let { url -> deletedKeysByUrl[url]?.let(::addAll) }
    }

    /** The kept deletions of [id]'s thread (none: never deleted, or deleted before the last clear's trim). */
    private fun deletionsOf(id: HistoryThreadIdentity): List<HistoryTombstone> =
        deletionKeysOf(id).mapNotNull { deletedHistoryAtByKey[it] }

    private fun indexDeletions() {
        deletedKeysByUrl.clear()
        deletedHistoryAtByKey.forEach { (key, tombstone) ->
            tombstone.threadUrl?.let { url -> deletedKeysByUrl.getOrPut(url, ::HashSet).add(key) }
        }
    }

    /** What a trim dropped: the newest deletion time and the highest number among them (0 and 0: nothing). */
    private class Trimmed(val newestAtMillis: Long, val highestSequence: Long)

    private fun trimDeletedHistoryTombstones(tombstones: MutableMap<String, HistoryTombstone>, nowMillis: Long): Trimmed {
        if (tombstones.size <= MAX_DELETED_HISTORY_TOMBSTONES) return Trimmed(0L, 0L)
        // A running import needs every deletion made after it started.
        val oldestImport = activeImports.minOfOrNull { it.sequence }
        // Recent deletions are kept whatever their number: a bulk removal of more rows than the cap
        // (ふたったー風's "delete all") must not let a stale writer still in flight bring part of it back.
        // Only tombstones older than the retention can go, oldest first.
        val keepAfterMillis = nowMillis - MIN_DELETED_HISTORY_TOMBSTONE_RETENTION_MILLIS
        val dropped = tombstones.entries
            .filter { (oldestImport == null || it.value.sequence <= oldestImport) && it.value.atMillis < keepAfterMillis }
            .sortedWith(compareBy({ it.value.atMillis }, { it.value.sequence }))
            .take(tombstones.size - MAX_DELETED_HISTORY_TOMBSTONES)
            .map { it.key to it.value }
        dropped.forEach { (key, _) -> tombstones.remove(key) }
        return Trimmed(dropped.maxOfOrNull { it.second.atMillis } ?: 0L, dropped.maxOfOrNull { it.second.sequence } ?: 0L)
    }

    /**
     * Marks the start of an archive import. Call before reading the archive: deletions and clears made after this point
     * win over the imported entries. Ended only by [endHistoryImport], so the owner's own retry keeps it.
     */
    suspend fun beginHistoryImport(): HistoryImportTicket {
        val ticket = changes.run(WorkQueue.CallerCancel.FreeAtOnce) {
            loadDeletions()?.let { throw AppStateHistoryUnavailableException(it) }
            HistoryImportTicket(deletionSequence).also { activeImports += it }
        }
        return ticket.getOrThrow()
    }

    /** Releases [ticket]; call once the import ended, whatever its outcome. */
    suspend fun endHistoryImport(ticket: HistoryImportTicket) {
        // Refused (full): the ticket only keeps deletions longer, the safe side.
        val _ = changes.run(WorkQueue.CallerCancel.FreeAtOnce) { activeImports -= ticket }
    }

    /**
     * Merges imported entries into the latest history in one change, tried twice when the write is refused (the owner's
     * own retry: the ticket keeps the deletions made since it began). An imported entry restores a deletion made before
     * [ticket] (the person chose to import it), but not one made while the archive was being read. A clear during the
     * import drops the whole import. Other changes made in the meantime (reading positions, new entries) are kept.
     * Throws when the history could not be read or the write was refused twice: nothing was merged, and no one told.
     */
    suspend fun mergeImportedHistory(
        imported: Collection<ThreadHistoryEntry>,
        ticket: HistoryImportTicket
    ): HistoryArchiveImportMergeResult {
        var lastFailure: Throwable? = null
        repeat(IMPORT_WRITE_ATTEMPTS) {
            var merge = resolveHistoryArchiveImportMergeEntries(emptyList(), emptyList())
            var acceptedCount = 0
            val change = change(needsDeletions = true) { current ->
                val accepted = if (lastClearSequence > ticket.sequence) {
                    emptyList()
                } else {
                    imported.filter { entry -> deletionsOf(HistoryThreadIdentity(entry)).all { it.sequence <= ticket.sequence } }
                }
                acceptedCount = accepted.size
                merge = resolveHistoryArchiveImportMergeEntries(current, accepted, historyCoordinator.maxEntries)
                val inHistory = merge.updatedHistory.mapTo(HashSet(), ::historyEntryIdentity)
                Plan(merge.updatedHistory.takeIf { it != current }, Unit, broughtIn = accepted.filter { historyEntryIdentity(it) in inHistory })
            }
            val skipped = imported.size - acceptedCount
            when (change) {
                is HistoryChange.Committed -> return merge.copy(skippedCount = merge.skippedCount + skipped)
                is HistoryChange.Unchanged -> return merge.copy(skippedCount = merge.skippedCount + skipped)
                is HistoryChange.Unavailable -> throw AppStateHistoryUnavailableException(change.reason)
                is HistoryChange.Refused -> lastFailure = change.reason
            }
        }
        throw checkNotNull(lastFailure)
    }

    private companion object {
        const val MAX_DELETED_HISTORY_TOMBSTONES = 1_024
        // Deletions younger than this are never trimmed (the cap applies to older ones only). History holds at
        // most a few tens of thousands of rows, so this bounds the map by what was deleted in the last minutes.
        const val MIN_DELETED_HISTORY_TOMBSTONE_RETENTION_MILLIS = 10 * 60 * 1_000L
        const val MAX_SCROLL_PERSIST_TIMESTAMPS = 256
        const val MAX_AWAITED_REOPENS = 256

        /** Changes waiting at once; more are refused at once (a change is a few small objects and a lambda). */
        const val MAX_WAITING_CHANGES = 512
        const val IMPORT_WRITE_ATTEMPTS = 2
    }
}

internal data class HistoryTombstone(
    val atMillis: Long,
    val sequence: Long,
    /** The deleted row's last visit (orders the kept tombstones that share [atMillis]). */
    val entryLastVisitedEpochMillis: Long,
    /** The deleted row's thread URL ([historyThreadUrl]); null for an unknown board or a record kept before it was. */
    val threadUrl: String?,
)

/** A thread as the deletions match it: the old key, and the thread URL when the board is a known site board. */
internal class HistoryThreadIdentity(entry: ThreadHistoryEntry) {
    val key: String = historyEntryIdentity(entry)
    val url: String? = entry.historyThreadUrl()
}

/** A deleted row as its deletion is kept. */
internal class DeletedRow(val key: String, val threadUrl: String?, val lastVisit: Long)

class HistoryImportTicket internal constructor(internal val sequence: Long)

/** The one kind of [HistoryOpenRequest]: made only here, so no caller can make or change one. */
private class AskedHistoryOpen(
    /** The thread it was asked for; null for a reopen (rows known only later). */
    val key: String?,
    /** The deletion counter when it was asked: a deletion or a clear numbered after it wins. */
    val at: Long,
) : HistoryOpenRequest {
    /**
     * For a reopen, the row it first saved: it opens only that one after. Set only inside the history's queue (the
     * check there decides); the quick check before queueing reads it too, hence volatile.
     */
    @Volatile private var bound: String? = null

    fun mayOpen(target: String): Boolean = (key ?: bound)?.let { it == target } ?: true

    fun bind(target: String) {
        if (key == null && bound == null) bound = target
    }
}

private fun HistoryOpenRequest.asked(): AskedHistoryOpen = when (this) {
    is AskedHistoryOpen -> this
}

/** An open kept for としあき(仮)'s store: its thread URL and the mark it was kept under. */
data class OtherModeOpen(val threadUrl: String, internal val mark: Long)
