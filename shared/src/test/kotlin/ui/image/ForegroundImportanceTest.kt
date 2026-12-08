package com.valoser.futacha.shared.ui.image

import android.app.ActivityManager.RunningAppProcessInfo
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForegroundImportanceTest {
    @Test fun onlyForegroundAndVisibleCount() {
        assertTrue(isForegroundImportance(RunningAppProcessInfo.IMPORTANCE_FOREGROUND))
        assertTrue(isForegroundImportance(RunningAppProcessInfo.IMPORTANCE_VISIBLE))
        assertFalse(isForegroundImportance(RunningAppProcessInfo.IMPORTANCE_CACHED))
        assertFalse(isForegroundImportance(RunningAppProcessInfo.IMPORTANCE_SERVICE))
    }
}
