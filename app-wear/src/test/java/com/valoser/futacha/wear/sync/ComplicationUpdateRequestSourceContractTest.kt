package com.valoser.futacha.wear.sync

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 9-3: the unread complication is pushed on every saved snapshot and every thread read on the watch,
 * on the tile's 60-second spacing. Audit 1: with no new snapshot nothing would push, so "N" never
 * turned into "N?"; a modest update period (at most half the stale age) lets it age.
 * (The requester needs the system's complication service, so the source is checked.)
 */
class ComplicationUpdateRequestSourceContractTest {
    @Test
    fun theTileRequestAlsoRequestsTheComplication() {
        val file = File("src/main/java/com/valoser/futacha/wear/sync/WatchSnapshotStore.kt")
        assertTrue("source not found from ${File(".").absolutePath}", file.isFile)
        val source = file.readText()
        val start = source.indexOf("private fun requestTileUpdateIfAllowed(")
        assertTrue(start >= 0)
        val body = source.substring(start)
        val tile = body.indexOf(".requestUpdate(FutachaTileService::class.java)")
        val complication = body.indexOf("UnreadComplicationService::class.java")
        assertTrue("tile request missing", tile >= 0)
        assertTrue("complication request must follow the throttled tile request", complication > tile)
        assertTrue(body.contains(".requestUpdateAll()"))
        // Both save paths go through the throttled request.
        assertTrue(source.substringAfter("private suspend fun saveLocked(").contains("requestTileUpdateIfAllowed("))
        assertTrue(source.substringAfter("suspend fun markThreadRead(").contains("requestTileUpdateIfAllowed("))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val period = Regex("""UPDATE_PERIOD_SECONDS"\s*android:value="(\d+)"""").find(manifest)
            ?.groupValues?.get(1)?.toLong()
        assertTrue("update period missing", period != null)
        assertTrue("period $period must let \"N\" become \"N?\"", period!! in 1..(com.valoser.futacha.shared.watch.WATCH_SNAPSHOT_STALE_AGE_MILLIS / 2_000L))
    }
}
