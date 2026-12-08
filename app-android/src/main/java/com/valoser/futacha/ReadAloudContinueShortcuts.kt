package com.valoser.futacha

import androidx.core.net.toUri
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutAction
import com.valoser.futacha.shared.audio.ReadAloudContinueShortcutTracker
import com.valoser.futacha.shared.audio.ReadAloudMediaControl
import com.valoser.futacha.shared.audio.readAloudContinuePostIdOrNull
import com.valoser.futacha.shared.state.threadHistoryKey
import com.valoser.futacha.shared.util.Logger
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.Flow

/**
 * 11-6 (S-3): the launcher's "読み上げの続き" shortcut. When a reader pauses or leaves a thread part way, one dynamic
 * shortcut (fixed id, replaced each time) opens that thread again; reading it to the end removes it. It opens the thread
 * through [ExternalIntentActivity] as any outside thread link, so the open mode shows it in its own way and nothing is
 * read aloud by itself. The two static shortcuts stay first.
 */
/** 12-8: the post the continue-reading shortcut opens its thread at (ふたちゃ mode). */
internal const val EXTRA_READ_ALOUD_POST_ID = "com.valoser.futacha.extra.READ_ALOUD_POST_ID"

/** The continue-reading post an intent carries, or null when it carries none that is acceptable. */
internal fun readAloudPostIdOf(intent: Intent): String? =
    readAloudContinuePostIdOrNull(runCatching { intent.getStringExtra(EXTRA_READ_ALOUD_POST_ID) }.getOrNull())

internal object ReadAloudContinueShortcuts {
    private const val SHORTCUT_ID = "continue-reading"
    private const val TAG = "ReadAloudContinue"
    private val tracker = ReadAloudContinueShortcutTracker()
    private val worker = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "read-aloud-shortcut").apply { isDaemon = true } }
    @Volatile private var installed = false

    /**
     * Whether the thread's title must stay off the launcher: with the app lock on, the title of what was read would
     * be readable from the launcher's long-press menu while the app itself is locked (Phase 11 audit).
     */
    @Volatile private var titleHidden = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        ReadAloudMediaControl.addListener {
            // The state as it is now; what the launcher shows is read on the worker, in the order of the changes.
            val current = ReadAloudMediaControl.current()
            worker.execute {
                val action = runCatching {
                    val installed = installedShortcut(appContext)
                    tracker.onChange(current, installed?.intent?.dataString, installed?.intent?.let(::readAloudPostIdOf))
                }
                    .getOrDefault(ReadAloudContinueShortcutAction.None)
                if (action != ReadAloudContinueShortcutAction.None) apply(appContext, action)
            }
        }
    }

    /** The app lock was set or cleared. A shortcut already on the launcher loses (or keeps) its title accordingly. */
    fun setTitleHidden(context: Context, hidden: Boolean) {
        if (titleHidden == hidden) return
        titleHidden = hidden
        if (!hidden) return
        val appContext = context.applicationContext
        worker.execute {
            val _ = runCatching {
                val intent = installedShortcut(appContext)?.intent ?: return@runCatching
                val url = intent.dataString ?: return@runCatching
                val show = ReadAloudContinueShortcutAction.Show(url, "", readAloudPostIdOf(intent))
                ShortcutManagerCompat.pushDynamicShortcut(appContext, shortcut(appContext, show))
            }
        }
    }

    /**
     * 12-8: a thread that leaves every mode's history ([com.valoser.futacha.shared.state.ThreadHistoryPresence]) loses
     * its shortcut: clearing the history leaves no way back to what was read on the launcher. A thread still in
     * another mode's history keeps it. Collects until cancelled.
     */
    suspend fun followHistory(context: Context, leftEveryHistory: Flow<Set<String>>) {
        val appContext = context.applicationContext
        leftEveryHistory.collect { left ->
            // On the worker, in order with the reader's changes, and against what the launcher shows then.
            worker.execute { removeIfLeft(appContext, left) }
        }
    }

    internal fun removeIfLeft(context: Context, left: Set<String>) {
        // P12-18: a thread being read (or paused) when it left the history: stopping or leaving it must not show it again.
        tracker.forget(left)
        val url = runCatching { installedUrl(context) }.getOrNull() ?: return
        if (threadHistoryKey(url) in left) apply(context, ReadAloudContinueShortcutAction.Remove)
    }

    private fun installedShortcut(context: Context): ShortcutInfoCompat? =
        ShortcutManagerCompat.getDynamicShortcuts(context).firstOrNull { it.id == SHORTCUT_ID }

    /** The thread the launcher's shortcut opens now, or null when there is none. */
    private fun installedUrl(context: Context): String? = installedShortcut(context)?.intent?.dataString

    private fun apply(context: Context, action: ReadAloudContinueShortcutAction) {
        runCatching {
            when (action) {
                is ReadAloudContinueShortcutAction.Show -> ShortcutManagerCompat.pushDynamicShortcut(context, shortcut(context, action))
                ReadAloudContinueShortcutAction.Remove -> ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(SHORTCUT_ID))
                ReadAloudContinueShortcutAction.None -> Unit
            }
        }.onFailure { Logger.w(TAG, "Could not update the continue-reading shortcut: ${it::class.simpleName}") }
    }

    internal fun shortcut(context: Context, show: ReadAloudContinueShortcutAction.Show): ShortcutInfoCompat {
        val intent = Intent(Intent.ACTION_VIEW, show.threadUrl.toUri()).setClass(context, ExternalIntentActivity::class.java)
        // 12-8: the post being read; the ふたちゃ mode opens the thread at it, the frozen modes read the URL alone.
        readAloudContinuePostIdOrNull(show.postId)?.let { intent.putExtra(EXTRA_READ_ALOUD_POST_ID, it) }
        val title = show.title.takeUnless { titleHidden }.orEmpty().ifBlank { "読み上げの続き" }
        return ShortcutInfoCompat.Builder(context, SHORTCUT_ID)
            .setShortLabel("読み上げの続き")
            .setLongLabel(title.take(LONG_LABEL_MAX_CHARS))
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_saved))
            .setIntent(intent)
            // After the static 新着 and 保存済み.
            .setRank(2)
            .build()
    }

    private const val LONG_LABEL_MAX_CHARS = 25
}
