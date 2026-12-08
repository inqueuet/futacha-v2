package com.valoser.futacha.wear.tile

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import androidx.concurrent.futures.CallbackToFutureAdapter
import com.google.common.util.concurrent.ListenableFuture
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

class FutachaTileService : TileService() {
    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeTileRequests =
        ConcurrentHashMap<CallbackToFutureAdapter.Completer<Tile>, RequestBuilders.TileRequest>()

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<Tile> {
        return CallbackToFutureAdapter.getFuture { future ->
            activeTileRequests[future] = requestParams
            tileScope.launch {
                runCatching {
                    val snapshot = withTimeoutOrNull(TILE_SNAPSHOT_LOAD_TIMEOUT_MILLIS) {
                        WatchSnapshotStore.getSnapshot(applicationContext)
                    } ?: WatchSnapshotStore.observe().value
                    buildTile(requestParams, snapshot)
                }.onSuccess { tile ->
                    completeActiveTileRequest(future, tile)
                }.onFailure {
                    completeActiveTileRequest(future, buildTile(requestParams, WatchSnapshotStore.observe().value))
                }
            }
            "FutachaTileService.onTileRequest"
        }
    }

    private fun buildTile(
        requestParams: RequestBuilders.TileRequest,
        snapshot: WatchSnapshot?
    ): Tile = buildFutachaTile(
        context = this,
        deviceConfiguration = requestParams.deviceConfiguration,
        snapshot = snapshot,
        // The phone's time as far as the watch can tell; the watch clock may be off.
        nowMillis = WatchClockOffsetStore.phoneNowMillis(this)
    )

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<Resources> {
        return CallbackToFutureAdapter.getFuture { completer ->
            completer.set(Resources.Builder().setVersion(TILE_RESOURCES_VERSION).build())
            "FutachaTileService.onTileResourcesRequest"
        }
    }

    override fun onDestroy() {
        activeTileRequests.entries.toList().forEach { (future, requestParams) ->
            if (activeTileRequests.remove(future) != null) {
                completeTileFuture(future, buildTile(requestParams, WatchSnapshotStore.observe().value))
            }
        }
        tileScope.coroutineContext.cancelChildren()
        super.onDestroy()
    }

    private fun completeActiveTileRequest(future: CallbackToFutureAdapter.Completer<Tile>, tile: Tile) {
        if (activeTileRequests.remove(future) != null) {
            completeTileFuture(future, tile)
        }
    }

    // set() is a no-op once the future is done (or cancelled).
    private fun completeTileFuture(future: CallbackToFutureAdapter.Completer<Tile>, tile: Tile) {
        future.set(tile)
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
): Tile {
    val activeReadAloudThread = snapshot
        ?.threads
        ?.firstOrNull { it.freshReadAloudStatus(nowMillis) != null }
    val mainText = futachaTileMainText(snapshot, nowMillis)
    val latestTitle = (activeReadAloudThread ?: snapshot?.threads?.firstOrNull())
        ?.title
        ?.take(TILE_TITLE_MAX_CHARS)
        ?: "スマホと同期"
    val layout = buildFutachaTileLayout(context, deviceConfiguration, mainText, latestTitle)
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
): LayoutElementBuilders.LayoutElement = materialScope(context, deviceConfiguration) {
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
}

private fun buildLaunchAction(packageName: String): ActionBuilders.Action =
    ActionBuilders.LaunchAction.Builder()
        .setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder()
                .setPackageName(packageName)
                .setClassName(WearMainActivity::class.java.name)
                .build()
        )
        .build()

