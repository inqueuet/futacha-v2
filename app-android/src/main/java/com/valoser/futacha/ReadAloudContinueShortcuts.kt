package com.valoser.futacha

import com.valoser.futacha.shared.util.cutText
import androidx.core.net.toUri
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutAction
import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutTracker
import com.valoser.futacha.shared.audio.ReadAloudMediaControl
import com.valoser.futacha.shared.audio.readAloudContinuePostIdOrNull
import com.valoser.futacha.shared.util.Logger
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow

/**
 * 11-6 (S-3): the launcher's "読み上げの続き" shortcut. When a reader pauses or leaves a thread part way, one dynamic
 * shortcut (fixed id, replaced each time) opens that thread again; reading it to the end removes it. It opens the thread
 * through [ExternalIntentActivity] as any outside thread link, so the open mode shows it in its own way and nothing is
 * read aloud by itself. The two static shortcuts stay first. What the launcher shows is kept as asked (pinned ones
 * included, and tried again until it shows) by [ContinueShortcutOwner].
 */
/** 12-8: the post the continue-reading shortcut opens its thread at (ふたちゃ mode). */
internal const val EXTRA_READ_ALOUD_POST_ID = "com.valoser.futacha.extra.READ_ALOUD_POST_ID"

/** The shortcut's thread was in a history when it was shown ([ShownContinueShortcut.inHistory]); read only by the owner. */
internal const val EXTRA_CONTINUE_IN_HISTORY = "com.valoser.futacha.extra.CONTINUE_IN_HISTORY"

/** The continue-reading post an intent carries, or null when it carries none that is acceptable. */
internal fun readAloudPostIdOf(intent: Intent): String? =
    readAloudContinuePostIdOrNull(runCatching { intent.getStringExtra(EXTRA_READ_ALOUD_POST_ID) }.getOrNull())

internal object ReadAloudContinueShortcuts {
    private const val TAG = "ReadAloudContinue"
    private val tracker = ReadAloudContinueShortcutTracker()
    /** The one thread every change of the shortcut runs on, in order; it also waits out the owner's retries. */
    private val worker = Executors.newSingleThreadScheduledExecutor { runnable -> Thread(runnable, "read-aloud-shortcut").apply { isDaemon = true } }
    @Volatile private var installed = false
    @Volatile private var owner: ContinueShortcutOwner? = null

    private fun ownerFor(context: Context): ContinueShortcutOwner = owner ?: synchronized(this) {
        owner ?: ContinueShortcutOwner(
            AndroidContinueShortcutLauncher(context.applicationContext),
            later = { delayMillis, retry -> worker.schedule(retry, delayMillis, TimeUnit.MILLISECONDS) },
            titleHidden = { com.valoser.futacha.shared.service.TitlesOutsideTheApp.hidden.value },
            onFailure = { Logger.w(TAG, "Could not update the continue-reading shortcut: ${it::class.simpleName}") },
        ).also { owner = it }
    }

    fun install(context: Context) {
        if (installed) return
        installed = true
        val owner = ownerFor(context)
        ReadAloudMediaControl.addListener {
            // The state as it is now; what the launcher shows is read on the worker, in the order of the changes.
            val current = ReadAloudMediaControl.current()
            worker.execute {
                val shown = owner.shownDynamic()
                val action = runCatching { tracker.onChange(current, shown?.threadUrl, shown?.postId) }
                    .getOrDefault(ReadAloudContinueShortcutAction.None)
                owner.apply(action)
            }
        }
    }

    /**
     * Whether titles are hidden outside the app ([com.valoser.futacha.shared.service.TitlesOutsideTheApp]) may have
     * changed (each value of the lock setting, and once at each start): with the app lock on, the title of what was read
     * would be readable from the launcher's long-press menu while the app itself is locked. A shortcut already shown,
     * pinned ones included, loses its title; a refused change is tried again.
     */
    fun titlesChanged(context: Context) {
        val owner = ownerFor(context)
        worker.execute { owner.titlesChanged() }
    }

