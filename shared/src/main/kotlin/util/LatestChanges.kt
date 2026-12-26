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
 * saved state, [LatestChanges.decode], [LatestChanges.takeBack]). It is its holder's only, and starts its change once.
 */
class ChangeRequest<K : Any> internal constructor(
    val key: K,
    internal val number: Long,
    internal val holder: LatestChanges<K>,
    /**
     * Asked for in a process that ended since ([LatestChanges.takeBack]): what the person chose then is taken, but
     * nothing goes out of the app for it on its own (the person may open the screen hours later).
     */
    val fromEndedProcess: Boolean,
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

    /** The pieces the person themselves changed in this process ([ask]); the app's own steps ([askForTheApp]) are not in it. */
    private val askedByPerson = ConcurrentHashMap.newKeySet<K>()

    /** What [takeBack] made of a saved request of an ended process: the same text gives the same request again. */
    private val takenBack = ConcurrentHashMap<String, Long>()
    private val numbers = java.util.concurrent.atomic.AtomicLong()
    private val commits = Mutex()

    /** A new change of [key], asked for now: every earlier request of [key] is stale and its change under way stops. */
    fun ask(key: K): ChangeRequest<K> {
        askedByPerson += key
        return newest(key, fromEndedProcess = false)
    }

    /**
     * As [ask], for a step the app takes on its own as a screen opens (a draft's picture read back, the form emptied for
     * another draft): newer than what came before it, but no choice of the person's, so it does not stand in the way of
     * what they chose behind a picker before the process ended ([takeBack]).
     */
    fun askForTheApp(key: K): ChangeRequest<K> = newest(key, fromEndedProcess = false)

    private fun newest(key: K, fromEndedProcess: Boolean): ChangeRequest<K> {
        val request = ChangeRequest(key, numbers.incrementAndGet(), this, fromEndedProcess)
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
        return text.substring(separator + 1).toLongOrNull()?.let { ChangeRequest(key, it, this, fromEndedProcess = false) }
    }

    /**
     * [request] as text for [takeBack]. [place] says what the change is for in words that mean the same in another
     * process (the draft of a post): only its mark is saved. [afterTheEnd]: whether a later process may take it.
     */
    fun encode(request: ChangeRequest<K>, place: String, afterTheEnd: Boolean): String =
        "${encode(request)}:${placeMark(place)}:${if (afterTheEnd) TAKEN_AFTER_THE_END else TOLD_AFTER_THE_END}"

    /**
     * The request [text] ([encode] with a place) was, for [key], when it was asked for the same [place]:
     * - one of this process, as it was (a newer one may have made it stale);
     * - one of a process that ended behind the picker, as this holder's newest: the person's choice is not lost with the
     *   process. Only when it may be taken after the end, and the person changed nothing of [key] here since ([ask]).
     *
     * Null otherwise: the file came back but is not taken, and the caller tells the person. Another place's request is
     * never taken: after the end the screen opened first gets the file, whichever draft it was chosen for.
     */
    fun takeBack(key: K, text: String?, place: String): ChangeRequest<K>? {
        val parts = text?.split(':')?.takeIf { it.size == SAVED_REQUEST_PARTS } ?: return null
        val (madeBy, number, mark, afterTheEnd) = parts
        if (mark != placeMark(place)) return null
        if (madeBy == issuer) return decode(key, "$madeBy:$number")
        if (madeBy.isEmpty() || number.toLongOrNull() == null || afterTheEnd != TAKEN_AFTER_THE_END) return null
        takenBack[text]?.let { return ChangeRequest(key, it, this, fromEndedProcess = true) }
        if (!askedByPerson.add(key)) return null
        return newest(key, fromEndedProcess = true).also { takenBack[text] = it.number }
    }

    private fun placeMark(place: String): String = fnv1a64OfUtf16Units(place).hex16()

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

private const val SAVED_REQUEST_PARTS = 4
private const val TAKEN_AFTER_THE_END = "take"
private const val TOLD_AFTER_THE_END = "tell"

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
