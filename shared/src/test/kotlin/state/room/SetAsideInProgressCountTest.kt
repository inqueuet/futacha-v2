package com.valoser.futacha.shared.state.room

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Gemini 12-07 Low (R-3): two set-asides of one file overlapping; the first to finish left the other unmarked.
class SetAsideInProgressCountTest {
    @Test fun theMarkStaysUntilTheLastSetAsideOfAFileFinishes() {
        val file = File(System.getProperty("java.io.tmpdir"), "set-aside-count-${System.nanoTime()}.db")
        SetAsideInProgress.during(file.path) {
            SetAsideInProgress.during(file.path) { assertTrue(SetAsideInProgress.contains(file)) }
            assertTrue(SetAsideInProgress.contains(file), "the outer set-aside is still running")
        }
        assertFalse(SetAsideInProgress.contains(file))
    }
}
