package com.valoser.futacha.wear.complication

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import com.valoser.futacha.wear.sync.WatchUnreadSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnreadComplicationRobolectricTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun texts() {
        assertNull(unreadComplicationText(WatchUnreadSummary.NoData))
        assertEquals("0", unreadComplicationText(WatchUnreadSummary.Count(0, stale = false)))
        assertEquals("12", unreadComplicationText(WatchUnreadSummary.Count(12, stale = false)))
        assertEquals("12?", unreadComplicationText(WatchUnreadSummary.Count(12, stale = true)))
    }

    @Test
    fun noSnapshotIsNoData() {
        assertEquals(
            ComplicationType.NO_DATA,
            buildUnreadComplication(context, WatchUnreadSummary.NoData, null).type
        )
    }

    @Test
    fun aCountIsShortTextWithAnIcon() {
        val data = buildUnreadComplication(context, WatchUnreadSummary.Count(4, stale = false), null)
            as ShortTextComplicationData
        assertEquals("4", data.text.getTextAt(context.resources, java.time.Instant.EPOCH).toString())
        assertNotNull(data.monochromaticImage)
    }

    /** Audit D21: TalkBack reads a stale count as possibly old, not as "12?". */
    @Test
    fun theSpokenTextSaysTheCountAndWhetherItMayBeOld() {
        assertNull(unreadComplicationDescription(WatchUnreadSummary.NoData))
        assertEquals("futacha 新着 12件", unreadComplicationDescription(WatchUnreadSummary.Count(12, stale = false)))
        assertEquals(
            "futacha 新着 12件（同期が古い可能性があります）",
            unreadComplicationDescription(WatchUnreadSummary.Count(12, stale = true))
        )
        val data = buildUnreadComplication(context, WatchUnreadSummary.Count(12, stale = true), null) as ShortTextComplicationData
        assertEquals(
            "futacha 新着 12件（同期が古い可能性があります）",
            data.contentDescription!!.getTextAt(context.resources, java.time.Instant.EPOCH).toString()
        )
        assertEquals("12?", data.text.getTextAt(context.resources, java.time.Instant.EPOCH).toString())
    }
}
