package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiBidirectionalPullRefresh
import com.valoser.futacha.shared.ui.theme.FutachaTheme
import org.junit.Rule
import org.junit.Test

class CompatPullCancellationInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    @Test fun refreshStartingDuringDragClearsTheGestureOwnedHint() {
        val refreshing = mutableStateOf(false)
        rule.setContent {
            FutachaTheme {
                ToshiakiBidirectionalPullRefresh(true, refreshing.value, { false }, { false }, {}, Modifier.fillMaxSize()) {
                    Text("content")
                }
            }
        }
        val surface = rule.onNodeWithTag("compat-pull-refresh")
        surface.performTouchInput { down(center); moveBy(Offset(0f, 120f), 100) }
        rule.onNodeWithText("画面を引っ張って…").assertExists()
        rule.runOnUiThread { refreshing.value = true }
        rule.waitForIdle()
        rule.runOnUiThread { refreshing.value = false }
        surface.performTouchInput { up() }
        rule.waitForIdle()
        rule.onNodeWithText("画面を引っ張って…").assertDoesNotExist()
        rule.onNodeWithText("読み込み中…").assertDoesNotExist()
        surface.performTouchInput { down(center); moveBy(Offset(0f, 120f), 100) }
        rule.onNodeWithText("画面を引っ張って…").assertExists()
        surface.performTouchInput { up() }
    }

    // A3 (owner 2026-12-09): a load ending while the finger is down no longer restarts the gesture, so
    // the pull made after it still refreshes at release (the lost gesture never reached its release).
    @Test fun aPullContinuedAfterALoadEndsStillRefreshesAtRelease() {
        val refreshing = mutableStateOf(true)
        var refreshCalls = 0
        rule.setContent {
            FutachaTheme {
                ToshiakiBidirectionalPullRefresh(true, refreshing.value, { false }, { false }, { refreshCalls++ }, Modifier.fillMaxSize()) {
                    Text("content")
                }
            }
        }
        val surface = rule.onNodeWithTag("compat-pull-refresh")
        surface.performTouchInput { down(center); moveBy(Offset(0f, 40f), 50) }
        rule.onNodeWithText("画面を引っ張って…").assertDoesNotExist()
        rule.runOnUiThread { refreshing.value = false }
        rule.waitForIdle()
        surface.performTouchInput { repeat(8) { moveBy(Offset(0f, 120f), 30) } }
        rule.waitForIdle()
        rule.onNodeWithText("指を離して更新…").assertExists()
        surface.performTouchInput { up() }
        rule.waitUntil(5_000) { refreshCalls == 1 }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("指を離して更新…").fetchSemanticsNodes().isEmpty() }
    }

    /** The refresh ran in the work that only moves the hint back: a touch lifted while it loaded ended the load. */
    @Test fun aFingerLiftedWhileThePullLoadsLeavesTheLoadRunning() {
        val refreshing = mutableStateOf(false)
        val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
        val ended = java.util.concurrent.atomic.AtomicReference<String>()
        rule.setContent {
            FutachaTheme {
                ToshiakiBidirectionalPullRefresh(true, refreshing.value, { false }, { false }, {
                    refreshing.value = true
                    try { answer.await(); ended.set("loaded") }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { ended.set("cancelled"); throw cancelled }
                    finally { refreshing.value = false }
                }, Modifier.fillMaxSize()) { Text("content") }
            }
        }
        val surface = rule.onNodeWithTag("compat-pull-refresh")
        surface.performTouchInput { down(center); repeat(8) { moveBy(Offset(0f, 120f), 30) }; up() }
        rule.waitUntil(5_000) { refreshing.value }
        surface.performTouchInput { down(center); up() }
        surface.performTouchInput { down(center); moveBy(Offset(0f, 60f), 50); up() }
        rule.waitForIdle()
        org.junit.Assert.assertNull("the load goes on under the touches", ended.get())
        answer.complete(Unit)
        rule.waitUntil(5_000) { ended.get() != null }
        org.junit.Assert.assertEquals("loaded", ended.get())
        rule.waitUntil(5_000) { rule.onAllNodesWithText("読み込み中…").fetchSemanticsNodes().isEmpty() }
    }
}
