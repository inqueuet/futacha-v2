package com.valoser.futacha.wear

import com.valoser.futacha.wear.sync.WatchPeerState

internal const val PHONE_UNSUPPORTED_NOTICE =
    "スマホがふたちゃモードではないため操作できません（ふたちゃモードでのみ対応）"
internal const val PHONE_OUTDATED_NOTICE = "スマホのfutachaを更新してください"
internal const val PHONE_MISSING_OR_OUTDATED_NOTICE = "スマホのfutachaを入れるか、更新してください"
internal const val NOTIFICATIONS_BLOCKED_NOTICE =
    "通知がオフです。設定→アプリ→futacha→通知で許可すると監視アラートが届きます"

/**
 * A notification channel the user can turn off on its own while the app's notifications stay allowed (audit 86:
 * the notice only looked at the whole app, so a turned-off kind showed nothing on screen).
 */
internal enum class WatchNotificationChannel(val id: String, val notice: String) {
    WatchAlerts("watch_alerts", "監視ワードの通知がオフです。設定→アプリ→futacha→通知→監視ワードで許可すると届きます"),
    ReadAloud("read_aloud_live_update", "読み上げの通知がオフです。設定→アプリ→futacha→通知で許可すると再生中の表示が出ます")
}

/**
 * The status text under the connection label. When the phone is not in the ふたちゃ mode it drops
 * every command, so the optimistic "要求しました" message is replaced by the reason. A missing
 * notification permission is appended: the request is made only once, and without it the
 * watch-word alerts and the read-aloud Live Update never appear.
 */
internal fun buildWatchStatusNotice(
    statusMessage: String?,
    isPhoneUnsupported: Boolean,
    areNotificationsBlocked: Boolean,
    peerState: WatchPeerState = WatchPeerState.Connected,
    blockedChannels: Set<WatchNotificationChannel> = emptySet()
): String? {
    val parts = buildList {
        // An older or missing phone app comes first (Phase 9, 9-1): nothing else works until it is fixed.
        if (peerState == WatchPeerState.PhoneOutdated) {
            add(PHONE_OUTDATED_NOTICE)
        } else if (peerState == WatchPeerState.PhoneMissingOrOutdated) {
            add(PHONE_MISSING_OR_OUTDATED_NOTICE)
        } else if (isPhoneUnsupported) {
            add(PHONE_UNSUPPORTED_NOTICE)
        } else if (statusMessage != null) {
            add(statusMessage)
        }
        if (areNotificationsBlocked) {
            add(NOTIFICATIONS_BLOCKED_NOTICE)
        } else {
            WatchNotificationChannel.entries.filter { it in blockedChannels }.forEach { add(it.notice) }
        }
    }
    return parts.joinToString("\n").ifEmpty { null }
}

/** Shown when the phone dropped a command because its screen was not opened in time. */
internal const val WATCH_COMMAND_DROPPED_NOTICE = "スマホの画面を開いてから、もう一度送ってください"
