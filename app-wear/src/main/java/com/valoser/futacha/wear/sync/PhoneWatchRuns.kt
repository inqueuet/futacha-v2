package com.valoser.futacha.wear.sync

/**
 * The bookkeeping of watching the phone while the screen is on: one run per screen start, ended when the screen stops;
 * the reachability notices of the run; and the listener registrations of the run. It lives in the view model, across the
 * runs: an answer of an ended run, of an earlier notice, or of an earlier registration is dropped. Each run kept its own
 * counter, so after the screen came back an answer of the run before (a slow "not connected") still changed the shared
 * state and cancelled the read-aloud notice; and a registration again after a failure kept the failure until its own
 * answer came, so a slow one was removed and registered again on each tick, and a late answer (or a late failed first
 * lookup) counted for the newest one. Main thread only.
 *
 * A first lookup is taken only while its run is live, its registration is the newest and no notice came after it
 * started, all three decided at once before anything changes ([takesFirstLookup], [firstLookupFailed]). Checking the
 * notice alone let the lookup of a registration that failed, answering after the next registration, start a notice
 * that voided the new lookup (with an old empty answer it cancelled the read-aloud notice), and its failure marked the
 * watch disconnected.
 */
internal class PhoneWatchRuns {
    private var run = 0L
    private var running = false
    private val notices = LatestOnly()
    private var registration = 0L

    /** Whether the registration of the run is known to work (null while its answer has not come). */
    var listenerRegistered: Boolean? = null
        private set
    var firstLookupFailed: Boolean = false
        private set
    var resubscribeAttempts: Int = 0
        private set

    /** Starts a run (the screen started): the earlier run's answers count no more. */
    fun start(): Long {
        run += 1
        running = true
        listenerRegistered = null
        firstLookupFailed = false
        resubscribeAttempts = 0
        notices.begin()
        return run
    }

    /** Ends [run] (the screen stopped): its later answers are dropped. */
    fun stop(run: Long) {
        if (run != this.run) return
        running = false
        notices.begin()
    }

    fun isLive(run: Long): Boolean = running && run == this.run

    /** A reachability notice of [run]: its number, or null when the run is over. */
    fun beginNotice(run: Long): Long? = if (isLive(run)) notices.begin() else null

    fun isCurrentNotice(run: Long, notice: Long): Boolean = isLive(run) && notices.isCurrent(notice)

    /** A listener registration of a run with its first lookup, started before any later notice. */
    class Subscription internal constructor(val run: Long, val registration: Long, val notice: Long)

    /**
     * A listener registration of [run] (with its first lookup, started right after): null when the run is over. Call it
     * just before the lookup starts: the lookup's answer is older than any notice that comes after this.
     */
    fun subscribe(run: Long): Subscription? {
        if (!isLive(run)) return null
        registration += 1
        listenerRegistered = null
        firstLookupFailed = false
        return Subscription(run, registration, notices.current())
    }

    /** The answer of the registration of [subscription]; one of an earlier registration or run is dropped. */
    fun registered(subscription: Subscription, works: Boolean) {
        if (isNewest(subscription)) listenerRegistered = works
    }

    /** Whether the answer of [subscription]'s first lookup may be applied: its run, registration and notice are current. */
    fun takesFirstLookup(subscription: Subscription): Boolean = isNewest(subscription) && notices.isCurrent(subscription.notice)

    /**
     * The first lookup of [subscription] failed: true, and the registration is due again, when it is taken (as
     * [takesFirstLookup]); false, changing nothing, when a later registration, notice or run came first.
     */
    fun firstLookupFailed(subscription: Subscription): Boolean {
        if (!takesFirstLookup(subscription)) return false
        firstLookupFailed = true
        return true
    }

    private fun isNewest(subscription: Subscription): Boolean =
        isLive(subscription.run) && subscription.registration == registration

    /** Whether to register again now: the registration or its lookup failed, a few times at most, never while pending. */
    fun resubscribeDue(run: Long): Boolean =
        isLive(run) && shouldResubscribe(listenerRegistered, firstLookupFailed, resubscribeAttempts)

    fun resubscribing() {
        resubscribeAttempts += 1
    }

    companion object {
        const val MAX_ATTEMPTS = 3

        fun shouldResubscribe(listenerRegistered: Boolean?, firstLookupFailed: Boolean, attempts: Int): Boolean =
            attempts < MAX_ATTEMPTS && (listenerRegistered == false || firstLookupFailed)
    }
}
