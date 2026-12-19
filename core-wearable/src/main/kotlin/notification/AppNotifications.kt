package com.valoser.futacha.shared.notification

import android.app.Notification
import android.app.NotificationManager
import android.content.Context

/**
 * What the system did with one post. A post is never assumed to have been shown: the caller learns which of the three
 * happened, and what it promised the person (a title gone under the app lock, a removed alert not coming back) is kept
 * on what the system shows ([AppNotifications.seen]), not on what was asked or taken.
 */
sealed interface NotificationPost {
    /**
     * The system took the call. This is not proof that it shows the notification: Android drops an update of an app that
     * updates too fast without any error, and applies a post a little later. [mark] is the post's own mark, carried by the
     * notification; [AppNotifications.seen] looks for it among what the system shows.
     */
    data class Accepted(val mark: String) : NotificationPost

    /** The system refused it ([kind] is the failure's class name, never its text: no content reaches a log). */
    data class Refused(val kind: String) : NotificationPost

    /** Not posted on purpose: the one before it was removed (swiped, or tapped with auto-cancel), or the run is old. */
    data object Skipped : NotificationPost
}

/** What the system did with one removal. */
sealed interface NotificationRemoval {
    data object Removed : NotificationRemoval

    /** [kind] is the failure's class name, never its text. */
    data class Refused(val kind: String) : NotificationRemoval
}

/** What the system shows under an id, against one [NotificationPost.Accepted] post. */
enum class NotificationSeen {
    /** It shows that very post. */
    SHOWN,

    /** It shows something else under the id: an earlier post (the later one was dropped or is not applied yet), or another. */
    OTHER,

    /** It shows nothing under the id (removed by the person, or never shown). */
    GONE,

    /** It cannot say what it shows. */
    UNKNOWN,
}

/** What [AppNotifications.postAgainEachShown] found. */
sealed interface EachShown {
    /** The system said what it shows; [answers] has the answer for each id given new content. */
    data class Listed(val answers: Map<Int, NotificationPost>) : EachShown

    /** The system could not say what it shows: nothing was posted, and the caller tries again. */
    data object Unreadable : EachShown
}

/** A notification the system shows now: the mark it carries (null: none of this process) and its content. */
data class ShownNotification<N>(val mark: String?, val content: N)

/**
 * The app's notifications: every post and removal of a system notification goes through here
 * (AndroidApiPlacesArchitectureTest). [N] is android.app.Notification in the app and anything in a test.
 *
 * - [post] answers a [NotificationPost]; a refusal is never swallowed as a success, and a taken post is not a shown one.
 *   Each post carries a mark of its own ([mark]); [seen] answers whether the system shows that very post. A promise about
 *   what the person sees (a title gone under the app lock) is kept on [seen], after the system had time to apply it.
 * - [postVia] is [post] through another call of the system (startForeground), marked the same way.
 * - [postAgainWhileShown] posts an id again only while the system still shows it and the caller's run is current, both
 *   checked before the content is built and again right before the post (building reads settings and may be slow); a
 *   removed notification is never brought back, nor one of an earlier run or mode, apart from a removal in the instant
 *   between the last check and the system call, which no app can close. When the system cannot say what it shows,
 *   nothing is posted again (the safe side).
 *
 * Nothing here blocks on a lock or does I/O of its own beyond the system call itself.
 */
