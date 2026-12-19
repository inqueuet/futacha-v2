package com.valoser.futacha

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
import kotlinx.coroutines.runBlocking

/**
 * Phase 12, 12-1 (journey 8): posts one watch-word match through the real [WatchAlertNotifier], as the background
 * refresh does after a catalog matched. `--es boardUrl https://img.2chan.net/b/` gives the match a 2chan board. Only in the benchmarkRelease build (this source set and its manifest): the
 * shipping release has neither the class nor the receiver. The match is the tutorial thread, so nothing is fetched.
 */
class BenchmarkWatchAlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val pending = goAsync()
        // The alert's id is kept on disk before it is used, so the post is a suspending call: off the receiver's thread.
        Thread {
            pending.resultCode = if (post(context, intent)) Activity.RESULT_OK else Activity.RESULT_CANCELED
            pending.finish()
        }.start()
    }

    private fun post(context: Context, intent: Intent): Boolean =
        runCatching {
            runBlocking { WatchAlertNotifier(context).notifyMatches(
                listOf(
                    CatalogWatchAlertMatch(
                        threadId = "1364612020",
                        boardId = "t",
                        boardName = "チュートリアル＠ふたちゃ",
                        // 12-3: a 2chan board URL makes the one match open its thread when tapped.
                        boardUrl = intent.getStringExtra(EXTRA_BOARD_URL) ?: "https://www.example.com/t/futaba.php",
                        title = "チュートリアル",
                        titleImageUrl = "",
                        replyCount = 20,
                        detectedAtEpochMillis = System.currentTimeMillis()
                    )
                )
            ) }
        }.onFailure { Log.e(TAG, "Failed to post the benchmark watch alert", it) }.getOrDefault(false)

    private companion object {
        const val TAG = "BenchmarkWatchAlert"
        const val ACTION = "com.valoser.futacha.action.POST_BENCHMARK_WATCH_ALERT"
        const val EXTRA_BOARD_URL = "boardUrl"
    }
}
