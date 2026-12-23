package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.repo.aimoge.withAimogeAutomaticFetch
import com.valoser.futacha.shared.classic.CLASSIC_BACKGROUND_EXISTENCE_TIME_PREFERENCE
import com.valoser.futacha.shared.classic.CLASSIC_BACKGROUND_UPDATE_TIME_PREFERENCE
import com.valoser.futacha.shared.classic.CLASSIC_BACKGROUND_WATCH_TIME_PREFERENCE
import com.valoser.futacha.shared.classic.PatrolCheck
import com.valoser.futacha.shared.classic.PatrolEnd
import com.valoser.futacha.shared.classic.CLASSIC_DEFAULT_CATALOG_THREAD_COUNT
import com.valoser.futacha.shared.classic.CLASSIC_FOREGROUND_TICK_MILLIS
import com.valoser.futacha.shared.classic.CLASSIC_THREAD_EXISTENCE_STALE_MILLIS
import com.valoser.futacha.shared.classic.CLASSIC_WATCH_INTERVAL_MILLIS
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicWatchMatch
import com.valoser.futacha.shared.classic.ClassicWatcherRepository
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicCatalogReplyCountUpdate
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.site.siteThreadUrlOnBoard
import com.valoser.futacha.shared.classic.collectCompatWatchMatches
import com.valoser.futacha.shared.classic.classicWatchAllowed
import com.valoser.futacha.shared.classic.classicWatchWordsForBoard
import com.valoser.futacha.shared.classic.parseCompatForegroundLastCheckEpochMillis
import com.valoser.futacha.shared.classic.parseCompatForegroundNetworkPolicy
import com.valoser.futacha.shared.classic.planCompatForegroundChecks
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.hasEpochIntervalElapsed
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import com.valoser.futacha.shared.util.isCompatWifiConnected
import com.valoser.futacha.shared.classic.classicCatalogFetchSettingsFromPreferences
import com.valoser.futacha.shared.classic.classicCatalogFetchSettings
import com.valoser.futacha.shared.classic.classicPreferenceValue

/**
 * Boards whose catalogs the watcher pass must fetch: only boards with at least
 * one enabled rule that applies to them. Boards without rules have nothing to
 * match, so fetching their catalogs is wasted traffic.
 */
internal fun toshiakiBoardsWithWatchWords(
    boards: List<ClassicBoard>,
    preferences: Map<String, String>
): List<ClassicBoard> = boards.filter { board -> classicWatchWordsForBoard(preferences, board.key).isNotEmpty() }

/** Whether the watcher pass is due, from the persisted last-check time. */
internal fun isCompatForegroundWatchDue(
    preferences: Map<String, String>,
    wifiConnected: Boolean,
    nowEpochMillis: Long
): Boolean = classicWatchAllowed(preferences, wifiConnected) && hasEpochIntervalElapsed(
    nowMillis = nowEpochMillis,
    startedAtMillis = parseCompatForegroundLastCheckEpochMillis(preferences[CLASSIC_BACKGROUND_WATCH_TIME_PREFERENCE]),
    intervalMillis = CLASSIC_WATCH_INTERVAL_MILLIS
)

/**
 * What a foreground pass has already done, kept by the screen across restarts of the loop (audit M21: opening the viewer,
 * the post form or the settings cancels the loop; the pass then started again from the first board, so with many boards
 * or a slow network the later boards were never reached in the foreground). A pass is known by the stored check times it
 * started from: they change only when a pass completes (or the background refresher records its watch), and then the
 * next pass starts afresh.
 */
internal class ToshiakiForegroundPassProgress {
    private var passKey: List<String?>? = null
    private val done = mutableSetOf<String>()

    /** Starts (or goes on with) the pass of [key]. */
    fun begin(key: List<String?>) {
        if (key != passKey) {
            passKey = key
            done.clear()
        }
    }

    fun isDone(step: String): Boolean = step in done

    /** When a check that did not reach every board or thread (or could not save what it found) may be tried again. */
    val retries = com.valoser.futacha.shared.classic.PatrolRetries()

    fun markDone(step: String) {
        done += step
    }

    /**
     * The pass reached its end: the next one starts afresh even when the stored times could not be written (re-audit L10:
     * with the writes failing, every step stayed "done" and nothing was checked again).
     */
    fun finish() {
        passKey = null
        done.clear()
    }
}

/**
 * The stored check times a pass starts from (its identity for [ToshiakiForegroundPassProgress]). The watch time is not part
 * of it: it is written during the pass, after the catalog walk, and a pass cut off later (in the existence probes) then
 * started again from the first board (re-audit L10). A completed pass clears the progress itself ([finish]).
 */
