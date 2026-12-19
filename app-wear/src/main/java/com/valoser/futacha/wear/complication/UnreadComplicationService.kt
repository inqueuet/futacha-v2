package com.valoser.futacha.wear.complication

import com.valoser.futacha.shared.util.withinTimeFromTheCall
import com.valoser.futacha.wear.sync.watchUnreadSummaryOfUnknownFreshness
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.valoser.futacha.wear.R
import com.valoser.futacha.wear.WearMainActivity
import com.valoser.futacha.wear.sync.WatchClockOffsetStore
import com.valoser.futacha.wear.sync.WatchSnapshotStore
import com.valoser.futacha.wear.sync.WatchUnreadSummary
import com.valoser.futacha.wear.sync.watchUnreadSummary
import kotlinx.coroutines.withTimeoutOrNull

/** The unread (new reply) count on the watch face; the same number as the tile (Phase 9, 9-3, decision D). */
class UnreadComplicationService : SuspendingComplicationDataSourceService() {

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        if (request.complicationType != ComplicationType.SHORT_TEXT) return NoDataComplicationData()
        // Everything it reads, the snapshot and the clock offset, off the main thread and inside the one time limit
        // (2026-12-15: the offset's file was read on the main thread, after the limit). Not read in time: the count in
        // memory, said possibly old (its freshness is not known).
        val read = withinTimeFromTheCall(Dispatchers.IO, SNAPSHOT_LOAD_TIMEOUT_MILLIS) {
            WatchSnapshotStore.getSnapshot(applicationContext) to WatchClockOffsetStore.phoneNowMillis(applicationContext)
        }
        val summary = if (read != null) {
            watchUnreadSummary(read.first ?: WatchSnapshotStore.observe().value, read.second)
        } else {
            watchUnreadSummaryOfUnknownFreshness(WatchSnapshotStore.observe().value)
        }
        return buildUnreadComplication(this, summary, openAppIntent(this))
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        if (type != ComplicationType.SHORT_TEXT) return null
        return buildUnreadComplication(this, WatchUnreadSummary.Count(3, stale = false), null)
    }

    private companion object {
        private const val SNAPSHOT_LOAD_TIMEOUT_MILLIS = 1_500L
    }
}

/**
 * "N" (or "N?" when the snapshot is old) with the unread icon; no data without a snapshot. A count past
 * [UNREAD_COMPLICATION_MAX_SHOWN] is "999+": the face's short text has room for a few characters only (the description
 * read aloud says the whole number).
 */
internal fun unreadComplicationText(summary: WatchUnreadSummary): String? = when (summary) {
    WatchUnreadSummary.NoData -> null
    is WatchUnreadSummary.Count -> {
        val count = if (summary.count > UNREAD_COMPLICATION_MAX_SHOWN) "$UNREAD_COMPLICATION_MAX_SHOWN+" else "${summary.count}"
        if (summary.stale) "$count?" else count
    }
}

internal const val UNREAD_COMPLICATION_MAX_SHOWN = 999

/**
 * What TalkBack reads: the count in words, and a stale count said as possibly old instead of "12?" (audit D21).
 * The short text on the face keeps "N?".
 */
internal fun unreadComplicationDescription(summary: WatchUnreadSummary): String? = when (summary) {
    WatchUnreadSummary.NoData -> null
    is WatchUnreadSummary.Count ->
        if (summary.stale) "futacha 新着 ${summary.count}件（同期が古い可能性があります）" else "futacha 新着 ${summary.count}件"
}

internal fun buildUnreadComplication(
    context: Context,
    summary: WatchUnreadSummary,
    tapAction: PendingIntent?
): ComplicationData {
    val text = unreadComplicationText(summary) ?: return NoDataComplicationData()
    return ShortTextComplicationData.Builder(
        text = PlainComplicationText.Builder(text).build(),
        contentDescription = PlainComplicationText.Builder(unreadComplicationDescription(summary) ?: "futacha 新着 $text").build()
    )
        .setTitle(PlainComplicationText.Builder("新着").build())
        .setMonochromaticImage(
            MonochromaticImage.Builder(Icon.createWithResource(context, R.drawable.ic_unread)).build()
        )
        .setTapAction(tapAction)
        .build()
}

private fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
    context,
    0,
    // PendingIntent.getActivity starts a new task itself; no NEW_TASK flag (lint WearRecents).
    Intent(context, WearMainActivity::class.java),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
)
