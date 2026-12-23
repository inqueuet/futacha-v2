package com.valoser.futacha.shared.repo

import com.valoser.futacha.shared.util.inTurn
import com.valoser.futacha.shared.util.presence
import com.valoser.futacha.shared.util.FilePresence
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.aimoge.AimogeApiException
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

internal const val SITE_REFRESH_PAUSE_PATH = "private/site_refresh_pause.json"
private const val SITE_REFRESH_PAUSE_MAX_BYTES = 64L * 1024L
const val SITE_PAUSE_429_MILLIS = 15 * 60_000L
const val SITE_PAUSE_5XX_MILLIS = 5 * 60_000L
const val SITE_PAUSE_MAX_MILLIS = 60 * 60_000L
const val SITE_BOARD_PAUSE_MILLIS = 24 * 60 * 60_000L

internal const val SITE_READS_PAUSED_MESSAGE = "あいもげから待つように言われているため、今は確認しません"

/** The pause of one board that answered it is gone (24 h). */
interface SiteBoardPause {
    fun holds(boardUrl: String): Boolean
    fun gone(boardUrl: String)

    /** A repository of its own (a test's) keeps none. */
    object None : SiteBoardPause {
        override fun holds(boardUrl: String) = false
        override fun gone(boardUrl: String) = Unit
    }
}

/** The mark of a background run's reads: the あいもげ repository sends none of them while the site or the board waits. */
object BackgroundSiteReads : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    object Key : kotlin.coroutines.CoroutineContext.Key<BackgroundSiteReads>
}

/**
 * Runs one background run's [block]: the pause kept from earlier processes is known before its first read, and what the
 * run met is kept for the next process however the run ends. Only the history check did both, so the other checks took
 * "not loaded yet" for "no pause" and asked a site that had said to wait.
 */
suspend fun <T> withBackgroundSiteReads(fs: FileSystem?, block: suspend () -> T): T {
    SiteRefreshPause.load(fs)
    return try {
        kotlinx.coroutines.withContext(BackgroundSiteReads) { block() }
    } finally {
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            // Not kept: the next process may ask once too early. The run's own end (its answer, its failure) stands.
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { SiteRefreshPause.persist(fs) }
                .onFailure { com.valoser.futacha.shared.util.Logger.e("SiteRefreshPause", "The pause was not kept", it) }
        }
    }
}

/** What the あいもげ background requests do after an error answer. */
enum class SiteErrorAction {
    /** 429 / 5xx: stop the rest of this run and pause the site. */
    PAUSE_SITE,
    /** 404 of a board request: the board is gone or renamed; its threads are not made fallen, the board pauses 24 h. */
    PAUSE_BOARD,
    /** 400 (our own mistake) and 422 TOKEN_NOT_FOUND: log, stop the rest of the board / run, never send again now. */
    STOP_BOARD,
    STOP_RUN,
    /** A connection failure or anything else: answer nothing for this batch. */
    UNKNOWN
}

fun siteErrorActionOf(error: Throwable): SiteErrorAction {
    val status = (error as? NetworkException)?.statusCode ?: return SiteErrorAction.UNKNOWN
    return when {
        status == 429 || status in 500..599 -> SiteErrorAction.PAUSE_SITE
        status == 404 -> SiteErrorAction.PAUSE_BOARD
        status == 400 -> SiteErrorAction.STOP_BOARD
        status == 422 || status == 401 -> SiteErrorAction.STOP_RUN
        else -> SiteErrorAction.UNKNOWN
    }
}

/**
 * The length of the next site pause: 15 min after 429, 5 min after 5xx, doubled when the first request after a pause
 * got the same again (up to 1 h), and never shorter than a `Retry-After` the server sent.
 */
fun nextSitePauseMillis(status: Int, previousLengthMillis: Long?, retryAfterSeconds: Long?): Long {
    val base = if (status == 429) SITE_PAUSE_429_MILLIS else SITE_PAUSE_5XX_MILLIS
    val length = if (previousLengthMillis != null && previousLengthMillis > 0) {
        (previousLengthMillis * 2).coerceAtMost(SITE_PAUSE_MAX_MILLIS)
    } else base
    val retryAfter = retryAfterSeconds?.takeIf { it > 0 }?.let { it * 1000 } ?: 0L
    return maxOf(length, retryAfter)
}

@Serializable
internal data class PersistedSitePause(
    val untilMillis: Long = 0L,
    /** The length of the last pause; kept after it ends so the next 429 right after doubles it. */
    val lengthMillis: Long = 0L,
    /** Board address → paused until. */
    val boards: Map<String, Long> = emptyMap()
)

/**
 * The pause of あいもげ requests after 429 / 5xx (and the 24 h pause of a board answering 404), kept in
 * [SITE_REFRESH_PAUSE_PATH] across runs. One per process: the foreground repository records into it too, and its
 * automatic reads send nothing while it lasts.
 */
object SiteRefreshPause : SiteBoardPause {
    private val json = Json { ignoreUnknownKeys = true }
    // One read-change-write of the store at a time, on a queue: no lock is held over the disk (LockIoArchitectureTest).
    private val mutex = com.valoser.futacha.shared.util.WorkQueue("site-refresh-pause", maxRequests = 64)
    // Records come from the foreground and the background at once; every change is one compare-and-set.
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private val stateRef = kotlin.concurrent.atomics.AtomicReference(PersistedSitePause())
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private val state: PersistedSitePause get() = stateRef.load()

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private inline fun update(change: (PersistedSitePause) -> PersistedSitePause) {
        while (true) {
            val old = stateRef.load()
            if (stateRef.compareAndSet(old, change(old))) return
        }
    }

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    private fun set(value: PersistedSitePause) = stateRef.store(value)
    @Volatile private var loadedFrom: FileSystem? = null
    @Volatile internal var nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    fun sitePausedNow(): Boolean = state.siteHolds(nowMillis())

