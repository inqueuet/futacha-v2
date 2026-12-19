package com.valoser.futacha.shared.service

import android.app.PendingIntent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

/** Each save's cancel button cancels that save, also when two saves' ids have the same hash (the request code). */
@RunWith(RobolectricTestRunner::class)
class ThreadSaveCancelIntentTest {
    @Test fun twoSavesWithTheSameHashKeepTheirOwnCancel() {
        val context = RuntimeEnvironment.getApplication()
        val first = "save-Aa"
        val second = "save-BB"
        assertEquals(first.hashCode(), second.hashCode(), "the ids collide as request codes")
        val a = threadSaveCancelIntent(context, first)
        val b = threadSaveCancelIntent(context, second)
        assertFalse(a.filterEquals(b), "the system would treat the two as one intent")
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pa = PendingIntent.getService(context, first.hashCode(), a, flags)
        val pb = PendingIntent.getService(context, second.hashCode(), b, flags)
        assertNotEquals(pa, pb)
        assertEquals(first, a.getStringExtra(AndroidThreadSaveForegroundService.EXTRA_SESSION_ID))
        assertEquals(AndroidThreadSaveForegroundService.ACTION_CANCEL, a.action)
    }
}
