package com.valoser.futacha.wear.tile

import com.valoser.futacha.shared.util.cutText
import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.Material3TileService
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchSnapshotFreshness
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.classifyWatchSnapshotFreshness
import com.valoser.futacha.shared.watch.isWatchReadAloudStatusFreshOnWatch
import com.valoser.futacha.wear.WearMainActivity
import com.valoser.futacha.wear.sync.WatchClockOffsetStore
import com.valoser.futacha.wear.sync.WatchSnapshotStore
import com.valoser.futacha.wear.sync.watchUnreadCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The tile. Phase 14 stage 4 (11-S3): Material3TileService builds the Material 3 scope from the request (the same
 * defaults as materialScope(context, device) before: dynamic colour allowed, the default scheme), and answers the
 * resources request with the asked version (the tile has no images).
 *
 * The stored snapshot is waited for at most [TILE_SNAPSHOT_LOAD_TIMEOUT_MILLIS]; when it does not come or the read
 * fails, the snapshot already in memory is drawn. The old service also answered a request still open at onDestroy
 * with the in-memory snapshot; the request now runs to its end (at most the same 1.5 s) in the library's scope, so
 * the host gets the read result instead.
 */
class FutachaTileService : Material3TileService() {
    override suspend fun MaterialScope.tileResponse(requestParams: RequestBuilders.TileRequest): Tile =
        withContext(Dispatchers.IO) {
            // The snapshot and the clock offset inside the one time limit (2026-12-15: the offset's file was read after
            // it). Not read in time: what is in memory, and the phone's time from what is known.
            val read = try {
                withTimeoutOrNull(TILE_SNAPSHOT_LOAD_TIMEOUT_MILLIS) {
                    WatchSnapshotStore.getSnapshot(applicationContext) to WatchClockOffsetStore.phoneNowMillis(applicationContext)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            buildFutachaTile(
                snapshot = read?.first ?: WatchSnapshotStore.observe().value,
                // The phone's time as far as the watch can tell; the watch clock may be off.
                nowMillis = read?.second ?: WatchClockOffsetStore.phoneNowMillisKnown()
            )
        }

    private companion object {
        private const val TILE_SNAPSHOT_LOAD_TIMEOUT_MILLIS = 1_500L
    }
}

internal const val TILE_RESOURCES_VERSION = "1"
private const val TILE_TITLE_MAX_CHARS = 24

/** The tile for [snapshot] at [nowMillis] (the phone's time); also used by the previews. */
internal fun buildFutachaTile(
    context: Context,
    deviceConfiguration: DeviceParametersBuilders.DeviceParameters,
    snapshot: WatchSnapshot?,
    nowMillis: Long
): Tile = futachaTile(snapshot, nowMillis) { mainText, latestTitle ->
    buildFutachaTileLayout(context, deviceConfiguration, mainText, latestTitle)
}

/** The same, inside a Material 3 scope (the service's). */
internal fun MaterialScope.buildFutachaTile(snapshot: WatchSnapshot?, nowMillis: Long): Tile =
    futachaTile(snapshot, nowMillis) { mainText, latestTitle -> futachaTileLayout(mainText, latestTitle) }

private inline fun futachaTile(
    snapshot: WatchSnapshot?,
    nowMillis: Long,
    layoutOf: (mainText: String, latestTitle: String) -> LayoutElementBuilders.LayoutElement
): Tile {
    val activeReadAloudThread = snapshot
        ?.threads
        ?.firstOrNull { it.freshReadAloudStatus(nowMillis) != null }
    val mainText = futachaTileMainText(snapshot, nowMillis)
    val latestTitle = (activeReadAloudThread ?: snapshot?.threads?.firstOrNull())
        ?.title
        ?.cutText(TILE_TITLE_MAX_CHARS)
        ?: "スマホと同期"
    val layout = layoutOf(mainText, latestTitle)
    return Tile.Builder()
        .setResourcesVersion(TILE_RESOURCES_VERSION)
        .setFreshnessIntervalMillis(tileFreshnessIntervalMillis(snapshot, nowMillis))
        .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout))
        .build()
}