    override fun holds(boardUrl: String): Boolean = boardPausedNow(boardUrl)

    override fun gone(boardUrl: String) = recordBoardGone(boardUrl)

    fun boardPausedNow(boardUrl: String): Boolean = holds(state.boards[boardUrl] ?: 0L, nowMillis(), SITE_BOARD_PAUSE_MILLIS)

    /**
     * Whether a pause until [until] is on at [now]. One that has longer to go than any such pause is made for was noted
     * while the clock was ahead: it is over (it lasted until that wrong date, for weeks, also across restarts).
     */
    private fun holds(until: Long, now: Long, longest: Long): Boolean = until > now && until - now <= longest

    private fun PersistedSitePause.siteHolds(now: Long): Boolean = holds(untilMillis, now, maxOf(lengthMillis, SITE_PAUSE_MAX_MILLIS))

    internal fun snapshot(): PersistedSitePause = state

    /** Tests only. */
    internal fun reset() {
        set(PersistedSitePause())
        loadedFrom = null
        nowMillis = { Clock.System.now().toEpochMilliseconds() }
    }

    suspend fun load(fs: FileSystem?) {
        fs ?: return
        val _ = mutex.inTurn { readOnce(fs) }
    }

    /**
     * Takes in what the file keeps, once for each file system. False when the file could not be read: nothing is marked,
     * so the next load reads it again, and nothing is written over it ([persist]). Marked before the read, a read that
     * failed for a moment dropped the pause the site had asked for, in this process and then in the file.
     */
    private suspend fun readOnce(fs: FileSystem): Boolean {
        if (loadedFrom === fs) return true
        when (fs.presence(SITE_REFRESH_PAUSE_PATH)) {
            FilePresence.Exists -> Unit
            FilePresence.Missing -> { loadedFrom = fs; return true }
            is FilePresence.Unknown -> return false
        }
        val text = fs.readStringWithin(SITE_REFRESH_PAUSE_PATH, SITE_REFRESH_PAUSE_MAX_BYTES).getOrElse { failure ->
            // Larger than any this app writes: it holds something else, for good.
            if (failure is com.valoser.futacha.shared.util.ReadLimitExceededException) "" else return false
        }
        loadedFrom = fs
        // A file that holds something else keeps no pause.
        val read = runCatching { json.decodeFromString(PersistedSitePause.serializer(), text) }.getOrNull() ?: return true
        // The later of what this process saw and what the file says.
        update { state ->
            PersistedSitePause(
                untilMillis = maxOf(state.untilMillis, read.untilMillis),
                lengthMillis = maxOf(state.lengthMillis, read.lengthMillis),
                boards = (read.boards.keys + state.boards.keys).associateWith { maxOf(read.boards[it] ?: 0L, state.boards[it] ?: 0L) }
            )
        }
        return true
    }

    /** Records a 429 / 5xx answer (foreground or background). */
    fun recordSiteError(status: Int, retryAfterSeconds: Long?) {
        val now = nowMillis()
        update { current ->
            // Doubled only when the pause just ended (the first request after it got the same again). An error while the
            // pause is still on (a person's own read goes out during it, several answers of one run) is not a new
            // round: it doubled every time, up to the hour, for errors the pause had already counted.
            val pauseOn = current.siteHolds(now)
            val previous = current.lengthMillis.takeIf {
                !pauseOn && it > 0 && current.untilMillis > 0 && now - current.untilMillis < current.lengthMillis
            }
            val length = nextSitePauseMillis(status, previous, retryAfterSeconds)
            current.copy(
                untilMillis = if (pauseOn) maxOf(current.untilMillis, now + length) else now + length,
                lengthMillis = if (pauseOn) maxOf(current.lengthMillis, length) else length,
            )
        }
    }

    fun recordError(error: Throwable) {
        val status = (error as? NetworkException)?.statusCode ?: return
        if (status == 429 || status in 500..599) {
            recordSiteError(status, (error.cause as? AimogeApiException)?.retryAfterSeconds)
        }
    }

    fun recordBoardGone(boardUrl: String) {
        val until = nowMillis() + SITE_BOARD_PAUSE_MILLIS
        update { it.copy(boards = it.boards + (boardUrl to until)) }
    }

    /** A success after the pause ended brings the length back. */
    fun recordSuccess() {
        val now = nowMillis()
        update { current -> if (current.lengthMillis != 0L && !current.siteHolds(now)) current.copy(lengthMillis = 0L) else current }
    }

    suspend fun persist(fs: FileSystem?) {
        fs ?: return
        // A failed save is logged inside and tried again at the next persist.
        val _ = mutex.inTurn {
        // What the file keeps is not known: a longer pause may be in it. Tried again at the next persist.
        if (!readOnce(fs)) return@inTurn
        val now = nowMillis()
        update { it.copy(boards = it.boards.filterValues { until -> holds(until, now, SITE_BOARD_PAUSE_MILLIS) }) }
        val trimmed = state
        runSuspendCatchingPreservingCancellation {
            fs.createDirectory(SITE_REFRESH_PAUSE_PATH.substringBeforeLast('/')).getOrThrow()
            fs.writeString(SITE_REFRESH_PAUSE_PATH, json.encodeToString(PersistedSitePause.serializer(), trimmed)).getOrThrow()
        }.onFailure { Logger.w("SiteRefreshPause", "Could not save the site pause: ${it.message}") }
        }
    }
}
