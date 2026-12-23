package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.repo.aimoge.withAimogeAutomaticFetch
import com.valoser.futacha.shared.model.threadNoticeWithoutDeletionCount
import kotlinx.coroutines.delay

internal const val DEFAULT_COMPAT_CLOSE_TOAST_DURATION_MILLIS = 7_000L
internal const val CLASSIC_AUTO_SCROLL_TOUCH_PAUSE_MILLIS = 5_000L
internal const val CLASSIC_AUTO_SCROLL_RELOAD_WAIT_MILLIS = 12_000L

internal enum class ClassicAutoScrollAction { SCROLL, WAIT_FOR_RELOAD, STOP_DEAD }

internal fun resolveCompatAutoScrollAction(
    canScrollForward: Boolean,
    isDead: Boolean
): ClassicAutoScrollAction = when {
    isDead && !canScrollForward -> ClassicAutoScrollAction.STOP_DEAD
    !canScrollForward -> ClassicAutoScrollAction.WAIT_FOR_RELOAD
    else -> ClassicAutoScrollAction.SCROLL
}

/**
 * Drives the thread auto-scroll.  [awaitForeground] suspends while the host is
 * paused/backgrounded, so neither the per-step scroll nor the bottom reload
 * keeps waking the app (and hitting the server) while it is not visible.
 */
internal suspend fun runCompatAutoScroll(
    isAutoScrolling: () -> Boolean,
    awaitForeground: suspend () -> Unit,
    canScrollForward: () -> Boolean,
    isDead: () -> Boolean,
    stepDelayMillis: Long,
    scrollStep: suspend () -> Unit,
    reload: suspend () -> Unit,
    stopDead: () -> Unit,
    reloadWaitMillis: Long = CLASSIC_AUTO_SCROLL_RELOAD_WAIT_MILLIS
) {
    while (isAutoScrolling()) {
        awaitForeground()
        if (!isAutoScrolling()) break
        when (resolveCompatAutoScrollAction(canScrollForward(), isDead())) {
            ClassicAutoScrollAction.SCROLL -> {
                // A finger on the list keeps it for now; the scroll goes on once it is let go.
                com.valoser.futacha.shared.util.scrollUnlessHeld { scrollStep() }
                delay(stepDelayMillis)
            }
            ClassicAutoScrollAction.WAIT_FOR_RELOAD -> {
                delay(reloadWaitMillis)
                awaitForeground()
                if (isAutoScrolling() && !canScrollForward()) withAimogeAutomaticFetch { reload() }
            }
            ClassicAutoScrollAction.STOP_DEAD -> {
                // Return here: the futaber caller's isAutoScrolling reads a captured value that stays true, and the
                // compat caller's state write is not seen without a suspension, so the loop spun without suspending
                // (audit 2026-12-08 S04-06).
                stopDead()
                return
            }
        }
    }
}

internal fun resolveCompatCloseToastDurationMillis(rawValue: String?): Long {
    return rawValue
        ?.filter(Char::isDigit)
        ?.toLongOrNull()
        ?.coerceIn(0L, DEFAULT_COMPAT_CLOSE_TOAST_DURATION_MILLIS)
        ?: DEFAULT_COMPAT_CLOSE_TOAST_DURATION_MILLIS
}

/** The reference app only announces a batch close; a single close stays quiet. */
internal fun shouldShowCompatCloseToast(closedTabCount: Int, durationMillis: Long): Boolean =
    closedTabCount > 1 && durationMillis > 0L

/**
 * The legacy thread screen keeps the response count from before a manual
 * refresh and places an attention row at the first newly fetched response.
 */
data class ClassicNewReplyNotice(
    val count: Int,
    val firstNewPostPosition: Int
)

sealed interface ClassicManualRefreshNotice {
    data class NewReplies(val notice: ClassicNewReplyNotice) : ClassicManualRefreshNotice
    data object NoNewReplies : ClassicManualRefreshNotice
}

data class ClassicThreadUpdateNotices(
    val newReply: ClassicNewReplyNotice? = null,
    val manualRefresh: ClassicManualRefreshNotice? = null
)

