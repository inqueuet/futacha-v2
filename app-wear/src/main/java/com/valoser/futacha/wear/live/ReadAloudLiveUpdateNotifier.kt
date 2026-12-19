package com.valoser.futacha.wear.live

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.valoser.futacha.shared.watch.WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.shared.watch.isWatchReadAloudStatusFreshOnWatch
import com.valoser.futacha.shared.notification.AppNotifications
import com.valoser.futacha.shared.notification.NotificationPost
import com.valoser.futacha.shared.notification.NotificationRemoval
import com.valoser.futacha.wear.R
import com.valoser.futacha.wear.WearLog
import com.valoser.futacha.wear.WearMainActivity
import com.valoser.futacha.wear.sync.WatchClockOffsetStore

object ReadAloudLiveUpdateNotifier {
    internal const val CHANNEL_ID = "read_aloud_live_update"
    private const val NOTIFICATION_ID = 37_001
    private const val MIN_TIMEOUT_MILLIS = 1_000L
    private const val TAG = "ReadAloudLiveUpdate"

    // canPostNotifications() checks POST_NOTIFICATIONS before anything is posted through AppNotifications.
    fun update(context: Context, snapshot: WatchSnapshot?) {
        val appContext = context.applicationContext
        val nowMillis = WatchClockOffsetStore.phoneNowMillis(appContext)
        val activeThread = snapshot?.threads?.firstOrNull {
            it.freshReadAloudStatus(nowMillis) != null
        }
        if (activeThread == null) {
            cancel(appContext)
            return
        }
        if (!canPostNotifications(appContext)) {
            return
        }

        ensureChannel(appContext)
        val answer = AppNotifications.of(appContext).post(NOTIFICATION_ID, buildNotification(appContext, activeThread, nowMillis))
        // The next snapshot posts it again; the reading itself runs on the phone.
        if (answer is NotificationPost.Refused) WearLog.w(TAG, "The reading notification could not be posted: ${answer.kind}")
    }

    fun cancel(context: Context) {
        val answer = AppNotifications.of(context).cancel(NOTIFICATION_ID)
        if (answer is NotificationRemoval.Refused) WearLog.w(TAG, "The reading notification could not be removed: ${answer.kind}")
    }

    /**
     * The ongoing notification is only refreshed by status updates from the
     * phone. Without a timeout it stayed forever once they stopped (phone out
     * of range, app killed); expire it when the status is no longer fresh.
     */
    internal fun readAloudNotificationTimeoutMillis(
        status: WatchReadAloudStatus,
        nowMillis: Long = System.currentTimeMillis()
    ): Long = (status.updatedAtMillis + WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS - nowMillis)
        .coerceIn(MIN_TIMEOUT_MILLIS, WATCH_READ_ALOUD_STATUS_MAX_AGE_MILLIS)

    private fun buildNotification(
        context: Context,
        thread: WatchThreadSummary,
        nowMillis: Long
    ) = readAloudNotificationContent(thread, nowMillis).let { content ->
        val progress = ReadAloudProgress(total = content.progressTotal, current = content.progressCurrent)
        val contentIntent = buildContentIntent(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_read_aloud)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .apply {
                thread.freshReadAloudStatus(nowMillis)?.let { status ->
                    setTimeoutAfter(readAloudNotificationTimeoutMillis(status, nowMillis))
                }
            }
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setLocalOnly(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setRequestPromotedOngoing(true)
            .setShortCriticalText(content.shortCriticalText)
            .setProgress(progress.total, progress.current, false)
            .setStyle(buildProgressStyle(progress))
            // Gemini 12-07 r2 Low: on a locked watch the thread's title is not shown; the state and progress are.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_read_aloud)
                    .setContentTitle(content.title)
                    .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                    .setOngoing(true)
                    .setSilent(true)
                    .setLocalOnly(true)
                    .build()
            )
        // Phase 9, 9-3: an Ongoing Activity, so the watch face and the recents list lead back to the app.
        applyOngoingActivity(context, builder, content, contentIntent)
        builder.build()
    }

    internal fun applyOngoingActivity(
        context: Context,
        builder: NotificationCompat.Builder,
        content: ReadAloudNotificationContent,
        touchIntent: PendingIntent
    ) {
        OngoingActivity.Builder(context, NOTIFICATION_ID, builder)
            .setStaticIcon(R.drawable.ic_read_aloud)
            .setTouchIntent(touchIntent)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setStatus(Status.Builder().addTemplate(content.title).build())
            .build()
            .apply(context)
    }

    private fun buildProgressStyle(
        progress: ReadAloudProgress
    ): NotificationCompat.ProgressStyle {
        return NotificationCompat.ProgressStyle()
            .addProgressSegment(NotificationCompat.ProgressStyle.Segment(progress.total))
            .setProgress(progress.current)
    }

    /** The notification's texts and progress; pinned by ReadAloudNotificationContentTest (9-3). */
    internal fun readAloudNotificationContent(
        thread: WatchThreadSummary,
        nowMillis: Long
    ): ReadAloudNotificationContent {
        val progress = buildProgress(thread, nowMillis)
        return ReadAloudNotificationContent(
            title = buildTitle(thread, nowMillis),
            text = thread.title,
            shortCriticalText = buildShortCriticalText(thread, nowMillis),
            progressCurrent = progress.current,
            progressTotal = progress.total
        )
    }

    private fun buildProgress(thread: WatchThreadSummary, nowMillis: Long): ReadAloudProgress {
        val status = thread.freshReadAloudStatus(nowMillis)
        val total = status?.totalPosts?.takeIf { it > 0 } ?: 100
        val current = status?.currentIndex
            ?.coerceIn(0, total - 1)
            ?.plus(1)
            ?: 0
        return ReadAloudProgress(total = total, current = current)
    }

    private fun buildTitle(thread: WatchThreadSummary, nowMillis: Long): String {
        val status = thread.freshReadAloudStatus(nowMillis)
        val stateLabel = when (status?.state?.name) {
            "Paused" -> "読み上げ一時停止中"
            else -> "読み上げ中"
        }
        val progress = status?.let {
            val total = it.totalPosts.takeIf { total -> total > 0 } ?: return@let null
            "${(it.currentIndex + 1).coerceIn(1, total)}/$total"
        }
        return listOfNotNull(stateLabel, progress).joinToString(" ")
    }

    private fun buildShortCriticalText(thread: WatchThreadSummary, nowMillis: Long): String {
        val status = thread.freshReadAloudStatus(nowMillis) ?: return "読上げ"
        val total = status.totalPosts.takeIf { it > 0 } ?: return "読上げ"
        return "${(status.currentIndex + 1).coerceIn(1, total)}/$total"
    }

    private fun buildContentIntent(context: Context): PendingIntent {
        val intent = Intent(context, WearMainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureChannel(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) return
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "読み上げ Live Update",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "読み上げ中のスレと進行状況を Wear OS 7 の Live Update として表示します"
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    private fun canPostNotifications(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun WatchThreadSummary.freshReadAloudStatus(
        nowMillis: Long
    ): WatchReadAloudStatus? {
        val status = readAloudStatus ?: return null
        return status.takeIf { isWatchReadAloudStatusFreshOnWatch(it.updatedAtMillis, nowMillis) }
    }

    internal data class ReadAloudNotificationContent(
        val title: String,
        val text: String,
        val shortCriticalText: String,
        val progressCurrent: Int,
        val progressTotal: Int
    )

    private data class ReadAloudProgress(
        val total: Int,
        val current: Int
    )
}
