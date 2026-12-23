package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A service stops itself only with the latest start id (`stopSelfResult(startId)`): a bare `stopSelf()` also ends the
 * service under a `startForegroundService` still queued, whose start then cannot call startForeground in time, and
 * Android ends the app. The save service's time-limit stop did.
 */
class ServiceStopArchitectureTest {
    @Test fun aServiceStopsOnlyWithItsLatestStartId() {
        val found = ProductionCode.files.filter { BARE.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }
        assertEquals("bare stopSelf() calls", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            override fun onTimeout(startId: Int, fgsType: Int) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        """.trimIndent()
        assertEquals(true, BARE.containsMatchIn(blankCommentsAndStrings(earlier)))
        assertEquals(false, BARE.containsMatchIn("val _ = stopSelfResult(lastStartId)"))
    }

    private companion object {
        val BARE = Regex("""(?<![\w.])stopSelf\s*\(\s*\)""")
    }
}