data class ClassicThreadStatusFlags(
    val isDeleted: Boolean = false,
    val isIsolated: Boolean = false,
    val isAdminDeleted: Boolean = false
)

/**
 * The reference 参考アプリ stores these three states separately from "落ち".  HTML
 * responses expose the information in the deletion notice, so do not collapse
 * every non-200 result into the dead flag.
 */
fun parseCompatThreadStatusFlags(deletedNotice: String?): ClassicThreadStatusFlags {
    // ddel also contains the count of deleted replies. It says nothing about the thread's status.
    val notice = threadNoticeWithoutDeletionCount(deletedNotice).orEmpty().replace(" ", "")
    if (notice.isBlank()) return ClassicThreadStatusFlags()
    val isolated = notice.contains("隔離")
    val adminDeleted = notice.contains("管理者") && notice.contains("削除")
    val deleted = !isolated && !adminDeleted && notice.contains("削除")
    return ClassicThreadStatusFlags(
        isDeleted = deleted,
        isIsolated = isolated,
        isAdminDeleted = adminDeleted
    )
}

fun detectCompatNewReplyNotice(
    previous: ClassicThreadSnapshot?,
    fetched: ClassicThreadSnapshot
): ClassicNewReplyNotice? {
    if (previous == null || previous.posts.isEmpty()) return null
    if (fetched.posts.size <= previous.posts.size) return null

    val previousPostIds = previous.posts.map(ClassicPostSnapshot::postNo)
    val fetchedPostIds = fetched.posts.map(ClassicPostSnapshot::postNo)
    if (fetchedPostIds.take(previousPostIds.size) != previousPostIds) return null

    return ClassicNewReplyNotice(
        count = fetched.posts.size - previous.posts.size,
        firstNewPostPosition = previous.posts.size
    )
}

/** A manual refresh reports both the append-only and unchanged outcomes. */
fun detectCompatManualRefreshNotice(
    previous: ClassicThreadSnapshot?,
    fetched: ClassicThreadSnapshot
): ClassicManualRefreshNotice? {
    if (previous == null || previous.posts.isEmpty()) return null
    detectCompatNewReplyNotice(previous, fetched)?.let {
        return ClassicManualRefreshNotice.NewReplies(it)
    }
    val previousPostIds = previous.posts.map(ClassicPostSnapshot::postNo)
    val fetchedPostIds = fetched.posts.map(ClassicPostSnapshot::postNo)
    return ClassicManualRefreshNotice.NoNewReplies.takeIf { fetchedPostIds == previousPostIds }
}

fun resolveCompatThreadUpdateNotices(
    previous: ClassicThreadSnapshot?,
    fetched: ClassicThreadSnapshot,
    manual: Boolean,
    committed: Boolean,
    primaryThreadGone: Boolean
): ClassicThreadUpdateNotices {
    // Replies supplied by an archive are not live new replies. More
    // importantly, showing their count together with the dropped-thread
    // message produces two conflicting toasts for the same refresh.
    if (!committed || primaryThreadGone) return ClassicThreadUpdateNotices()
    val newReply = detectCompatNewReplyNotice(previous, fetched)
    return ClassicThreadUpdateNotices(
        newReply = newReply,
        manualRefresh = if (manual) detectCompatManualRefreshNotice(previous, fetched) else null
    )
}

fun ClassicManualRefreshNotice.message(): String = when (this) {
    is ClassicManualRefreshNotice.NewReplies -> "新着レス${notice.count}件"
    ClassicManualRefreshNotice.NoNewReplies -> "新着なし"
}

fun classicThreadFooterLabel(
    snapshot: ClassicThreadSnapshot?,
    isDead: Boolean
): String? {
    val expiresAtLabel = snapshot?.expiresAtLabel
        ?.trim()
        ?.takeIf(String::isNotEmpty)
    if (expiresAtLabel != null) {
        return if (expiresAtLabel.startsWith("消滅：")) {
            expiresAtLabel
        } else {
            "消滅：$expiresAtLabel"
        }
    }
    return "スレッドは落ちました".takeIf { isDead }
}
