package com.valoser.futacha.wear.live

import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit 73: the phone sends at most 8 matches, so 8 means "8 or more" on the watch. */
class WatchAlertTitleTest {
    @Test fun titlesForOneSomeAndTheFullList() {
        assertEquals("監視ワードに一致", watchAlertTitle(1))
        assertEquals("監視ワードに 3 件一致", watchAlertTitle(3))
        assertEquals("監視ワードに 8 件以上一致", watchAlertTitle(8))
    }

    // 11-9 (audit 73): a phone that sends the total gets it shown, even with fewer matches in the list.
    @Test fun aSentTotalIsShown() {
        assertEquals("監視ワードに 163 件一致", watchAlertTitle(8, total = 163))
        assertEquals("監視ワードに 12 件一致", watchAlertTitle(3, total = 12))
        assertEquals("監視ワードに一致", watchAlertTitle(1, total = 1))
    }
}