internal fun toshiakiForegroundPassKey(preferences: Map<String, String>): List<String?> = listOf(
    preferences[CLASSIC_BACKGROUND_UPDATE_TIME_PREFERENCE],
    preferences[CLASSIC_BACKGROUND_EXISTENCE_TIME_PREFERENCE]
)

/**
 * The reference app's one-minute foreground TimerTask: tab reply counts, the
 * stale existence probe and the keyword watcher.
 *
 * Every interval is measured from a persisted timestamp, so restarting this
 * loop (for example when the app returns to the foreground) never postpones a
 * check. The watcher time is shared with the background refresher.
 */
internal suspend fun runCompatForegroundRefreshLoop(
    store: ClassicStore,
    repository: BoardRepository,
    platformContext: android.content.Context?,
    preferences: () -> Map<String, String>,
    tabs: () -> List<ClassicTab>,
    boards: () -> List<ClassicBoard>,
    histories: () -> List<ClassicHistoryEntry>,
    persist: ToshiakiPersist,
    progress: ToshiakiForegroundPassProgress = ToshiakiForegroundPassProgress()
) = withAimogeAutomaticFetch {
    // Every request of the patrol is an automatic re-read (the あいもげ repository holds them back; Futaba ignores it).
    var firstTick = true
    while (true) {
        // The reference TimerTask is scheduled with delay=0 and then every
        // minute. Hidden persisted timestamps prevent an app restart from
        // repeating a check before its five/fifteen-minute deadline.
        if (firstTick) firstTick = false else delay(CLASSIC_FOREGROUND_TICK_MILLIS)
        val currentPreferences = preferences()
        val now = Clock.System.now().toEpochMilliseconds()
        val wifiConnected = withContext(AppDispatchers.io) { isCompatWifiConnected(platformContext) }
        val planned = withContext(AppDispatchers.io) {
            planCompatForegroundChecks(
                nowEpochMillis = now,
                lastUpdateCheckEpochMillis = parseCompatForegroundLastCheckEpochMillis(
                    currentPreferences[CLASSIC_BACKGROUND_UPDATE_TIME_PREFERENCE]
                ),
                lastExistenceCheckEpochMillis = parseCompatForegroundLastCheckEpochMillis(
                    currentPreferences[CLASSIC_BACKGROUND_EXISTENCE_TIME_PREFERENCE]
                ),
                updatePolicy = parseCompatForegroundNetworkPolicy(
                    currentPreferences.classicPreferenceValue(
                        "background", "backgroundThreadUpdateCheck", "スレッドの更新確認"
                    )
                ),
                existencePolicy = parseCompatForegroundNetworkPolicy(
                    currentPreferences.classicPreferenceValue(
                        "background", "backgroundThreadExistCheck", "スレッドの生存確認"
                    )
                ),
                isWifiConnected = wifiConnected
            )
        }
        val plan = planned.copy(checkUpdates = planned.checkUpdates && progress.retries.mayTry(PatrolCheck.UPDATE, now),
            checkExistence = planned.checkExistence && progress.retries.mayTry(PatrolCheck.EXISTENCE, now))
        val watchDue = isCompatForegroundWatchDue(currentPreferences, wifiConnected, now) && progress.retries.mayTry(PatrolCheck.WATCH, now)
        if (!plan.hasWork && !watchDue) continue
        progress.begin(toshiakiForegroundPassKey(currentPreferences))
        val tabsToCheck = tabs().filterNot(ClassicTab::isDead)
        // Same catalog layout as the catalog screen; a different one makes the
        // repository redo the board's catalog setup (and its Cookie) each time.
        // Unset catalogThreadSize: the catalog screen fetches 300 threads, so do the same here.
        val catalogSettings = classicCatalogFetchSettingsFromPreferences(currentPreferences)
            ?: classicCatalogFetchSettings(CLASSIC_DEFAULT_CATALOG_THREAD_COUNT)
        suspend fun fetchCatalog(board: ClassicBoard, mode: CatalogMode): List<CatalogItem> =
            repository.getCatalogWithSettings(board.originalUrl, mode, catalogSettings)
        /** True when what was found is stored (nothing found is stored too). */
        suspend fun recordMatches(matches: List<ClassicWatchMatch>): Boolean {
            if (matches.isEmpty()) return true
            var saved = false
            persist.persist("foreground watch history refresh") {
                ClassicWatcherRepository(store).recordAll(matches)
                saved = true
            }
            return saved
        }
        /**
         * A board's watch step names the words it is watched with now: a pass resumed after the words changed watches
         * again a board done with the earlier words.
         */
        fun watchStep(board: ClassicBoard): String = "watch:${board.key}:" + com.valoser.futacha.shared.site.stableCompatHash(
            com.valoser.futacha.shared.classic.watchWordKeys(classicWatchWordsForBoard(currentPreferences, board.key)).joinToString(",")
        )
        // A board whose catalog was not read, or whose matches were not saved, this time. Only the watch loop below sets
        // it: it goes over every board with words that is not done yet, so also the ones the tab loop could not finish.
        var watchMissed = false
        // A board whose counts were not read or not saved, and a thread that was not probed or whose end was not saved.
        var updateMissed = false
        var probeMissed = false
        val currentBoards = boards()
        if (plan.checkUpdates || watchDue) {
            withContext(AppDispatchers.io) {
                // The reference app does not download every thread here. It fetches each board's
                // catalog once and reflects only the latest reply count in tabs/history.
                val tabBoards = if (plan.checkUpdates) tabsToCheck.groupBy(ClassicTab::boardKey) else emptyMap()
                tabBoards.forEach boardLoop@{ (boardKey, boardTabs) ->
                    val board = currentBoards.firstOrNull { it.key == boardKey } ?: return@boardLoop
                    // The reply counts and the watch words are marked apart: a pass resumed with the watch due checks
                    // the words also on the boards whose counts were done before (re-audit L10).
                    val needCounts = !progress.isDone("tabs:$boardKey")
                    val needWatch = watchDue && !progress.isDone(watchStep(board))
                    if (!needCounts && !needWatch) return@boardLoop
                    runSuspendCatchingPreservingCancellation { fetchCatalog(board, CatalogMode.Catalog) }
                        .onSuccess { catalog ->
                            val byCanonicalUrl = catalog.mapNotNull { item ->
                                canonicalizeSiteThreadUrlAsLegacy(item.threadUrl)?.canonicalUrl?.let { it to item }
                            }.toMap()
                            val byThreadId = catalog.associateBy(CatalogItem::id)
                            val replyCountUpdates = boardTabs.mapNotNull { checkedTab ->
                                val item = byCanonicalUrl[checkedTab.canonicalUrl]
                                    ?: byThreadId[checkedTab.threadNo]
                                    ?: return@mapNotNull null
                                if (item.replyCount == checkedTab.replyCount) return@mapNotNull null
                                ClassicCatalogReplyCountUpdate(checkedTab.key, checkedTab.canonicalUrl, item.replyCount)
                            }
                            var countsSaved = replyCountUpdates.isEmpty()
                            if (needCounts && replyCountUpdates.isNotEmpty()) {
                                // One write per board; iOS and desktop rewrite their whole state per change.
                                persist.persist("foreground tab refresh") {
                                    store.applyCatalogReplyCounts(replyCountUpdates)
                                    countsSaved = true
                                }
                            }
                            if (needWatch) {
                                val saved = recordMatches(
                                    collectCompatWatchMatches(
                                        board = board,
                                        items = catalog,
                                        watchWords = classicWatchWordsForBoard(currentPreferences, board.key),
                                        existingHistory = histories(),
                                        nowEpochMillis = now
                                    )
                                )
                                // Not saved: not done, so the watch loop below tries the board again in this tick and
                                // counts the miss there.
                                if (saved) progress.markDone(watchStep(board))
                            }
                            if (needCounts) { if (countsSaved) progress.markDone("tabs:$boardKey") else updateMissed = true }
                        }
                        // Not done: the board stays not done and is tried in the next pass.
                        // A watched board not read here is tried again by the watch loop below, which counts the miss.
                        .onFailure {
                            if (needCounts) updateMissed = true
                            com.valoser.futacha.shared.util.Logger.w("CompatForegroundRefresh", "catalog not read: ${it::class.simpleName}")
                        }
                }
                // A watched board can have no open tabs. It still must be checked
                // and added to the compatibility watcher's history page, but a
                // board without applicable rules has nothing to match.
                if (watchDue) {
                    toshiakiBoardsWithWatchWords(currentBoards, currentPreferences)
                        .filterNot { board -> progress.isDone(watchStep(board)) }
                        .forEach { board ->
                            runSuspendCatchingPreservingCancellation { fetchCatalog(board, CatalogMode.New) }
                                .onSuccess { catalog ->
                                    val saved = recordMatches(
                                        collectCompatWatchMatches(
                                            board = board,
                                            items = catalog,
                                            watchWords = classicWatchWordsForBoard(currentPreferences, board.key),
                                            existingHistory = histories(),
                                            nowEpochMillis = now
                                        )
                                    )
                                    if (saved) progress.markDone(watchStep(board)) else watchMissed = true
                                }
                                // Not done: the board stays not done and is tried in the next pass.
                                .onFailure {
                                    watchMissed = true
                                    com.valoser.futacha.shared.util.Logger.w("CompatForegroundRefresh", "watch catalog not read: ${it::class.simpleName}")
                                }
                        }
                }
            }
        }
        // Publish only after the catalog walk and match recording have completed, and only when every board was
        // watched and its matches saved: a try that missed one (no network, a failed save) is not a watch done. The
        // stored time stays "due" for the background work; this loop tries again a little later.
        // Leaving the foreground mid-pass must not postpone the background watcher.
        com.valoser.futacha.shared.classic.recordPatrolEnds(store, progress.retries, mapOf(PatrolCheck.WATCH to patrolEnd(watchDue, watchMissed)), now) {
            persist.persist("foreground watch timestamp", it)
        }
        // BackgroundThreadUpdateCheckAsyncTask also performs this stale existence
        // pass; the dedicated 15-minute setting can trigger the same pass alone.
        if (plan.checkExistence || plan.checkUpdates) {
            withContext(AppDispatchers.io) {
                tabsToCheck.filter { tab ->
                    !progress.isDone("probe:${tab.key}") && hasEpochIntervalElapsed(
                        nowMillis = now,
                        startedAtMillis = tab.contentUpdatedAtEpochMillis,
                        intervalMillis = CLASSIC_THREAD_EXISTENCE_STALE_MILLIS
                    )
                }.forEach { checkedTab ->
                    runSuspendCatchingPreservingCancellation {
                        repository.probeThread(checkedTab.originalUrl) == ThreadPresence.GONE
                    }
                        .onSuccess { isGone ->
                            var saved = !isGone
                            if (isGone) persist.persist("foreground dead-thread update") {
                                // Write onto the current stored tab: a copy taken before
                                // the probe would revert favourites/read counts changed
                                // meanwhile and re-add a tab closed during the probe.
                                when (store.updateTabIfPresent(checkedTab.key) { current ->
                                    toshiakiDeadTabUpdate(current, checkedTab)
                                }) {
                                    // Marked, alive or marked already, or closed meanwhile (it stays closed).
                                    TabUpdate.Written, TabUpdate.Unchanged, TabUpdate.Gone -> saved = true
                                }
                            }
                            if (saved) progress.markDone("probe:${checkedTab.key}") else probeMissed = true
                        }
                        // Not done: the tab stays not done and is probed in the next pass.
                        .onFailure {
                            probeMissed = true
                            com.valoser.futacha.shared.util.Logger.w("CompatForegroundRefresh", "thread not probed: ${it::class.simpleName}")
                        }
                }
            }
        }
        // Stored only once the pass has finished. Written first, a pass cancelled by leaving this
        // screen (image viewer, post form, settings) still counted as done and the next check was
        // postponed by the whole 5/15-minute interval.
        // Only for a check that reached everything: one with no network counted as done, and what it missed waited the
        // whole interval.
        com.valoser.futacha.shared.classic.recordPatrolEnds(store, progress.retries, mapOf(
            PatrolCheck.UPDATE to patrolEnd(plan.checkUpdates, updateMissed),
            PatrolCheck.EXISTENCE to patrolEnd(plan.checkExistence, probeMissed),
        ), now) { persist.persist("foreground check timestamps", it) }
        progress.finish()
    }
}

/** The end of a check that goes over every board or thread here (no time budget): done only when nothing was missed. */
private fun patrolEnd(asked: Boolean, missed: Boolean): PatrolEnd =
    if (!asked) PatrolEnd.NOT_ASKED else if (missed) PatrolEnd.FAILED else PatrolEnd.DONE

/**
 * The dead flag a stale existence probe may write, or null for no change. A
 * body fetched while the probe ran proves the thread is alive.
 */
internal fun toshiakiDeadTabUpdate(current: ClassicTab, probed: ClassicTab): ClassicTab? =
    if (current.isDead || current.contentUpdatedAtEpochMillis > probed.contentUpdatedAtEpochMillis) {
        null
    } else {
        current.copy(isDead = true)
    }
