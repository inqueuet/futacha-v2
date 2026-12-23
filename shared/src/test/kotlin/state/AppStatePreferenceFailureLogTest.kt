package com.valoser.futacha.shared.state

import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Audit 2026-12-08 G26 / S03-04: a failed simple-preference write logged its value, so the app lock's PBKDF2 hash and
 * the delete key went to logcat and error_log.txt. Only the setting's name is logged now.
 */
@RunWith(RobolectricTestRunner::class)
class AppStatePreferenceFailureLogTest {
    @Test fun aFailedWriteLogsTheNameNotTheValue() = runBlocking {
        val storage = object : BaseInMemoryPlatformStateStorage() {
            override suspend fun updateLastUsedDeleteKey(value: String) = throw IllegalStateException("disk full")
        }
        val store = AppStateStore(storage)
        ShadowLog.clear()
        assertFalse(store.setLastUsedDeleteKey("dk5ecret"), "the failure is told to the caller")
        val logged = ShadowLog.getLogs().joinToString("\n") { it.msg.orEmpty() }
        assertTrue("last used delete key" in logged, logged)
        assertFalse("dk5ecret" in logged, logged)
    }
}
