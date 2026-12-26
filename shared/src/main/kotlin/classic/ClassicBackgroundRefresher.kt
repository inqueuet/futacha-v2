package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.withSilenceLimitOrNull
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.cleanUpBestEffort
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.hasEpochIntervalElapsed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

const val CLASSIC_EXISTENCE_PROBE_TIMEOUT_MILLIS = 5_000L
const val CLASSIC_EXISTENCE_BUDGET_MILLIS = 30_000L
/** The foreground compatibility catalog's default; shared refreshes use the repository's effective layout. */
internal const val CLASSIC_DEFAULT_CATALOG_THREAD_COUNT = 300
/** Key of the last tab whose existence was probed; the next run continues after it. */
const val CLASSIC_BACKGROUND_EXISTENCE_CURSOR_KEY = "compat.background.existence_cursor"
/**
 * Key of the last board whose catalog the update phase started; the next run continues after it,
 * so boards at the end of the list are not starved when a run's time runs out (empty = none).
 */
const val CLASSIC_BACKGROUND_UPDATE_BOARD_CURSOR_KEY = "compat.background.update_board_cursor"
/** Existence probes in flight at once; the budget and the per-probe timeout are unchanged. */
internal const val CLASSIC_EXISTENCE_PROBE_PARALLELISM = 3

data class ClassicBackgroundRefreshResult(
    /** How each check ended: no default, so no result can leave out that one was cut short. */
    val ends: Map<PatrolCheck, PatrolEnd>,
    val updatedTabs: Int = 0,
    val deadTabs: Int = 0,
    val skippedTabs: Int = 0,
    val failures: Int = 0,
    val newWatchMatches: List<ClassicWatchMatch> = emptyList(),
    /**
     * Steps left for a later run because the time budget ran out (a board not visited, the probes cut short). Not
     * failures (re-audit M16: they were counted as failures, and the manual refresh said "失敗 N件").
     */
    val unfinished: Int = 0
)

/**
 * Added to a told result when the time ran out before every step was done. Those steps are not failures, but every screen
 * other than the iOS manual refresh then told "失敗0件" (and "巡回完了") as if all had been checked (re-audit L81). The
 * cursors make the next run continue there.
 */
val ClassicBackgroundRefreshResult.unfinishedNotice: String
    get() = if (unfinished > 0) "。時間内に確認しきれなかった分は次回確認します" else ""

/**
 * The [refreshCompatTabsInBackground] budget for a caller that cuts the run off at [timeoutMillis] (audit M23). Without a
 * budget the watch phase, which runs first, had no deadline: with many watched boards it used up the outer timeout and the
 * tabs' reply counts were never updated, nor the check times stored. A tenth of the time (30 s at most) is kept for the
 * work after the call.
 */
fun classicRefreshBudgetWithin(timeoutMillis: Long): Long =
    (timeoutMillis - minOf(30_000L, timeoutMillis / 10)).coerceAtLeast(1L)

/**
 * Refreshes compatibility tabs without requiring the compatibility UI to be alive.
 * The worker deliberately does not mark a tab as read: checkedReplyCount remains
 * unchanged so the next foreground visit still shows the unread count.
 */
