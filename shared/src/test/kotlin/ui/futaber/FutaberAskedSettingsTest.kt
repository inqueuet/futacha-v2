package com.valoser.futacha.shared.ui.futaber

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A setting a post is sent with counts from the moment it is asked for, whatever its write does and however late. */
@OptIn(ExperimentalCoroutinesApi::class)
class FutaberAskedSettingsTest {
    @Test fun theAskedValueCountsAtOnceAndTheStoredOneAgainAfterTheEnd() {
        val settings = FutaberAskedSettings()
        for (key in FUTABER_POST_SETTING_KEYS + FUTABER_ASKED_DELETE_KEY) {
            assertEquals("old", settings.value(key, "old"))
            val asked = settings.ask(key, "")
            assertEquals("", settings.value(key, "old"), "$key: cleared is an answer too")
            asked.end()
            assertEquals("old", settings.value(key, "old"), "$key: a write that failed leaves the stored value")
        }
    }

    @Test fun theEndOfAnOlderAskNeverEndsTheNewerOne() {
        val settings = FutaberAskedSettings()
        val first = settings.ask("name", "a")
        val second = settings.ask("name", "ab")
        first.end()
        assertEquals("ab", settings.value("name", "old"))
        second.end()
        first.end()
        assertEquals("old", settings.value("name", "old"))
    }

    @Test fun itSettlesOnceTheStoredValueIsSeenAndNeverWaitsForever() = runTest {
        val settings = FutaberAskedSettings()
        val stored = mutableStateOf("old")
        val seen = launch { settings.settle(settings.ask("name", "new")) { stored.value } }
        runCurrent()
        assertFalse(seen.isCompleted)
        stored.value = "new"
        Snapshot.sendApplyNotifications()
        runCurrent()
        assertTrue(seen.isCompleted)
        val changedSince = launch { settings.settle(settings.ask("name", "never shown")) { stored.value } }
        advanceTimeBy(FUTABER_ASKED_SHOWN_WAIT_MS + 1)
        runCurrent()
        assertTrue(changedSince.isCompleted)
    }
}
