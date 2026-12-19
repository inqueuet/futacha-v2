package com.valoser.futacha.memory

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.WatchAlertNotifier
import com.valoser.futacha.shared.state.CatalogWatchAlertMatch
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 14 stage 3 (design 5, 12-B5): the watch alert reads whether the app lock is set with `runBlocking` (at most
 * 2 s). Recorded: the first read in the process, the reads after it, and the time of one alert carrying 8 matches (a
 * run posts one alert for all of its matches, so it reads once). The design fixes it when the reads repeat per alert
 * or add up to more than 100 ms. Logged as `MEASURE|12-B5|...`; runs only with `-e futacha.measure true`.
 */
@RunWith(AndroidJUnit4::class)
class WatchAlertLockReadMeasureInstrumentedTest {
    @Test fun lockReadTimes() {
        assumeTrue("run with -e futacha.measure true", InstrumentationRegistry.getArguments().getString("futacha.measure") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun millis(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e6 }
        val plain = WatchAlertNotifier(context) // its default check reads the lock as the worker's alerts do
        val first = millis { val _ = plain.hidesDetails() }
        val next = (1..8).map { millis { val _ = plain.hidesDetails() } }
        val matches = (1..8).map { CatalogWatchAlertMatch("$it", "b", "may/b", "https://may.2chan.net/b/", "スレ $it", "", 1, 0L) }
        var reads = 0
        val counting = WatchAlertNotifier(context) { reads++; plain.hidesDetails() }
        val alert = millis { val _ = kotlinx.coroutines.runBlocking { counting.notifyMatches(matches) } }
        val line = "MEASURE|12-B5|first=%.2fms|next8=%s|next8sum=%.2fms|alert8=%.2fms|readsPerAlert=%d".format(
            first, next.joinToString(",") { "%.2f".format(it) }, next.sum(), alert, reads)
        Log.i("MEASURE", line)
        println(line)
    }
}
