package com.valoser.futacha.wear.screenshot

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import com.github.takahirom.roborazzi.captureRoboImage
import com.valoser.futacha.shared.watch.WatchBoard
import com.valoser.futacha.shared.watch.WatchPostPreview
import com.valoser.futacha.shared.watch.WatchReadAloudPlaybackState
import com.valoser.futacha.shared.watch.WatchReadAloudStatus
import com.valoser.futacha.shared.watch.WatchSnapshot
import com.valoser.futacha.shared.watch.WatchThreadSummary
import com.valoser.futacha.wear.screens.BoardThreadsView
import com.valoser.futacha.wear.screens.EmptySnapshotView
import com.valoser.futacha.wear.screens.HomeView
import com.valoser.futacha.wear.screens.ThreadDetailView
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phase 14 stage 1 (design 3-1): the watch's main screens as pictures on a round watch, from fixed made-up data and a
 * fixed "now" (no clock is read). Record: tools/dev/g.sh :app-wear:testDebugUnitTest --tests '*WearScreenshotTest'
 * -Pfutacha.screenshots=record
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w227dp-h227dp-round-xhdpi", sdk = [35])
class WearScreenshotTest {
    @get:Rule val compose = createComposeRule()

    // "同期 HH:mm" is written in the device's time zone: fixed to Japan's here, whatever the machine's zone is.
    private val previousZone = java.util.TimeZone.getDefault()
    @org.junit.Before fun fixZone() = java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo"))
    @org.junit.After fun restoreZone() = java.util.TimeZone.setDefault(previousZone)

    private val now = 1_765_250_000_000L
    private val board = WatchBoard("may", "二次元裏", "", "https://may.2chan.net/b/", pinned = true)
    private val secondBoard = WatchBoard("img", "二次元裏 img", "", "https://img.2chan.net/b/", pinned = false)

    private fun thread(id: String, title: String, replies: Int, fresh: Int, watch: Boolean = false, reading: Boolean = false) =
        WatchThreadSummary(
            threadId = id, boardId = board.id, boardName = board.name, boardUrl = board.url, title = title,
            thumbnailUrl = null, replyCount = replies, previousReplyCount = replies - fresh, newReplyCount = fresh,
            lastVisitedEpochMillis = now - 600_000, isWatchWordMatch = watch,
            previewPosts = listOf(
                WatchPostPreview("${id}01", "見本の返信その一", "12:03"),
                WatchPostPreview("${id}02", "見本の返信その二。少し長めの文で折り返しを見る", "12:06"),
            ),
            readAloudStatus = if (reading) WatchReadAloudStatus(board.id, board.url, id, WatchReadAloudPlaybackState.Speaking,
                "${id}01", 0, 2, now - 1_000) else null
        )

    private val threads = listOf(
        thread("4100", "見本のスレその一 今日の天気の話", 42, 3, watch = true),
        thread("4200", "見本のスレその二 好きな食べ物", 19, 0),
        thread("4300", "見本のスレその三", 7, 1),
    )

    private val snapshot = WatchSnapshot(
        generatedAtMillis = now - 120_000, boards = listOf(board, secondBoard), threads = threads,
        watchWords = listOf("天気"), unreadTotal = 4, watchMatchTotal = 1
    )

    private fun shoot(name: String, content: @Composable () -> Unit) {
        // No time at the top: it reads the real clock. The rest of the screen gets the fixed "now".
        compose.setContent { MaterialTheme { AppScaffold(timeText = {}) { content() } } }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/wear/$name.png")
    }

    @Test fun home() = shoot("home") {
        HomeView(snapshot, now, isPhoneReachable = true, statusMessage = null, onBoardSelected = {}, onThreadSelected = {},
            onRefresh = {}, onRequestSync = {})
    }

    @Test fun homePhoneAway() = shoot("home-phone-away") {
        HomeView(snapshot, now, isPhoneReachable = false, statusMessage = "スマホに接続できません", onBoardSelected = {},
            onThreadSelected = {}, onRefresh = {}, onRequestSync = {})
    }

    @Test fun board() = shoot("board") {
        BoardThreadsView(board, snapshot, now, isPhoneReachable = true, statusMessage = null, onRequestSync = {},
            onOpenBoardOnPhone = {}, onThreadSelected = {})
    }

    @Test fun thread() = shoot("thread") {
        ThreadDetailView(threads[0], now, true, null, {}, {}, {}, {}, {}, {}, {}, onMarkRead = {})
    }

    @Test fun threadReadingAloud() = shoot("thread-reading-aloud") {
        ThreadDetailView(thread("4100", "見本のスレその一 今日の天気の話", 42, 3, reading = true), now, true, null,
            {}, {}, {}, {}, {}, {}, {}, onMarkRead = {})
    }

    @Test fun empty() = shoot("empty") { EmptySnapshotView(statusMessage = null, onRequestSync = {}) }
}
