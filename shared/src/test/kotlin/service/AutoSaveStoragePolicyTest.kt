package com.valoser.futacha.shared.service

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoSaveStoragePolicyTest {
    @AfterTest fun reset() = AutoSaveStoragePolicy.installProbeForTest(null)

    @Test fun unknownSpaceIsNotLow() {
        assertFalse(AutoSaveStoragePolicy.isLow(null))
        AutoSaveStoragePolicy.installProbeForTest(null)
        assertFalse(AutoSaveStoragePolicy.isStorageLow())
        AutoSaveStoragePolicy.installProbeForTest { error("boom") }
        assertFalse(AutoSaveStoragePolicy.isStorageLow())
    }

    @Test fun thresholdIs500Mb() {
        assertTrue(AutoSaveStoragePolicy.isLow(AutoSaveStoragePolicy.MIN_FREE_BYTES - 1))
        assertFalse(AutoSaveStoragePolicy.isLow(AutoSaveStoragePolicy.MIN_FREE_BYTES))
        AutoSaveStoragePolicy.installProbeForTest { 10L }
        assertTrue(AutoSaveStoragePolicy.isStorageLow())
    }
}