/** The tile's large text. */
internal fun futachaTileMainText(snapshot: WatchSnapshot?, nowMillis: Long): String {
    val activeReadAloudThread = snapshot
        ?.threads
        ?.firstOrNull { it.freshReadAloudStatus(nowMillis) != null }
    return when {
        snapshot == null -> "未同期"
        activeReadAloudThread != null -> activeReadAloudThread.freshReadAloudStatus(nowMillis)
            ?.let { status ->
                "${readAloudTileStateLabel(status.state.name)}\n${status.postId?.let { "No.$it" } ?: "${status.currentIndex + 1}/${status.totalPosts}"}"
            }
            ?: "読み上げ"
        snapshot.freshness(nowMillis) == WatchSnapshotFreshness.Stale ->
            "同期古い\n${formatTileTime(snapshot.generatedAtMillis)}"
        snapshot.freshness(nowMillis) == WatchSnapshotFreshness.ClockSkew ->
            "時計ずれ\n${formatTileTime(snapshot.generatedAtMillis)}"
        else -> "新着 ${watchUnreadCount(snapshot)}\n監視 ${snapshot.watchMatchTotal}"
    }
}

private fun readAloudTileStateLabel(stateName: String): String {
    return when (stateName) {
        "Speaking" -> "読上げ中"
        "Paused" -> "一時停止"
        else -> "読み上げ"
    }
}

private fun WatchSnapshot.freshness(nowMillis: Long): WatchSnapshotFreshness =
    classifyWatchSnapshotFreshness(generatedAtMillis, nowMillis)

private fun formatTileTime(epochMillis: Long): String {
    if (epochMillis <= 0) return "--:--"
    val date = java.util.Date(epochMillis)
    return java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(date)
}

private fun WatchThreadSummary.freshReadAloudStatus(
    nowMillis: Long
): WatchReadAloudStatus? {
    val status = readAloudStatus ?: return null
    return status.takeIf { isWatchReadAloudStatusFreshOnWatch(it.updatedAtMillis, nowMillis) }
}


/** The tile's click id; kept so a tile already on the watch face keeps working. */
internal const val TILE_CLICK_ID = "open_futacha_wear"

/**
 * The tile layout. The click that opens the app is on the whole [primaryLayout] (Phase 9, 9-2);
 * it used to be on the inner column only, so a tap on the margins did nothing.
 */
internal fun buildFutachaTileLayout(
    context: Context,
    deviceConfiguration: DeviceParametersBuilders.DeviceParameters,
    mainText: String,
    latestTitle: String
): LayoutElementBuilders.LayoutElement = materialScope(context, deviceConfiguration) { futachaTileLayout(mainText, latestTitle) }

private fun MaterialScope.futachaTileLayout(mainText: String, latestTitle: String): LayoutElementBuilders.LayoutElement =
    primaryLayout(
        titleSlot = {
            text(
                text = "futacha".layoutString,
                typography = Typography.LABEL_SMALL
            )
        },
        mainSlot = {
            LayoutElementBuilders.Column.Builder()
                .addContent(
                    text(
                        text = mainText.layoutString,
                        typography = Typography.TITLE_MEDIUM,
                        maxLines = 2
                    )
                )
                .addContent(
                    text(
                        text = latestTitle.layoutString,
                        typography = Typography.BODY_SMALL,
                        maxLines = 2
                    )
                )
                .build()
        },
        onClick = ModifiersBuilders.Clickable.Builder()
            .setId(TILE_CLICK_ID)
            .setOnClick(buildLaunchAction(context.packageName))
            .build()
    )

private fun buildLaunchAction(packageName: String): ActionBuilders.Action =
    ActionBuilders.LaunchAction.Builder()
        .setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder()
                .setPackageName(packageName)
                .setClassName(WearMainActivity::class.java.name)
                .build()
        )
        .build()

