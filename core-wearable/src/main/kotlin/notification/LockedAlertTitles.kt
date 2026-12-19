@file:MustUseReturnValues

package com.valoser.futacha.shared.notification

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The watch-word alerts this process posted lately, with their posts: the system shows a post a little later, so an
 * alert posted just before the app lock was set may not be in the list of shown notifications yet when the lock's pass
 * looks. Shared by every [LockedAlertTitles] of the process; the oldest is forgotten past [keep].
 */
class RecentAlerts<N>(private val keep: Int = RECENT_ALERTS_KEPT) {
    private val posts = LinkedHashMap<Int, Pair<NotificationPost.Accepted, N>>()

    fun add(id: Int, post: NotificationPost.Accepted, content: N) = synchronized(posts) {
        posts.remove(id)
        posts[id] = post to content
        while (posts.size > keep) posts.remove(posts.keys.first())
    }

    /** Forgets [id] only while it is still [post] (a later post of the same id stays). */
    fun forget(id: Int, post: NotificationPost.Accepted) = synchronized(posts) {
        if (posts[id]?.first == post) posts.remove(id)
    }

    fun all(): List<Pair<Int, Pair<NotificationPost.Accepted, N>>> = synchronized(posts) { posts.toList() }
}

/** What the lock's pass did to the alerts that showed titles. */
data class AlertTitlesHidden(
    /** Alerts posted again without titles (each counted once, however many posts it took). */
    val reposted: Int,
    /** Refused every time, so removed instead. */
    val removed: Int,
    /** The system could not say what it shows, however many times it was asked: alerts of an earlier process may keep their titles. */
    val listUnreadable: Boolean,
)

/**
 * Keeps the boards and titles of watch-word alerts off the screen once the app lock is set (the phone's, and the
 * watch's once the phone says so), whenever the lock is set against the alert: before it is built (it is built without them), while it is built or posted, or after it
 * is shown.
 *
 * - Every post of an alert goes through [posted]. When the lock is set by then, the alert is made count-only in place
 *   ([AppNotifications.replaceOncePosted], which waits for the system to show it). Before, an alert built just before the
 *   lock was set was posted after the lock's pass had looked, and kept its titles.
 * - The lock's pass ([hideAll]) takes the alerts of this process posted lately ([RecentAlerts]: the system may not show
 *   them yet), then every alert the system shows (earlier processes too), asking again for about a minute while the
 *   system cannot say what it shows; past that it says so ([AlertTitlesHidden.listUnreadable]): an alert of an earlier
 *   process, which this one has no record of, may keep its titles. An alert whose count-only copy is refused every time
 *   is removed.
 *
 * [hidden] is read again before each step; an alert removed by the person is not brought back, apart from one whose
 * state the system could not tell at the end (made safe, it may come back once).
 */
class LockedAlertTitles<N>(
    private val notifications: AppNotifications<N>,
    private val hidden: () -> Boolean,
    private val hiddenCopyOf: (N) -> N?,
    private val recent: RecentAlerts<N>,
    /** Where a post's check runs, off the caller's thread (the check waits for the system to show the post). */
    private val scope: CoroutineScope,
    private val pauseMillis: Long = REPLACE_PAUSE_MILLIS,
    private val attempts: Int = REPLACE_WAITS,
    /** The pause before each further ask of a list the system could not give: 1 s, 2 s … 30 s, about a minute in all. */
    private val listPauses: List<Long> = List(LIST_ASKS_AGAIN) { notificationRetryDelayMillis(it) },
) {
    /** After each post of an alert, with what the system answered and what was posted. */
    fun posted(id: Int, answer: NotificationPost, content: N) {
        val accepted = answer as? NotificationPost.Accepted ?: return
        recent.add(id, accepted, content)
        // Read after the post is recorded: a lock set from here on finds it in [recent].
        if (hidden()) {
            // What it did is seen on the screen; a refused copy has removed the alert ([AppNotifications.replaceOncePosted]).
            val _ = scope.launch { val _ = hideOne(id, accepted, content) }
        }
    }

    private suspend fun hideOne(id: Int, post: NotificationPost.Accepted, content: N): NotificationPost {
        val answer = notifications.replaceOncePosted(id, post, hidden, { hiddenCopyOf(content) }, attempts, pauseMillis)
        // Kept while the lock is not set: a lock set later still finds it, shown or not yet.
        if (hidden()) recent.forget(id, post)
        return answer
    }

    /** The app lock was set: every alert with titles, shown or about to be, loses them. */
    suspend fun hideAll(): AlertTitlesHidden {
        // Counted by alert: an alert of [recent] whose copy the system has not shown yet is posted again from the list
        // as well (harmless, it makes no sound again; and it covers a copy the system dropped).
        val reposted = mutableSetOf<Int>()
        val removed = mutableSetOf<Int>()
        fun count(id: Int, answer: NotificationPost) = when (answer) {
            is NotificationPost.Accepted -> reposted += id
            is NotificationPost.Refused -> removed += id
            NotificationPost.Skipped -> Unit
        }
        fun done(listUnreadable: Boolean) = AlertTitlesHidden((reposted - removed).size, removed.size, listUnreadable)
        // Side by side: each may wait up to 2 s for the system to show its post.
        val recentAnswers = kotlinx.coroutines.coroutineScope {
            recent.all().map { (id, posted) -> async { id to hideOne(id, posted.first, posted.second) } }.awaitAll()
        }
        recentAnswers.forEach { (id, answer) -> count(id, answer) }
        for (ask in 0..listPauses.size) {
            if (!hidden()) return done(listUnreadable = false)
            when (val each = notifications.postAgainEachShown(hidden) { _, shown -> hiddenCopyOf(shown) }) {
                is EachShown.Listed -> {
                    each.answers.forEach { (id, answer) ->
                        count(id, if (answer is NotificationPost.Refused) postAgainOrRemove(id) else answer)
                    }
                    return done(listUnreadable = false)
                }
                EachShown.Unreadable -> if (ask < listPauses.size) delay(listPauses[ask])
            }
        }
        return done(listUnreadable = true)
    }

    /** A count-only copy the system refused: asked again; refused every time, the alert is removed. */
    private suspend fun postAgainOrRemove(id: Int): NotificationPost {
        repeat(attempts) {
            delay(pauseMillis)
            // Made again from what is shown now (only this id): one removed meanwhile is not brought back.
            val again = when (val each = notifications.postAgainEachShown(hidden) { shownId, shown -> if (shownId == id) hiddenCopyOf(shown) else null }) {
                is EachShown.Listed -> each.answers[id] ?: NotificationPost.Skipped
                EachShown.Unreadable -> NotificationPost.Refused("unreadable")
            }
            if (again !is NotificationPost.Refused) return again
        }
        // Removing is what is left (a removal refused as well is all that can be done).
        val _ = notifications.cancel(id)
        return NotificationPost.Refused("removed")
    }
}

/** How many times the lock's pass asks again for a list the system could not give. */
const val LIST_ASKS_AGAIN = 6

/** Alerts a run posts at most (one per run, a few runs a minute at the most), with room to spare. */
const val RECENT_ALERTS_KEPT = 32
