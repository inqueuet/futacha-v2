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

    /** 2026-12-15: the face's short text has room for a few characters; the number read aloud stays whole. */
    @Test
    fun aCountPastNineHundredNinetyNineIsShownCutAndSaidWhole() {
        assertEquals("999", unreadComplicationText(WatchUnreadSummary.Count(999, stale = false)))
        assertEquals("999+", unreadComplicationText(WatchUnreadSummary.Count(1000, stale = false)))
        assertEquals("999+?", unreadComplicationText(WatchUnreadSummary.Count(12_345, stale = true)))
        assertEquals("futacha 新着 12345件", unreadComplicationDescription(WatchUnreadSummary.Count(12_345, stale = false)))
    }

    /** A snapshot with one thread of [unread] new replies (the store counts them again with its own baselines). */
    private fun snapshot(generatedAt: Long, unread: Int) = com.valoser.futacha.shared.watch.WatchSnapshot(
        generatedAtMillis = generatedAt,
        boards = listOf(com.valoser.futacha.shared.watch.WatchBoard("may-b", "may/b", "二次元", "https://may.2chan.net/b/", false)),
        threads = listOf(com.valoser.futacha.shared.watch.WatchThreadSummary(
            "123", "may-b", "may/b", "https://may.2chan.net/b/", "スレ", null, 8 + unread, 8, unread, 0L, false, emptyList(), null,
        )),
        watchWords = emptyList(), unreadTotal = unread, watchMatchTotal = 0,
    )

    private fun request() = androidx.wear.watchface.complications.datasource.ComplicationRequest(1, ComplicationType.SHORT_TEXT, false)

    private fun shownText(data: androidx.wear.watchface.complications.data.ComplicationData?) =
        (data as ShortTextComplicationData).text.getTextAt(context.resources, java.time.Instant.EPOCH).toString()

    /**
     * 2026-12-15: the complication runs on the main thread, and read the clock offset's file there (after its time
     * limit). Every file is opened off it now, and a read that does not come in time shows the count as possibly old.
     */
    @Test
    fun theComplicationOpensNoFileOnTheMainThread() = kotlinx.coroutines.runBlocking {
        val opened = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val main = Thread.currentThread()
        try {
            com.valoser.futacha.wear.sync.WatchPreferences.forTest = { name ->
                opened += Thread.currentThread()
                context.getSharedPreferences(name, Context.MODE_PRIVATE)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                assertEquals(true, com.valoser.futacha.wear.sync.WatchSnapshotStore.save(context, snapshot(System.currentTimeMillis(), 7)))
            }
            com.valoser.futacha.wear.sync.WatchClockOffsetStore.forgetForTest()
            opened.clear()
            val service = org.robolectric.Robolectric.setupService(UnreadComplicationService::class.java)
            assertEquals(main, Thread.currentThread())
            val count = com.valoser.futacha.wear.sync.WatchSnapshotStore.observe().value!!.unreadTotal
            assertEquals("$count", shownText(service.onComplicationRequest(request())))
            org.junit.Assert.assertTrue("files were opened", opened.isNotEmpty())
            org.junit.Assert.assertTrue("opened on the main thread", opened.none { it === main })
        } finally {
            com.valoser.futacha.wear.sync.WatchPreferences.forTest = null
        }
    }

    @Test
    fun aClockReadThatMissesTheLimitShowsTheCountAsPossiblyOld() = kotlinx.coroutines.runBlocking {
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                assertEquals(true, com.valoser.futacha.wear.sync.WatchSnapshotStore.save(context, snapshot(System.currentTimeMillis() + 1, 5)))
            }
            com.valoser.futacha.wear.sync.WatchClockOffsetStore.forgetForTest()
            com.valoser.futacha.wear.sync.WatchPreferences.forTest = { name ->
                if (name == "futacha_watch_clock") Thread.sleep(2_500L) // past the 1.5-second limit
                context.getSharedPreferences(name, Context.MODE_PRIVATE)
            }
            val service = org.robolectric.Robolectric.setupService(UnreadComplicationService::class.java)
            val count = com.valoser.futacha.wear.sync.WatchSnapshotStore.observe().value!!.unreadTotal
            assertEquals("$count?", shownText(service.onComplicationRequest(request())))
        } finally {
            com.valoser.futacha.wear.sync.WatchPreferences.forTest = null
        }
    }
}
