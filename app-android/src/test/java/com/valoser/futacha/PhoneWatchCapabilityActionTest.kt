package com.valoser.futacha

import com.valoser.futacha.shared.watch.WATCH_WATCH_CAPABILITY
import org.junit.Assert.assertEquals
import org.junit.Test

// Audit 20 / D02: an empty capability was ignored, so after the watch went away every history change still loaded up
// to eight threads' metadata, encoded the snapshot and wrote an urgent DataItem.
class PhoneWatchCapabilityActionTest {
    @Test fun theLastWatchGoingAwayStopsTheSync() {
        assertEquals(PhoneWatchCapabilityAction.Stop, phoneWatchCapabilityAction(WATCH_WATCH_CAPABILITY, noNodes = true))
        assertEquals(PhoneWatchCapabilityAction.Start, phoneWatchCapabilityAction(WATCH_WATCH_CAPABILITY, noNodes = false))
        assertEquals(PhoneWatchCapabilityAction.Ignore, phoneWatchCapabilityAction("something_else", noNodes = true))
    }

    // Phase 11 audit B4: the sync stops when the watch goes, so its start is the only way back. One capability lookup
    // that timed out used to be taken for "no watch" and the collectors stayed stopped.
    @Test fun aLookupThatCouldNotTellIsAskedAgainAndAnAnswerIsFinal() = kotlinx.coroutines.test.runTest {
        var calls = 0
        org.junit.Assert.assertTrue(watchReachableForStart { if (++calls < 3) null else true })
        assertEquals(3, calls)

        calls = 0
        org.junit.Assert.assertFalse(watchReachableForStart { calls++; false })
        assertEquals(1, calls)

        calls = 0
        org.junit.Assert.assertFalse(watchReachableForStart { calls++; null })
        assertEquals(3, calls)
    }

    @Test fun aCapabilityEventStartsTheSyncWithoutASecondLookup() {
        val service = java.io.File("src/main/java/com/valoser/futacha/PhoneWatchDataLayerListenerService.kt").readText()
        val startBranch = service.substringAfter("PhoneWatchCapabilityAction.Start -> {").substringBefore("PhoneWatchCapabilityAction.Stop")
        org.junit.Assert.assertTrue(
            startBranch.contains(
                "if (isFutachaMode() && databaseOpenForWatch(deadline)) activeManagerOrNull(deadline)?.start(watchKnownReachable = true)"
            )
        )
        val manager = java.io.File("src/main/java/com/valoser/futacha/WatchSyncManager.kt").readText()
        val start = manager.substringAfter("fun start(watchKnownReachable: Boolean = false) {").substringBefore("starts.beginCheck")
        org.junit.Assert.assertTrue(start.contains("if (watchKnownReachable) {\n            startCollectors(asked)"))
    }
}
