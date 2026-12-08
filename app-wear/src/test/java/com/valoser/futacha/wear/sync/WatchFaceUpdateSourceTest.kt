package com.valoser.futacha.wear.sync

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Audit 24: a read-aloud-only change asked the tile and the unread complication to update, waking the watch face
// though the count and its freshness were the same.
class WatchFaceUpdateSourceTest {
    private val source = listOf(
        "src/main/java/com/valoser/futacha/wear/sync/WatchSnapshotStore.kt",
        "app-wear/src/main/java/com/valoser/futacha/wear/sync/WatchSnapshotStore.kt"
    ).map(::File).first { it.isFile }.readText()

    @Test fun aReadAloudOnlyChangeDoesNotAskTheComplication() {
        assertTrue(source.contains("requestTileUpdateIfAllowed(context.applicationContext, unreadSummaryMayChange = !readAloudOnly)"))
        val request = source.substring(source.indexOf("private fun requestTileUpdateIfAllowed("))
        val complication = request.indexOf("ComplicationDataSourceUpdateRequester.create(")
        val owed = request.indexOf("if (!complicationUpdateOwed.getAndSet(false)) return")
        assertTrue(owed in 0 until complication)
        // A trailing request carries what was owed, it does not add to it.
        assertTrue(request.contains("requestTileUpdateIfAllowed(appContext, unreadSummaryMayChange = false)"))
    }
}
