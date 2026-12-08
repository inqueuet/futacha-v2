@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import com.valoser.futacha.shared.ui.FutachaApp
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test

/**
 * Phase 11 audit B5 (design C-9): since 11-4 the app lock's session lives in the Activity's ViewModel, which is kept
 * when the app content leaves composition and comes back inside one Activity (a mode switch that failed, the network
 * error screen and its retry; an Activity recreation keeps it too). Before 11-4 the session was remembered in the
 * composition, so coming back always started locked. This pins that.
 */
class AppLockRecompositionInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theAppContentComingBackIntoCompositionIsLockedAgain() {
        val store = AppStateStore(BaseInMemoryPlatformStateStorage())
        val shown = mutableStateOf(true)
        rule.setContent { if (shown.value) FutachaApp(stateStore = store) }
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("メニュー").fetchSemanticsNodes().isNotEmpty() }
        runBlocking { store.setAppLockPassword("audit-password") }
        rule.waitForIdle()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.onNodeWithText("解除").assertIsDisplayed()
        rule.onNodeWithText("パスワード").performTextInput("audit-password")
        rule.onNodeWithText("解除").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("メニュー").fetchSemanticsNodes().isNotEmpty() }

        rule.runOnUiThread { shown.value = false }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("メニュー").assertDoesNotExist()
        rule.runOnUiThread { shown.value = true }
        rule.waitUntil(10_000) { rule.onAllNodesWithText("解除").fetchSemanticsNodes().isNotEmpty() }

        rule.onNodeWithText("解除").assertIsDisplayed()
        rule.onNodeWithContentDescription("メニュー").assertDoesNotExist()
        // The password still opens it.
        rule.onNodeWithText("パスワード").performTextInput("audit-password")
        rule.onNodeWithText("解除").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("メニュー").fetchSemanticsNodes().isNotEmpty() }
    }
}