class AppNotifications<N>(
    private val notify: (id: Int, notification: N) -> Unit,
    private val cancelId: (id: Int) -> Unit,
    /** What the system shows for this app now, by id, or null when it cannot tell. */
    private val shown: () -> Map<Int, ShownNotification<N>>?,
    /** [notification] carrying [mark], for [shown] to read back. */
    private val mark: (notification: N, mark: String) -> N,
) {
    fun post(id: Int, notification: N): NotificationPost = postVia(id, notification, notify)

    @Suppress("TooGenericExceptionCaught") // whatever the system throws for one notification is a refusal, told by type
    fun postVia(id: Int, notification: N, send: (id: Int, notification: N) -> Unit): NotificationPost {
        val postMark = nextMark()
        return try {
            send(id, mark(notification, postMark))
            NotificationPost.Accepted(postMark)
        } catch (refused: RuntimeException) {
            NotificationPost.Refused(refused::class.simpleName ?: "RuntimeException")
        }
    }

    /** Removes [id]; a removal the system refuses is told the same way as a refused post. */
    @Suppress("TooGenericExceptionCaught")
    fun cancel(id: Int): NotificationRemoval =
        try {
            cancelId(id)
            NotificationRemoval.Removed
        } catch (refused: RuntimeException) {
            NotificationRemoval.Refused(refused::class.simpleName ?: "RuntimeException")
        }

    /** Whether [id] is shown now: true, false, or null when the system cannot tell. */
    fun isShown(id: Int): Boolean? = shownNow()?.containsKey(id)

    /** Whether the system shows [post] under [id] now. */
    fun seen(id: Int, post: NotificationPost.Accepted): NotificationSeen {
        val now = shownNow() ?: return NotificationSeen.UNKNOWN
        if (!now.containsKey(id)) return NotificationSeen.GONE
        return if (now[id]?.mark == post.mark) NotificationSeen.SHOWN else NotificationSeen.OTHER
    }

    @Suppress("TooGenericExceptionCaught")
    private fun shownNow(): Map<Int, ShownNotification<N>>? =
        try {
            shown()
        } catch (failed: RuntimeException) {
            null
        }

    /**
     * Posts [id] again with [build]'s content only while it is still shown and [stillCurrent], checked before [build]
     * (nothing is built for a removed one) and again after it, right before the post.
     */
    fun postAgainWhileShown(id: Int, stillCurrent: () -> Boolean, build: () -> N?): NotificationPost {
        if (!stillCurrent() || isShown(id) != true) return NotificationPost.Skipped
        val notification = build() ?: return NotificationPost.Skipped
        if (!stillCurrent() || isShown(id) != true) return NotificationPost.Skipped
        return post(id, notification)
    }

    /**
     * Posts again, each under its own id, every notification shown now that [change] gives new content for (null: left as
     * it is), through [postAgainWhileShown]: one removed meanwhile, or any while the run is no longer [stillCurrent], is
     * not posted. For a promise about notifications already shown when a setting changes (the app lock set: titles leave
     * the alerts posted before it). Returns the answer for each id [change] gave content for.
     */
    fun postAgainEachShown(stillCurrent: () -> Boolean, change: (id: Int, shown: N) -> N?): EachShown {
        if (!stillCurrent()) return EachShown.Listed(emptyMap())
        // Unreadable is told apart from "nothing shown": a list the system could not give once was taken for an empty
        // one, and the titles of the alerts shown stayed.
        val now = shownNow() ?: return EachShown.Unreadable
        return EachShown.Listed(
            now.mapNotNull { (id, shown) ->
                val changed = change(id, shown.content) ?: return@mapNotNull null
                id to postAgainWhileShown(id, stillCurrent) { changed }
            }.toMap()
        )
    }

    /**
     * Puts [changed] in place of [post] (just taken under [id]) while [mustChange] holds: for content that must not stay
     * shown once a setting changed after it was made (the app lock set while an alert with titles was being built or
     * posted). The system applies a post a little later, so a post not shown yet ([NotificationSeen.GONE] or
     * [NotificationSeen.OTHER]) and a system that cannot say what it shows are looked at again, [waits] times
     * [pauseMillis] apart.
     *
     * - [changed] gives null: nothing to change (made safe already).
     * - Shown: [changed] is posted in its place.
     * - Still not shown after the waits: removed by the person, or not applied yet. [id] is removed: the system applies a
     *   removal after the posts asked before it, so a post applied late does not show; one the person removed stays removed.
     * - Still another content after the waits, or the system still cannot say: [changed] is posted anyway. What
     *   [mustChange] keeps out weighs more than an alert that may come back once with the content made safe.
     * - [changed] refused: tried again [waits] times; still refused, [id] is removed, so what must not stay shown does not.
     */
    suspend fun replaceOncePosted(
        id: Int,
        post: NotificationPost.Accepted,
        mustChange: () -> Boolean,
        changed: () -> N?,
        waits: Int = REPLACE_WAITS,
        pauseMillis: Long = REPLACE_PAUSE_MILLIS,
    ): NotificationPost {
        if (!mustChange()) return NotificationPost.Skipped
        val content = changed() ?: return NotificationPost.Skipped
        var last = NotificationSeen.UNKNOWN
        for (look in 0..waits) {
            if (!mustChange()) return NotificationPost.Skipped
            last = seen(id, post)
            if (last == NotificationSeen.SHOWN) break
            if (look < waits) kotlinx.coroutines.delay(pauseMillis)
        }
        if (!mustChange()) return NotificationPost.Skipped
        if (last == NotificationSeen.GONE) {
            // A removal refused leaves nothing else to do (told by the answer).
            val _ = cancel(id)
            return NotificationPost.Skipped
        }
        var answer: NotificationPost = post(id, content)
        var tries = 0
        while (answer is NotificationPost.Refused && tries < waits) {
            kotlinx.coroutines.delay(pauseMillis)
            if (!mustChange()) return NotificationPost.Skipped
            answer = post(id, content)
            tries++
        }
        if (answer is NotificationPost.Refused) {
            // Refused every time: removed instead (a removal refused as well is all that can be done; told by the answer).
            val _ = cancel(id)
        }
        return answer
    }

    private fun nextMark(): String = "$processMark:${marks.incrementAndGet()}"

    companion object {
        /** The extra a notification's mark is carried in. */
        const val MARK_EXTRA = "com.valoser.futacha.notification.mark"

        /** Distinct per process: a notification an earlier process posted never carries a mark of this one. */
        private val processMark: String = java.util.UUID.randomUUID().toString()
        private val marks = java.util.concurrent.atomic.AtomicLong()

        /** The app's notifications through the system's NotificationManager. */
        fun of(context: Context): AppNotifications<Notification> {
            val manager = context.applicationContext.getSystemService(NotificationManager::class.java)
            return AppNotifications(
                // Callers check POST_NOTIFICATIONS before they build a notification; a refusal comes back as Refused.
                notify = { id, notification -> manager.notify(id, notification) },
                cancelId = { id -> manager.cancel(id) },
                shown = {
                    manager.activeNotifications.associate {
                        it.id to ShownNotification(it.notification.extras?.getString(MARK_EXTRA), it.notification)
                    }
                },
                mark = { notification, postMark -> notification.apply { extras.putString(MARK_EXTRA, postMark) } },
            )
        }
    }
}

/** How many times [AppNotifications.replaceOncePosted] looks again, and the pause between: up to 2 s in all. */
const val REPLACE_WAITS = 10
const val REPLACE_PAUSE_MILLIS = 200L

/** 1 s, 2 s, 4 s … up to 30 s between tries of a refused notification. */
fun notificationRetryDelayMillis(attempt: Int): Long =
    (1_000L shl attempt.coerceIn(0, 5)).coerceAtMost(NOTIFICATION_RETRY_MAX_DELAY_MILLIS)

const val NOTIFICATION_RETRY_MAX_DELAY_MILLIS = 30_000L
