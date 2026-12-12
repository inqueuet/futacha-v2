package com.valoser.futacha.shared.state

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A delete key typed letter by letter is saved once per letter; the last letter's value is the one kept. The writes
 * used to start on any IO thread, so an older, shorter key could be written last.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreferenceWriteOrderTest {
    @Test
    fun theDeleteKeyTypedLastIsTheOneKept() = runBlocking {
        val storage = createPlatformStateStorage(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        repeat(100) { round ->
            // Started on this one thread, one letter after another.
            val jobs = (1..6).map { length -> launch { storage.updateLastUsedDeleteKey("k$round".padEnd(length + 4, 'x')) } }
            jobs.forEach { it.join() }
            assertEquals("k$round".padEnd(10, 'x'), storage.lastUsedDeleteKey.first(), "round $round")
        }
    }
}
