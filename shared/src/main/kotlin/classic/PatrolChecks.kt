package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.hasEpochIntervalElapsed

/** The checks of a patrol: each has its own interval, its own stored time and its own end. */
enum class PatrolCheck(internal val timeKey: String, internal val intervalMillis: Long) {
    UPDATE(CLASSIC_BACKGROUND_UPDATE_TIME_PREFERENCE, CLASSIC_THREAD_UPDATE_INTERVAL_MILLIS),
    EXISTENCE(CLASSIC_BACKGROUND_EXISTENCE_TIME_PREFERENCE, CLASSIC_THREAD_EXISTENCE_INTERVAL_MILLIS),
    WATCH(CLASSIC_BACKGROUND_WATCH_TIME_PREFERENCE, CLASSIC_WATCH_INTERVAL_MILLIS),
}

/** How one check of a patrol ended. Only [DONE] counts as checked: its time is stored, and it covers another run's work. */
enum class PatrolEnd { NOT_ASKED, DONE, CUT_SHORT, FAILED }

/**
 * When a check that did not reach everything may be tried again. In memory only: the stored time says when a check was
 * done, so one that was not done leaves it as it was, and the next process or the background work finds it still due.
 *
 * The first miss is tried again soon ([PATROL_RETRY_MILLIS]); a check that goes on missing (a board that is gone, no
 * network) waits its whole interval between tries, no more requests than a check that is done makes.
 */
class PatrolRetries {
    private class Miss(val atMillis: Long, val inARow: Int)

    private val misses = mutableMapOf<PatrolCheck, Miss>()

    @Synchronized fun mayTry(check: PatrolCheck, nowMillis: Long): Boolean {
        val miss = misses[check] ?: return true
        val wait = if (miss.inARow == 1) PATROL_RETRY_MILLIS else check.intervalMillis
        return hasEpochIntervalElapsed(nowMillis = nowMillis, startedAtMillis = miss.atMillis, intervalMillis = wait)
    }

    @Synchronized fun ended(check: PatrolCheck, end: PatrolEnd, nowMillis: Long) {
        when (end) {
            PatrolEnd.NOT_ASKED -> Unit
            PatrolEnd.DONE -> { val _ = misses.remove(check) }
            PatrolEnd.CUT_SHORT, PatrolEnd.FAILED -> misses[check] = Miss(nowMillis, (misses[check]?.inARow ?: 0) + 1)
        }
    }
}

/**
 * The settings that say what a patrol checks and with which words; two runs with equal ones do the same work. The notice
 * switch is not one of them: it is read again right before each notice.
 */
fun patrolSettingsOf(preferences: Map<String, String>): Map<String, String> = preferences.filterKeys {
    it == "compat.background.backgroundThreadUpdateCheck" || it == "compat.background.backgroundThreadExistCheck" ||
        it == CLASSIC_WATCH_RULES_KEY || it == CLASSIC_WATCH_ENABLED_KEY || it == CLASSIC_WATCH_WIFI_KEY
}

/** How soon a check that missed something is tried again, once. */
const val PATROL_RETRY_MILLIS = 2L * 60_000L

/**
 * The one place that records how a patrol's checks ended: the time of each check that was done is stored (behind
 * [write], the caller's gate or failure notice), and each that missed something is left due.
 */
suspend fun recordPatrolEnds(
    store: ClassicStore,
    retries: PatrolRetries,
    ends: Map<PatrolCheck, PatrolEnd>,
    nowMillis: Long,
    write: suspend (suspend () -> Unit) -> Unit,
) {
    ends.forEach { (check, end) -> retries.ended(check, end, nowMillis) }
    val done = ends.filterValues { it == PatrolEnd.DONE }.keys
    if (done.isEmpty()) return
    val stored = classicForegroundLastCheckStoredValue(nowMillis)
    write { store.savePreferences(done.associate { it.timeKey to stored }) }
}

/** The retries of the checks over one store: the foreground of ふたちゃ and ふたばー風 and the background work share them. */
fun patrolRetriesOf(store: ClassicStore): PatrolRetries = synchronized(sharedRetries) { sharedRetries.getOrPut(store, ::PatrolRetries) }

private val sharedRetries = java.util.WeakHashMap<ClassicStore, PatrolRetries>()
