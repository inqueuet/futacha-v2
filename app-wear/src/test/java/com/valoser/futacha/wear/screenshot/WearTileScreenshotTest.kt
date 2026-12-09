package com.valoser.futacha.wear.screenshot

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.tiles.renderer.TileRenderer
import com.github.takahirom.roborazzi.captureRoboImage
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.tile.TILE_RESOURCES_VERSION
import com.valoser.futacha.wear.tile.buildFutachaTile
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * Phase 14 stage 1 (design 3-1): the watch tile, drawn by the tile renderer as a watch draws it, on a small round
 * watch, for the same cases as the tile previews (new replies, reading aloud, stale, clock ahead, no data).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w192dp-h192dp-round-xhdpi", sdk = [35])
class WearTileScreenshotTest {
    private val previousZone = TimeZone.getDefault()
    @Before fun fixZone() = TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
    @After fun restoreZone() = TimeZone.setDefault(previousZone)

    private val now = 1_765_250_000_000L
    private val minute = 60_000L

    private fun snapshot(generatedAt: Long, readAloud: WatchReadAloudStatus? = null) = WatchSnapshot(
        generatedAtMillis = generatedAt, boards = emptyList(),
        threads = listOf(
            WatchThreadSummary("4100", "may", "二次元裏", "https://may.2chan.net/b/", "見本のスレその一 今日の天気の話", null,
                replyCount = 120, previousReplyCount = 100, newReplyCount = 20, lastVisitedEpochMillis = now,
                isWatchWordMatch = false, previewPosts = emptyList(), readAloudStatus = readAloud)
        ),
        watchWords = emptyList(), unreadTotal = 20, watchMatchTotal = 1
    )

    private fun shoot(name: String, snapshot: WatchSnapshot?) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val metrics = activity.resources.displayMetrics
        val device = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(192).setScreenHeightDp(192).setScreenDensity(metrics.density)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND).build()
        val tile = buildFutachaTile(activity, device, snapshot, now)
        val root = tile.tileTimeline!!.timelineEntries.first().layout!!.root!!
        val layout = LayoutElementBuilders.Layout.Builder().setRoot(root).build()
        val resources = ResourceBuilders.Resources.Builder().setVersion(TILE_RESOURCES_VERSION).build()
        val size = (192 * metrics.density).toInt()
        val parent = FrameLayout(activity)
        activity.setContentView(parent, FrameLayout.LayoutParams(size, size))
        val renderer = TileRenderer(activity, { it.run() }, { })
        val future = renderer.inflateAsync(layout, resources, parent)
        repeat(20) { shadowOf(android.os.Looper.getMainLooper()).idle() }
        val view: View = future.get()
        parent.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, size, size)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        view.rootView.setBackgroundColor(android.graphics.Color.BLACK)
        parent.captureRoboImage("src/test/screenshots/wear/tile-$name.png")
    }

    @Test fun newReplies() = shoot("new-replies", snapshot(now - minute))

    @Test fun readingAloud() = shoot(
        "reading-aloud",
        snapshot(now - minute, WatchReadAloudStatus("may", "https://may.2chan.net/b/", "4100",
            WatchReadAloudPlaybackState.Speaking, "410012", 12, 120, now - 5_000L))
    )

    @Test fun stale() = shoot("stale", snapshot(now - 120 * minute))
    @Test fun clockAhead() = shoot("clock-ahead", snapshot(now + 30 * minute))
    @Test fun noData() = shoot("no-data", null)
}
