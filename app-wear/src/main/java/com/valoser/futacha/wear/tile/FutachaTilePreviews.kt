package com.valoser.futacha.wear.tile

import android.content.Context
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.tiles.tooling.preview.Preview
import androidx.wear.tiles.tooling.preview.TilePreviewData
import androidx.wear.tooling.preview.devices.WearDevices
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary

// Android Studio tile previews (Phase 9, 9-2): the five states the tile can show.

private const val PREVIEW_NOW = 1_800_000_000_000L
private const val MINUTE = 60_000L

private fun previewThread(readAloud: WatchReadAloudStatus? = null) = WatchThreadSummary(
    threadId = "1234567",
    boardId = "b",
    boardName = "虹裏",
    boardUrl = "https://may.2chan.net/b/futaba.php",
    title = "今日の晩ごはんスレ",
    thumbnailUrl = null,
    replyCount = 120,
    previousReplyCount = 100,
    newReplyCount = 20,
    lastVisitedEpochMillis = PREVIEW_NOW,
    isWatchWordMatch = false,
    previewPosts = emptyList(),
    readAloudStatus = readAloud
)

private fun previewSnapshot(generatedAt: Long, readAloud: WatchReadAloudStatus? = null) = WatchSnapshot(
    generatedAtMillis = generatedAt,
    boards = emptyList(),
    threads = listOf(previewThread(readAloud)),
    watchWords = emptyList(),
    unreadTotal = 20,
    watchMatchTotal = 1
)

private fun previewData(context: Context, snapshot: WatchSnapshot?) = TilePreviewData(
    onTileResourceRequest = { Resources.Builder().setVersion(TILE_RESOURCES_VERSION).build() }
) { request ->
    buildFutachaTile(context, request.deviceConfiguration, snapshot, PREVIEW_NOW)
}

@Preview(device = WearDevices.SMALL_ROUND, name = "新着あり")
internal fun tilePreviewNewReplies(context: Context) = previewData(context, previewSnapshot(PREVIEW_NOW - MINUTE))

@Preview(device = WearDevices.SMALL_ROUND, name = "読み上げ中")
internal fun tilePreviewReadingAloud(context: Context) = previewData(
    context,
    previewSnapshot(
        PREVIEW_NOW - MINUTE,
        WatchReadAloudStatus(
            boardId = "b",
            boardUrl = "https://may.2chan.net/b/futaba.php",
            threadId = "1234567",
            state = WatchReadAloudPlaybackState.Speaking,
            postId = "1234600",
            currentIndex = 12,
            totalPosts = 120,
            updatedAtMillis = PREVIEW_NOW - 5_000L
        )
    )
)

@Preview(device = WearDevices.SMALL_ROUND, name = "同期が古い")
internal fun tilePreviewStale(context: Context) = previewData(context, previewSnapshot(PREVIEW_NOW - 120 * MINUTE))

@Preview(device = WearDevices.SMALL_ROUND, name = "時計ずれ")
internal fun tilePreviewClockSkew(context: Context) = previewData(context, previewSnapshot(PREVIEW_NOW + 30 * MINUTE))

@Preview(device = WearDevices.SMALL_ROUND, name = "データ無し")
internal fun tilePreviewNoData(context: Context) = previewData(context, null)
