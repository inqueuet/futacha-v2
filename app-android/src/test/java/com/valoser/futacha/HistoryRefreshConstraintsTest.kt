package com.valoser.futacha

import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryRefreshConstraintsTest {
    @Test fun wifiOnlySettingsBecomeAnUnmeteredConstraint() {
        assertEquals(NetworkType.UNMETERED, HistoryRefreshWorker.constraintsFor(unmeteredOnly = true).requiredNetworkType)
        assertEquals(NetworkType.CONNECTED, HistoryRefreshWorker.constraintsFor(unmeteredOnly = false).requiredNetworkType)
    }
}
