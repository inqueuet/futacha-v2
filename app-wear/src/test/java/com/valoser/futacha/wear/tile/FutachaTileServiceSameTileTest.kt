package com.valoser.futacha.wear.tile

import android.os.Looper
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import com.google.common.util.concurrent.ListenableFuture
import com.valoser.futacha.wear.sync.WatchClockOffsetStore
import com.valoser.futacha.wear.sync.WatchSnapshotStore
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Phase 14 stage 4 (11-S3): the tile Material3TileService gives is the one the screenshots draw (WearTileScreenshotTest
 * builds it with materialScope(context, device)). Equal layout protos render the same image.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FutachaTileServiceSameTileTest {
    private val device = DeviceParametersBuilders.DeviceParameters.Builder()
        .setScreenWidthDp(192).setScreenHeightDp(192).setScreenDensity(2f)
        .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND).build()

    @Suppress("UNCHECKED_CAST")
    private fun <T> callProtected(service: Any, name: String, request: Any): ListenableFuture<T> {
        val method = generateSequence(service.javaClass as Class<*>) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .first { it.name == name && it.parameterCount == 1 && it.parameterTypes[0].isInstance(request) }
        method.isAccessible = true
        return method.invoke(service, request) as ListenableFuture<T>
    }

    private fun <T> ListenableFuture<T>.awaitOnMain(): T {
        val until = System.currentTimeMillis() + 10_000
        while (!isDone && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        return get(1, TimeUnit.SECONDS)
    }

    @Test
    fun theServiceGivesTheTileTheScreenshotsDraw() {
        val service = Robolectric.buildService(FutachaTileService::class.java).create().get()
        val request = RequestBuilders.TileRequest.Builder().setDeviceConfiguration(device).build()
        val tile = callProtected<Tile>(service, "onTileRequest", request).awaitOnMain()
        // The read fails here, so the service draws the in-memory snapshot (one an earlier test in this JVM may have left).
        val expected = buildFutachaTile(
            service, device, WatchSnapshotStore.observe().value, WatchClockOffsetStore.phoneNowMillis(service)
        )
        fun layoutBytes(of: Tile): List<Byte> = of.tileTimeline!!.timelineEntries.single().layout!!.toByteArray().toList()
        assertEquals(layoutBytes(expected), layoutBytes(tile))
        assertEquals(TILE_RESOURCES_VERSION, tile.resourcesVersion)
        // Built a moment apart, so the interval to the next refresh may differ by that moment.
        assertEquals(expected.freshnessIntervalMillis.toDouble(), tile.freshnessIntervalMillis.toDouble(), 5_000.0)

        val resources = callProtected<ResourceBuilders.Resources>(
            service, "onTileResourcesRequest",
            RequestBuilders.ResourcesRequest.Builder().setVersion(TILE_RESOURCES_VERSION).build()
        ).awaitOnMain()
        assertEquals(TILE_RESOURCES_VERSION, resources.version)
    }
}