suspend fun refreshCompatTabsInBackground(
    store: ClassicStore,
    repository: BoardRepository,
    nowEpochMillis: Long = Clock.System.now().toEpochMilliseconds(),
    /** Existence probes per run. Reply counts are applied to every live tab of each fetched catalog. */
    maxTabs: Int = 20,
    checkUpdates: Boolean = true,
    checkExistence: Boolean = true,
    existenceStaleMillis: Long = CLASSIC_THREAD_EXISTENCE_STALE_MILLIS,
    checkWatchWords: Boolean = false,
    /**
     * Platform hosts use this to reject writes after an experience-profile
     * switch.  The default preserves the existing Android call semantics.
     */
    commitGate: suspend (suspend () -> Unit) -> Boolean = { commit -> commit(); true },
    /**
     * Total time for all phases. Background hosts pass part of their run so the
     * history refresh after this call still gets time. Work done before the
     * deadline is kept and reported.
     */
    budgetMillis: Long? = null,
    existenceProbeTimeoutMillis: Long = CLASSIC_EXISTENCE_PROBE_TIMEOUT_MILLIS,
    existenceBudgetMillis: Long = CLASSIC_EXISTENCE_BUDGET_MILLIS,
    /**
     * Cap of the update phase (within [budgetMillis]); null = none. A short
     * background run passes one so the existence and watch phases after it
     * still get time instead of every catalog using up the whole run.
     */
    updateBudgetMillis: Long? = null,
    /** Cap of the watched-thread liveness probes (within [budgetMillis]). */
    watchCheckBudgetMillis: Long = CLASSIC_EXISTENCE_BUDGET_MILLIS,
    /**
     * Called right after newly matched watch threads are recorded, before any
     * later phase runs, with them and those an earlier patrol could not tell. Its answer
     * is whether they are told (or not wanted); false or a failure leaves them for the
     * next patrol. A host that notifies only from the returned result loses the
     * notification when its timeout cancels the remaining phases. Runs non-cancellably. Not called while the
     * person's notice switch ([CLASSIC_WATCH_NOTIFY_KEY]) is off: this function reads it, so no host has to.
     */
    onWatchMatchesRecorded: (suspend (List<ClassicWatchMatch>) -> Boolean)? = null
): ClassicBackgroundRefreshResult {
    val run = ClassicBackgroundRefreshRun(
        store = store, repository = repository, nowEpochMillis = nowEpochMillis, maxTabs = maxTabs,
        existenceStaleMillis = existenceStaleMillis, commitGate = commitGate, budgetMillis = budgetMillis,
        existenceProbeTimeoutMillis = existenceProbeTimeoutMillis, existenceBudgetMillis = existenceBudgetMillis,
        updateBudgetMillis = updateBudgetMillis, watchCheckBudgetMillis = watchCheckBudgetMillis,
        onWatchMatchesRecorded = onWatchMatchesRecorded,
    )
    // Every live tab: one catalog per board already lists them all, so limiting
    // the update phase to the oldest tabs only hid the counts of newer ones.
    val tabs = store.tabs.first().filterNot(ClassicTab::isDead)
    val boards = store.boards.first()
    // Shared patrols use the same AppState layout as the modern catalog (L98), independently of the active mode.
    val catalogSettings = classicCatalogFetchSettingsFromPreferences(store.preferences.first())
        ?: repository.getCatalogFetchSettings()
    val ends = mapOf(
        PatrolCheck.WATCH to run.endOf(checkWatchWords) { watchPhase(boards, catalogSettings) },
        PatrolCheck.UPDATE to run.endOf(checkUpdates) { updatePhase(tabs, boards, catalogSettings) },
        PatrolCheck.EXISTENCE to run.endOf(checkExistence) { existencePhase(tabs) },
    )
    return with(run) { ClassicBackgroundRefreshResult(ends, updated, dead, skipped, failures, newWatchMatches, unfinished) }
}

/**
 * One run of [refreshCompatTabsInBackground]: its counters, its budget, and each phase in a function of its own. A
 * coroutine's body grows with each suspension and the variables it keeps, and the one body of all three phases had
 * passed 60,000 code units (ART stops past 65,535; tools/check-dex-method-sizes.py holds every method well below).
 */