    /**
     * 12-8: a thread that leaves every mode's history ([com.valoser.futacha.shared.state.ThreadHistoryPresence]) loses
     * its shortcut: clearing the history leaves no way back to what was read on the launcher, and a pinned one opens
     * the app instead. A thread still in another mode's history keeps it. [threadUrls] is what the histories hold now,
     * each time they change (the presence's [com.valoser.futacha.shared.state.ThreadHistoryPresence.threadUrls]): the
     * first one is also how the start finds a shortcut whose thread left while the process was gone. Collects until
     * cancelled.
     */
    suspend fun followHistory(context: Context, threadUrls: Flow<Set<String>>) {
        val owner = ownerFor(context)
        var before: Set<String>? = null
        threadUrls.collect { now ->
            val left = before?.let { it - now }.orEmpty()
            before = now
            // On the worker, in order with the reader's changes.
            worker.execute { historyNow(owner, now, left) }
        }
    }

    internal fun historyNow(owner: ContinueShortcutOwner, now: Set<String>, left: Set<String>) {
        // P12-18: a thread being read (or paused) when it left the history: stopping or leaving it must not show it again.
        if (left.isNotEmpty()) tracker.forget(left)
        owner.historyNow(now)
    }

    /** The launcher as [ContinueShortcutOwner] asks it: the one place that calls [ShortcutManagerCompat]. */
    private class AndroidContinueShortcutLauncher(context: Context) : ContinueShortcutLauncher {
        /** The application's context: a given Activity is never kept past it. */
        private val context: Context = context.applicationContext
        override fun shown(): ShownContinueShortcut? {
            val same = ShortcutManagerCompat.getShortcuts(
                context, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_PINNED
            ).filter { it.id == SHORTCUT_ID }
            val one = same.firstOrNull() ?: return null
            return ShownContinueShortcut(
                threadUrl = one.intent.data?.let { one.intent.dataString },
                postId = readAloudPostIdOf(one.intent),
                longLabel = one.longLabel?.toString().orEmpty(),
                dynamic = same.any { it.isDynamic },
                pinned = same.any { it.isPinned },
                inHistory = runCatching { one.intent.getBooleanExtra(EXTRA_CONTINUE_IN_HISTORY, false) }.getOrDefault(false),
            )
        }

        override fun push(show: ReadAloudContinueShortcutAction.Show, titleHidden: Boolean, inHistory: Boolean): Boolean =
            ShortcutManagerCompat.pushDynamicShortcut(context, shortcut(context, show, titleHidden, inHistory))

        override fun update(show: ReadAloudContinueShortcutAction.Show, titleHidden: Boolean, inHistory: Boolean): Boolean =
            ShortcutManagerCompat.updateShortcuts(context, listOf(shortcut(context, show, titleHidden, inHistory)))

        override fun updateToNoThread(): Boolean {
            val intent = Intent(Intent.ACTION_MAIN).setClass(context, MainActivity::class.java)
            return ShortcutManagerCompat.updateShortcuts(context, listOf(build(context, intent, CONTINUE_READING_PLAIN_LABEL)))
        }

        @com.valoser.futacha.shared.util.OutcomeOfARequest
        override fun removeDynamic(): Boolean {
            ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(SHORTCUT_ID))
            return true
        }
    }

    internal fun shortcut(
        context: Context,
        show: ReadAloudContinueShortcutAction.Show,
        titleHidden: Boolean,
        inHistory: Boolean,
    ): ShortcutInfoCompat {
        val intent = Intent(Intent.ACTION_VIEW, show.threadUrl.toUri()).setClass(context, ExternalIntentActivity::class.java)
        // 12-8: the post being read; the ふたちゃ mode opens the thread at it, the frozen modes read the URL alone.
        readAloudContinuePostIdOrNull(show.postId)?.let { intent.putExtra(EXTRA_READ_ALOUD_POST_ID, it) }
        if (inHistory) intent.putExtra(EXTRA_CONTINUE_IN_HISTORY, true)
        return build(context, intent, show.title.takeUnless { titleHidden }.orEmpty().ifBlank { CONTINUE_READING_PLAIN_LABEL })
    }

    private fun build(context: Context, intent: Intent, title: String): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, SHORTCUT_ID)
            .setShortLabel(CONTINUE_READING_PLAIN_LABEL)
            .setLongLabel(title.cutText(LONG_LABEL_MAX_CHARS))
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_saved))
            .setIntent(intent)
            // After the static 新着 and 保存済み.
            .setRank(2)
            .build()

    private const val SHORTCUT_ID = "continue-reading"
    private const val LONG_LABEL_MAX_CHARS = 25
}
