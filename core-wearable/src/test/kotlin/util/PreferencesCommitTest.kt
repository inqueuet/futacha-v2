package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.testing.SplitPreferences
import com.valoser.futacha.shared.testing.SplitPreferences.Outcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class PreferencesCommitTest {
    @Test fun aFailedCommitIsNotWrittenThoughTheMemoryShowsItsValue() {
        val prefs = SplitPreferences { Outcome.FAIL }
        assertIs<PreferencesCommit.NotWritten>(prefs.commitEdits { putString("k", "new") })
        // The trap the part names: the memory shows the new value, the disk does not have it.
        assertEquals("new", prefs.getString("k", null))
        prefs.restart()
        assertNull(prefs.getString("k", null))
    }

    @Test fun aLostAnswerIsNotWrittenEither() {
        val prefs = SplitPreferences { Outcome.LOST }
        assertIs<PreferencesCommit.NotWritten>(prefs.commitEdits { putString("k", "v") })
    }

    @Test fun theHeldValuesReachTheDiskWithTheNextCommit() {
        val prefs = SplitPreferences { if (it == 0) Outcome.FAIL else Outcome.WRITE }
        assertIs<PreferencesCommit.NotWritten>(prefs.commitEdits { putString("k", "new") })
        assertEquals(PreferencesCommit.Written, prefs.writeHeldValues())
        prefs.restart()
        assertEquals("new", prefs.getString("k", null))
    }

    @Test fun aThrowingEditorIsNotWrittenAndNeverThrows() {
        val prefs = SplitPreferences()
        val result = prefs.commitEdits { error("broken editor") }
        assertIs<PreferencesCommit.NotWritten>(result)
        assertEquals("broken editor", result.cause?.message)
    }

    /** The fake itself: each outcome is made and counted (a fake that cannot fail lets a sweep pass having tried nothing). */
    @Test fun theFakeMakesEveryOutcomeAndCountsIt() {
        val outcomes = Outcome.entries
        val prefs = SplitPreferences { outcomes[it % outcomes.size] }
        repeat(outcomes.size) { index -> val _ = prefs.commitEdits { putInt("n", index) } }
        assertEquals(outcomes.associateWith { 1 }, prefs.made.toMap())
        // WRITE then FAIL then LOST: the disk has the LOST commit's value (written, answer lost), the memory too.
        assertEquals(2, prefs.onDisk()["n"])
    }
}
