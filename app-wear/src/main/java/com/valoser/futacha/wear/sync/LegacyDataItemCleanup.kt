package com.valoser.futacha.wear.sync

import androidx.core.content.edit
import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.Wearable
import com.valoser.futacha.shared.watch.WATCH_COMMAND_PATH
import com.valoser.futacha.shared.watch.WATCH_REQUEST_SNAPSHOT_PATH

/** The DataItems an older watch build queued while disconnected; the phone no longer reads them. */
internal val LEGACY_WATCH_DATA_ITEM_PATHS = listOf(WATCH_COMMAND_PATH, WATCH_REQUEST_SNAPSHOT_PATH)

/**
 * Deletes, once, the command and snapshot-request DataItems this watch put before Phase 9 (9-1).
 * They are harmless (the new phone ignores them) but would otherwise sit in the Data Layer for good.
 */
internal object LegacyDataItemCleanup {
    private const val TAG = "LegacyDataItemCleanup"
    private const val PREFS = "futacha_wear_migration"
    private const val KEY_DONE = "legacyDataItemsDeleted"
    private const val TIMEOUT_SECONDS = 10L
    // Audit 82: one run per process at a time. An Activity re-created while the deletes wait does not start them again.
    private val single = SingleBackgroundRun { work -> Thread(work).apply { name = TAG }.start() }

    fun runOnce(context: Context) {
        val appContext = context.applicationContext
        // Audit 81: the done flag is read on this thread too, not on the main thread before the first frame.
        single.run {
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_DONE, false)) return@run
            val client = Wearable.getDataClient(appContext)
            val allDeleted = LEGACY_WATCH_DATA_ITEM_PATHS.all { path ->
                runCatching {
                    val uri = Uri.Builder().scheme("wear").path(path).build()
                    Tasks.await(client.deleteDataItems(uri, DataClient.FILTER_LITERAL), TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                }.onFailure { Log.w(TAG, "Failed to delete the old $path items", it) }.isSuccess
            }
            if (allDeleted) prefs.edit { putBoolean(KEY_DONE, true) }
        }
    }
}

/**
 * Runs [run]'s work on [start] unless an earlier run is still going; that run is shared. Once a run ends (also by
 * failing), the next call starts a new one.
 */
internal class SingleBackgroundRun(private val start: (Runnable) -> Unit) {
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True when a new run was started. */
    fun run(work: () -> Unit): Boolean {
        if (!running.compareAndSet(false, true)) return false
        try {
            start(Runnable { try { work() } finally { running.set(false) } })
        } catch (error: Throwable) {
            running.set(false)
            throw error
        }
        return true
    }
}