private class ClassicBackgroundRefreshRun(
    val store: ClassicStore,
    val repository: BoardRepository,
    val nowEpochMillis: Long,
    val maxTabs: Int,
    val existenceStaleMillis: Long,
    val commitGate: suspend (suspend () -> Unit) -> Boolean,
    val budgetMillis: Long?,
    val existenceProbeTimeoutMillis: Long,
    val existenceBudgetMillis: Long,
    val updateBudgetMillis: Long?,
    val watchCheckBudgetMillis: Long,
    val onWatchMatchesRecorded: (suspend (List<ClassicWatchMatch>) -> Boolean)?,
) {
    var updated = 0
    var dead = 0
    var skipped = 0
    var failures = 0
    var unfinished = 0
    val newWatchMatches = mutableListOf<ClassicWatchMatch>()
    val deadline = budgetMillis?.let { TimeSource.Monotonic.markNow() + it.milliseconds }
    fun remainingMillis(): Long = deadline?.let { (-it.elapsedNow()).inWholeMilliseconds } ?: Long.MAX_VALUE

    /** Runs one check when it is [asked] for and says how it ended, from what it counted meanwhile. */
    suspend fun endOf(asked: Boolean, check: suspend ClassicBackgroundRefreshRun.() -> Unit): PatrolEnd {
        if (!asked) return PatrolEnd.NOT_ASKED
        val failuresBefore = failures
        val unfinishedBefore = unfinished
        check()
        return when {
            failures > failuresBefore -> PatrolEnd.FAILED
            unfinished > unfinishedBefore -> PatrolEnd.CUT_SHORT
            else -> PatrolEnd.DONE
        }
    }

    /**
     * The person's notice switch as it is stored now, null when it cannot be read. Read again at each record and right
     * before each notice: one turned off during a run (minutes long) was told by the reading from its start.
     */
    suspend fun noticesWanted(): Boolean? = runSuspendCatchingPreservingCancellation { store.loadPreference(CLASSIC_WATCH_NOTIFY_KEY) != "OFF" }.getOrNull()

    /** An unread switch is not "off": what is owed stays owed. */
    suspend fun noticesOfThisRun(): PatrolNotices = when {
        onWatchMatchesRecorded == null -> PatrolNotices.NOT_THIS_RUN
        noticesWanted() == false -> PatrolNotices.SWITCHED_OFF
        else -> PatrolNotices.TELLS
    }

    /** Runs [block] within the remaining budget; null when it ran out. */
    suspend fun <T> withinBudget(limitMillis: Long = Long.MAX_VALUE, block: suspend () -> T): T? {
        val allowed = minOf(limitMillis, remainingMillis())
        if (allowed <= 0L) return null
        return if (allowed == Long.MAX_VALUE) block() else withTimeoutOrNull(allowed) { block() }
    }
    suspend fun loadCursor(key: String): String? = try {
        store.loadPreference(key)?.takeIf(String::isNotBlank)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }

    /** Tells the matches still owing a notice, and records those told; to the end, also for a cancelled run. */
    suspend fun tellWatchMatches(
        watcher: ClassicWatcherRepository,
        matches: List<ClassicWatchMatch>,
        tell: suspend (List<ClassicWatchMatch>) -> Boolean,
    ) = withContext(NonCancellable) {
        val owing = watcher.owingNotice(matches.mapTo(HashSet()) { it.history.canonicalUrl })
        val untold = matches.filter { it.history.canonicalUrl in owing }.distinctBy { it.history.canonicalUrl }
        // Turned off: what was found is never told later. Not readable: it stays owed for the next patrol.
        val wanted = noticesWanted()
        val told = untold.isNotEmpty() && if (wanted != true) wanted == false else runCatching { tell(untold) }
            .onFailure { com.valoser.futacha.shared.util.Logger.w("ClassicBackgroundRefresh", "${untold.size} matches were not told: ${it::class.simpleName}") }
            .getOrDefault(false)
        if (told) {
            val _ = commitGate { watcher.noticeGiven(owing) }
        }
    }

    suspend fun watchPhase(boards: List<ClassicBoard>, catalogSettings: CatalogFetchSettings) {
        suspend fun fetchCatalog(boardUrl: String, mode: CatalogMode) =
            repository.getCatalogWithSettings(boardUrl, mode, catalogSettings)
        val watchPreferences = store.preferences.first()
        val watcher = ClassicWatcherRepository(store)
        val failuresBeforeWatch = failures
        val unfinishedBeforeWatch = unfinished
        val previousWatchCursor = loadCursor("compat.background.watch_board_cursor")
        var watchCursor = previousWatchCursor
        var watchCompleted = false
        val watchStarted = TimeSource.Monotonic.markNow()
        val watchDeadline = budgetMillis?.let { watchStarted + (it / 3).milliseconds }
        // The crawl gets two thirds of the watch phase; the rest is kept for the liveness probes of the watched threads
        // (re-audit M16: the crawl could use it all, and threads that fell stayed "active").
        val crawlDeadline = budgetMillis?.let { watchStarted + (it / 3 * 2 / 3).milliseconds }
        fun watchRemainingMillis(): Long = minOf(remainingMillis(), watchDeadline?.let { (-it.elapsedNow()).inWholeMilliseconds } ?: Long.MAX_VALUE)
        fun crawlRemainingMillis(): Long = minOf(watchRemainingMillis(), crawlDeadline?.let { (-it.elapsedNow()).inWholeMilliseconds } ?: Long.MAX_VALUE)
        try {
        if (watchRulesToShow(watchPreferences).any { it.enabled }) {
            val existingHistory = store.history.first()
            classicRotatedBackgroundBoards(boards, previousWatchCursor).forEach boardLoop@{ board ->
                val watchWords = classicWatchWordsForBoard(watchPreferences, board.key)
                if (watchWords.isEmpty()) return@boardLoop
                if (crawlRemainingMillis() <= 0L) {
                    unfinished++
                    return@boardLoop
                }
                watchCursor = board.key
                listOf(CatalogMode.New, CatalogMode.Old).forEach sourceLoop@{ mode ->
                    try {
                        val catalog = withinBudget(crawlRemainingMillis().coerceAtLeast(0)) { fetchCatalog(board.originalUrl, mode) }
                            ?: run { unfinished++; return@sourceLoop }
                        val matches = collectCompatWatchMatches(
                            board = board,
                            items = catalog,
                            watchWords = watchWords,
                            existingHistory = existingHistory + newWatchMatches.map(ClassicWatchMatch::history),
                            nowEpochMillis = nowEpochMillis
                        )
                        // One preference write per catalog instead of one per match.
                        var newUrls = emptySet<String>()
                        if (commitGate { newUrls = watcher.recordAll(matches, noticesOfThisRun()) }) {
                            val recorded = matches.filter { it.history.canonicalUrl in newUrls }
                                .distinctBy { it.history.canonicalUrl }
                            newWatchMatches += recorded
                            if (onWatchMatchesRecorded != null && matches.isNotEmpty()) {
                                tellWatchMatches(watcher, matches, onWatchMatchesRecorded)
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        failures++
                    }
                }
            }
        }
        val completed = try {
            checkWatchResultsAlive(
                watcher = watcher,
                nowEpochMillis = nowEpochMillis,
                limits = WatchLivenessLimits(
                    maxProbes = 100,
                    budgetMillis = minOf(watchCheckBudgetMillis, watchRemainingMillis().coerceAtLeast(0), remainingMillis()),
                    probeTimeoutMillis = existenceProbeTimeoutMillis,
                    shown = WATCHED_THREADS_SHOWN,
                ),
                probe = { repository.probeThread(it.history.originalUrl) },
                commitGate = commitGate,
                onFailure = { failures++ },
            )
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
            if (failure is CancellationException) throw failure
            failures++; watchPhaseStopped(failure)
        }
        if (!completed) unfinished++
        watchCompleted = completed && unfinished == unfinishedBeforeWatch
        } finally {
            // Both behind the profile gate (audit M24: the diagnostics were written after a mode switch), and the cursor only
            // when it moved (every run wrote it again, and each write made the settings flow emit).
            withContext(NonCancellable) {
                if (watchCursor != previousWatchCursor) {
                    val _ = runSuspendCatchingPreservingCancellation { commitGate { store.savePreference("compat.background.watch_board_cursor", watchCursor.orEmpty()) } }
                }
            }
            val diagnostics = WatchRunDiagnostics(
                checkedAt = nowEpochMillis,
                outcome = if (!watchCompleted) "中断" else if (failures > failuresBeforeWatch) "一部失敗" else "完了",
                targets = boards.filter { classicWatchWordsForBoard(watchPreferences, it.key).isNotEmpty() }.map { it.name },
                words = watchRulesToShow(watchPreferences).filter { it.enabled }.map { it.word },
                matchCount = newWatchMatches.size,
                failures = if (failures > failuresBeforeWatch) listOf("取得・生存確認の失敗 ${failures - failuresBeforeWatch}件") else emptyList(),
                matchedTitles = newWatchMatches.map { it.history.title }
            )
            withContext(NonCancellable) {
                runSuspendCatchingPreservingCancellation { commitGate { recordWatchRunDiagnostics(store, WATCH_RUN_CRAWL_KEY, diagnostics) } }
            }
        }
    }

    suspend fun updatePhase(tabs: List<ClassicTab>, boards: List<ClassicBoard>, catalogSettings: CatalogFetchSettings) {
        suspend fun fetchCatalog(boardUrl: String, mode: CatalogMode) =
            repository.getCatalogWithSettings(boardUrl, mode, catalogSettings)
        val updateDeadline = updateBudgetMillis?.let { TimeSource.Monotonic.markNow() + it.milliseconds }
        fun updateRemainingMillis(): Long =
            updateDeadline?.let { (-it.elapsedNow()).inWholeMilliseconds } ?: Long.MAX_VALUE
        // Boards are visited starting after the last one the previous run began, so a run that
        // runs out of time does not leave the same boards at the end of the list unvisited.
        val tabBoardKeys = tabs.mapTo(HashSet(), ClassicTab::boardKey)
        val previousBoardCursor = loadCursor(CLASSIC_BACKGROUND_UPDATE_BOARD_CURSOR_KEY)
        val orderedBoards = classicRotatedBackgroundBoards(boards, previousBoardCursor)
            .filter { it.key in tabBoardKeys }
        var boardCursor = previousBoardCursor
        var startedBoards = 0
        var cutBoards = 0
        try {
            orderedBoards.forEach boardLoop@{ board ->
                val boardTabs = tabs.filter { it.boardKey == board.key }
                if (boardTabs.isEmpty()) return@boardLoop
                // No time left before this board started: it was not visited, so the next run starts here.
                if (minOf(updateRemainingMillis(), remainingMillis()) <= 0L) {
                    unfinished++
                    return@boardLoop
                }
                // A board that was started counts as visited even if it times out or is cancelled,
                // otherwise a slow board would be retried first forever.
                boardCursor = board.key
                startedBoards++
                try {
                    val catalog = withinBudget(updateRemainingMillis()) { fetchCatalog(board.originalUrl, CatalogMode.Catalog) }
                        ?: run { unfinished++; cutBoards++; return@boardLoop }
                    // Canonicalizing every catalog URL is CPU work (thousands of items for a large
                    // catalog); keep it off a caller that runs on the main dispatcher.
                    val (byCanonicalUrl, byThreadId) = withContext(AppDispatchers.parsing) {
                        catalog.mapNotNull { item ->
                            com.valoser.futacha.shared.site.storeCanonicalThreadOf(item.threadUrl)
                                ?.canonicalUrl
                                ?.let { it to item }
                        }.toMap() to catalog.associateBy { it.id }
                    }
                    val replyCountUpdates = ArrayList<ClassicCatalogReplyCountUpdate>()
                    for (tab in boardTabs) {
                        if (remainingMillis() <= 0L) break
                        val item = byCanonicalUrl[tab.canonicalUrl]
                            ?: byThreadId[tab.threadNo]
                            ?: continue
                        if (item.replyCount == tab.replyCount) continue
                        replyCountUpdates += ClassicCatalogReplyCountUpdate(tab.key, tab.canonicalUrl, item.replyCount)
                    }
                    if (replyCountUpdates.isNotEmpty()) {
                        // One write for the board's tabs instead of two per tab.
                        var changedTabs = 0
                        val committed = commitGate {
                            changedTabs = store.applyCatalogReplyCounts(replyCountUpdates)
                        }
                        if (committed) updated += changedTabs
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    failures++
                }
            }
        } finally {
            // A run that read every board needs no cursor (the next one starts from the top, as before); otherwise
            // remember where this run stopped. One whose time ran out inside a board did not read them all: with no
            // cursor the next run spent its time on the same first boards again.
            val next = if (startedBoards >= orderedBoards.size && cutBoards == 0) null else boardCursor
            val save = if (next != null) next != previousBoardCursor else previousBoardCursor != null
            if (save) {
                withContext(NonCancellable) {
                    runSuspendCatchingPreservingCancellation {
                        commitGate { store.savePreference(CLASSIC_BACKGROUND_UPDATE_BOARD_CURSOR_KEY, next.orEmpty()) }
                    }
                }
            }
        }
    }

    suspend fun existencePhase(tabs: List<ClassicTab>) {
        // Bounded like the watcher's probes: slow servers or a captive portal
        // must not use up the run before the history refresh gets its turn.
        // A live probe does not change the tab, so picking the stalest tabs
        // probed the same ones forever; rotate through them with a cursor.
        val stale = tabs.filter { tab ->
            hasEpochIntervalElapsed(
                nowMillis = nowEpochMillis,
                startedAtMillis = tab.contentUpdatedAtEpochMillis,
                intervalMillis = existenceStaleMillis
            )
        }
        val previousCursor = try {
            store.loadPreference(CLASSIC_BACKGROUND_EXISTENCE_CURSOR_KEY)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        var cursor = previousCursor
        var reachedEnd = false
        val completed = try {
            withinBudget(existenceBudgetMillis) {
                // A few probes at a time: a run is limited by time, and the probes are
                // independent network waits. Results are applied in tab order after each
                // group, so the cursor still only moves past tabs that were really handled.
                classicRotatedBackgroundTabs(stale, previousCursor, maxTabs)
                    .chunked(CLASSIC_EXISTENCE_PROBE_PARALLELISM)
                    .forEach { group ->
                        val outcomes = coroutineScope {
                            group.map { tab ->
                                async {
                                    try {
                                        val gone = withSilenceLimitOrNull(existenceProbeTimeoutMillis) {
                                            repository.probeThread(tab.originalUrl) == ThreadPresence.GONE
                                        }
                                        when (gone) {
                                            null -> ClassicExistenceProbeOutcome.UNKNOWN
                                            true -> ClassicExistenceProbeOutcome.GONE
                                            false -> ClassicExistenceProbeOutcome.ALIVE
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Throwable) {
                                        ClassicExistenceProbeOutcome.FAILED
                                    }
                                }
                            }.awaitAll()
                        }
                        group.forEachIndexed { index, tab ->
                            when (outcomes[index]) {
                                // Unknown is not dead.
                                ClassicExistenceProbeOutcome.UNKNOWN,
                                ClassicExistenceProbeOutcome.FAILED -> failures++
                                ClassicExistenceProbeOutcome.ALIVE -> skipped++
                                ClassicExistenceProbeOutcome.GONE -> try {
                                    var changed = false
                                    val committed = commitGate {
                                        changed = when (store.updateTabIfPresent(tab.key) { current ->
                                            // A body fetched while the probe ran proves the thread is alive.
                                            if (current.isDead || current.contentUpdatedAtEpochMillis > tab.contentUpdatedAtEpochMillis) {
                                                null
                                            } else {
                                                current.copy(isDead = true)
                                            }
                                        }) {
                                            TabUpdate.Written -> true
                                            TabUpdate.Unchanged, TabUpdate.Gone -> false
                                        }
                                    }
                                    if (committed && changed) dead++
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Throwable) {
                                    failures++
                                }
                            }
                            cursor = tab.key
                        }
                    }
                reachedEnd = true
                true
            } ?: false
        } finally {
            // A run that reaches every stale tab needs no cursor (foreground refreshes); one that
            // was cut short by the time budget or a cancellation remembers where it stopped even
            // when all tabs were requested, so the next run continues there.
            val next = cursor
            if (next != null && next != previousCursor && (stale.size > maxTabs.coerceAtLeast(1) || !reachedEnd)) {
                withContext(NonCancellable) {
                    runSuspendCatchingPreservingCancellation {
                        commitGate { store.savePreference(CLASSIC_BACKGROUND_EXISTENCE_CURSOR_KEY, next) }
                    }
                }
            }
        }
        if (!completed) unfinished++
    }
}

/**
 * [boards] in their stored order, starting after the board with key [afterKey] and wrapping
 * around. An unknown or missing key starts from the top.
 */
internal fun classicRotatedBackgroundBoards(boards: List<ClassicBoard>, afterKey: String?): List<ClassicBoard> {
    if (boards.isEmpty()) return boards
    val index = afterKey?.let { key -> boards.indexOfFirst { it.key == key } } ?: -1
    val start = if (index < 0) 0 else (index + 1) % boards.size
    return boards.drop(start) + boards.take(start)
}

/**
 * Up to [maxTabs] of [tabs] in stable key order, starting after [afterKey] and
 * wrapping around, so successive runs cover every tab.
 */
internal fun classicRotatedBackgroundTabs(
    tabs: List<ClassicTab>,
    afterKey: String?,
    maxTabs: Int
): List<ClassicTab> {
    val ordered = tabs.sortedBy(ClassicTab::key)
    val start = afterKey?.let { key -> ordered.indexOfFirst { it.key > key } }?.takeIf { it >= 0 } ?: 0
    return (ordered.subList(start, ordered.size) + ordered.subList(0, start)).take(maxTabs.coerceAtLeast(1))
}

private enum class ClassicExistenceProbeOutcome { GONE, ALIVE, UNKNOWN, FAILED }

/** One tab's catalog reply count, applied together with the others of its board. */
data class ClassicCatalogReplyCountUpdate(
    val tabKey: String,
    val canonicalUrl: String,
    val replyCount: Int
)

/**
 * Stores a catalog reply count on the current tab and history entry.
 *
 * Reads the latest stored rows instead of a copy taken before the catalog
 * request, so read counts, favourites and closed tabs changed meanwhile stay as
 * the user left them. Counts only grow: an older catalog cannot roll them back.
 * Returns whether the tab changed.
 */
suspend fun ClassicStore.applyCatalogReplyCount(
    tabKey: String,
    canonicalUrl: String,
    replyCount: Int
): Boolean {
    val tabChanged = updateTabIfPresent(tabKey) { current ->
        if (current.replyCount >= replyCount) null else current.copy(replyCount = replyCount)
    }
    updateHistoryIfPresent(canonicalUrl) { current ->
        if (current.replyCount >= replyCount) null else current.copy(replyCount = replyCount)
    }
    return when (tabChanged) {
        TabUpdate.Written -> true
        TabUpdate.Unchanged, TabUpdate.Gone -> false
    }
}

/** [applyCatalogReplyCount] for a whole catalog's worth of tabs; returns how many tabs changed. */
suspend fun ClassicStore.applyCatalogReplyCountsOneByOne(updates: List<ClassicCatalogReplyCountUpdate>): Int =
    updates.count { applyCatalogReplyCount(it.tabKey, it.canonicalUrl, it.replyCount) }

/** A store that cannot be read or written ends the watch phase only: the later phases and the run's own records go on. */
private fun watchPhaseStopped(failure: Throwable): Boolean {
    Logger.w("ClassicBackgroundRefresher", "The watch phase stopped: ${failure::class.simpleName}")
    return false
}
