package com.valoser.futacha.wear.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Audit 84: a connected-nodes answer for an older reachability notice, arriving after a newer notice, set or cleared
// "missing since" with the older reachability; a failed first lookup could also write "not reachable" after a newer
// notice said otherwise.
class LatestOnlyTest {
    @Test fun anAnswerToAnOlderRequestIsNotCurrent() {
        val notices = LatestOnly()
        val beforeFirstLookup = notices.current()
        val older = notices.begin()
        val newer = notices.begin()
        assertFalse(notices.isCurrent(older))
        assertTrue(notices.isCurrent(newer))
        assertFalse("the first lookup is older than the notices", notices.isCurrent(beforeFirstLookup))
    }

    // The notices are kept by the watch's runs (PhoneWatchRuns), so an answer of a run that ended is not current either.
    @Test fun theWatchAppliesOnlyTheLatestAnswer() {
        val source = listOf("src/main/java/com/valoser/futacha/wear/WearViewModel.kt", "app-wear/src/main/java/com/valoser/futacha/wear/WearViewModel.kt")
            .map(::File).first { it.isFile }.readText()
        assertTrue(source.contains("if (phoneWatchRuns.isCurrentNotice(run, notice)) onConnectedNodes(nodes.isNotEmpty(), reachable)"))
        assertTrue(source.contains("if (phoneWatchRuns.isCurrentNotice(run, notice)) _peer.update { it.copy(hasConnectedNode = false) }"))
        // The first lookup is taken with its run, registration and notice all current (PhoneWatchRunsTest sweeps the orders).
        assertTrue(source.contains("if (phoneWatchRuns.takesFirstLookup(subscription)) onPhoneNodes(info.nodes)"))
        assertTrue(source.contains("if (!phoneWatchRuns.firstLookupFailed(subscription)) return@addOnFailureListener"))
    }
}
