package com.valoser.futacha

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valoser.futacha.shared.classic.ftutter.ftutterRegexIsTooSlow
import com.valoser.futacha.shared.classic.ftutter.ngSearchRegexOrNull
import com.valoser.futacha.shared.util.ThreadWorkTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds

/**
 * On a phone with every core busy, ordinary NG expressions are still used. Measured by the clock, 21 of 440 tries under
 * this load took an ordinary one for slow, and it was not used until the app ended.
 */
@RunWith(AndroidJUnit4::class)
class NgRegexBusyPhoneInstrumentedTest {
    @Test fun ordinaryExpressionsAreNotSlowWhileThePhoneIsBusy() {
        val patterns = listOf("(無断)?転載", "https?://.*\\.(com|net)", "[0-9]{4,}円", ".*広告.*", "w+$", (1..60).joinToString("|") { "単語$it" })
        val stop = AtomicBoolean(false)
        val load = List(24) { thread { while (!stop.get()) { val _ = ByteArray(200_000).also { it.fill(1) } } } }
        try {
            val refused = patterns.associateWith { pattern -> (1..20).count { ftutterRegexIsTooSlow(ngSearchRegexOrNull(pattern)!!, pattern) } }
            assertEquals(patterns.associateWith { 0 }, refused)
            // A pattern slow by itself is found all the same.
            assertTrue(ftutterRegexIsTooSlow(Regex("([a-c]+[b-d]+)+e"), "([a-c]+[b-d]+)+e"))
        } finally {
            stop.set(true)
            load.forEach { it.join() }
        }
    }

    @Test fun onlyTheThreadsOwnWorkIsCounted() {
        val waited = ThreadWorkTime.markNow()
        Thread.sleep(300)
        assertTrue("waiting counted ${waited.elapsedNow()}", waited.elapsedNow() < 100.milliseconds)
        val worked = ThreadWorkTime.markNow()
        val until = System.nanoTime() + 300_000_000
        while (System.nanoTime() < until) Unit
        assertTrue("work counted ${worked.elapsedNow()}", worked.elapsedNow() > 20.milliseconds)
    }
}
