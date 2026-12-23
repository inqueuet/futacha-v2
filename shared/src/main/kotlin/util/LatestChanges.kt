package com.valoser.futacha.shared.util

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The moment a change of one piece of data is made final. [ifLatest] runs its block only while the change is still the
 * newest one started for its data, and one block at a time for all of them, so a check and its commit cannot be split
 * by another commit.
 */
interface ChangeCommit {
    /** [block]'s answer, or null when a newer change of the same data was started (nothing is done then). */
    suspend fun <T> ifLatest(block: suspend () -> T): T?

}

/**
 * One change a person asked for, numbered when they asked ([LatestChanges.ask]): as the picker opened or the button
 * was pressed, not when the file was read or the save began. Only [LatestChanges.ask] makes one (or gives one back from
 * saved state, [LatestChanges.decode]). It is its holder's only, and starts its change once.
 */
class ChangeRequest<K : Any> internal constructor(
    val key: K,
    internal val number: Long,
    internal val holder: LatestChanges<K>,
) {
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True the first time only. */
    internal fun markStarted(): Boolean = started.compareAndSet(false, true)
}

/**
 * The saves, changes and clears of pieces of data, each piece by its [K], newest asked for first.
 *
 * - A change is asked for ([ask]) when the person acts: the picker opens, 「選択なし」 or リセット is pressed. Asking
 *   makes every earlier request of the same piece stale and cancels the change of it still under way. The read, the
 *   check, the write and the commit that follow all carry that one request.
 * - [start] runs a change only while its request is the newest asked for (a picture read after 「選択なし」 was
 *   pressed starts nothing), and the change commits through its [ChangeCommit] only while it still is.
 * - Keep one for as long as the data lives (a top-level value for app-wide data), not one per screen: a screen that is
 *   closed and opened again, or a mode that changes, then still finds the earlier requests stale.
 *
 * So an earlier, slower change (a picture still being read or decoded, a save still writing) never finishes after a
 * later one and puts back what the person replaced or took away; what it wrote and did not commit is its own to remove.
 * Asked for and started on the main thread; the commits run one at a time.
 */
class LatestChanges<K : Any> {
    /** This holder's own mark: a number saved by another holder (one of an ended process) is never taken for its own. */
    private val issuer = java.util.UUID.randomUUID().toString()
    private val asked = ConcurrentHashMap<K, Long>()
    private val running = ConcurrentHashMap<K, Job>()
    private val numbers = java.util.concurrent.atomic.AtomicLong()
    private val commits = Mutex()

    /** A new change of [key], asked for now: every earlier request of [key] is stale and its change under way stops. */
    fun ask(key: K): ChangeRequest<K> {
        val request = ChangeRequest(key, numbers.incrementAndGet(), this)
        asked[key] = request.number
        running.remove(key)?.cancel()
        return request
    }

    /** [request] as text to keep in saved state (a picker's purpose), for [decode]. */
    fun encode(request: ChangeRequest<K>): String {
        require(request.holder === this) { "a request of another holder" }
        return "$issuer:${request.number}"
    }

    /**
     * The request [text] ([encode]) was, for [key]: null when another holder made it (the process ended since: its
     * numbers start over, so a saved one could match a new request), or when it is not one.
     */
    fun decode(key: K, text: String?): ChangeRequest<K>? {
        val separator = text?.lastIndexOf(':')?.takeIf { it > 0 } ?: return null
        if (text.substring(0, separator) != issuer) return null
        return text.substring(separator + 1).toLongOrNull()?.let { ChangeRequest(key, it, this) }
    }

    /** Whether [request] is this holder's and still the newest change asked for its piece. */
    fun isLatest(request: ChangeRequest<K>): Boolean = request.holder === this && asked[request.key] == request.number

    /**
     * Runs [change] on [scope] for [request], or does nothing (null) when a newer change was asked for, the request is
     * another holder's, or it was started already. [change] commits through the [ChangeCommit] it is given.
     */
    fun start(scope: CoroutineScope, request: ChangeRequest<K>, change: suspend (ChangeCommit) -> Unit): Job? {
        if (!isLatest(request) || !request.markStarted()) return null
        running[request.key]?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            change(object : ChangeCommit {
                override suspend fun <T> ifLatest(block: suspend () -> T): T? =
                    commits.withLock { if (isLatest(request)) block() else null }
            })
        }
        running[request.key] = job
        job.start()
        return job
    }
}

/**
 * The reads of picked files, newest first: a pick made while an earlier file is still being read cancels that read,
 * and only the newest read's result (or error) is handed on, so a slow earlier file never replaces a later one.
 * Started and checked on the main thread. Every picker hands its result on through one (PickerReadArchitectureTest);
 * opening the picker again calls [cancel], so the read of an earlier pick never lands after the newer pick.
 *
 * What each covers: this keeps the newest read among the picks of one picker only. Whether that picture may still
 * change the data (no 「選択なし」, リセット or other change asked for since the picker opened) is the [LatestChanges]
 * request taken as the picker opened, which the receiver hands to [LatestChanges.start].
 */
class LatestPickedRead(private val scope: CoroutineScope) {
    @Volatile private var latest: Job? = null

    /** The newest read is still under way (one that was cancelled, or stopped for a newer one, is not). */
    val isReading: Boolean get() = latest?.isActive == true

    fun start(read: suspend (isLatest: () -> Boolean) -> Unit): Job {
        latest?.cancel()
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) { read { latest === job } }
        latest = job
        job.start()
        return job
    }

    /** No read is the newest any more (a new pick opens): the one under way stops and hands nothing on. */
    fun cancel() {
        latest?.cancel()
        latest = null
    }
}
