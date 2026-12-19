package com.valoser.futacha

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.valoser.futacha.compat.AndroidLauncherAliasManager
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.model.AppIconVariant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The app icon chosen in としあき(仮)'s own settings really switches the launcher icon, through the application's
 * normal path (the shared setting that the activity applies), and the app stays open while it does. Since B-3 (c)
 * (`0090064a`) the change asked for by the visible Activity is held until the app leaves the screen, so a start from the
 * old icon no longer closes the app; this test follows that (it still expected the switch while the app was shown).
 */
class ToshiakiAppIconInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private lateinit var app: FutachaApplication
    private lateinit var originalProfile: ExperienceProfile
    private var originalIcon = AppIconVariant.Current

    @Before fun prepare() {
        app = ApplicationProvider.getApplicationContext()
        originalProfile = app.experienceProfileStore.readActiveProfile()
        originalIcon = runBlocking { app.appStateStore.appIconVariant.first() }
        switchProfile(ExperienceProfile.TOSHIAKI_COMPAT)
    }

    @After fun restore() {
        if (!::app.isInitialized) return
        runBlocking { app.appStateStore.setAppIconVariant(originalIcon) }
        switchProfile(originalProfile)
        // The held change may have moved the aliases while the app was away: put them back for the next class.
        AndroidLauncherAliasManager(app).reconcile(originalProfile, originalIcon)
    }

    private fun switchProfile(target: ExperienceProfile) {
        val store = app.experienceProfileStore
        val current = store.readActiveProfile()
        if (current == target) return
        kotlinx.coroutines.runBlocking { store.readJournal()?.let { store.completeSwitch(it) } }
        kotlinx.coroutines.runBlocking { store.completeSwitch(store.persistRequestedProfile(store.beginSwitch(current, target))) }
    }

    @Test fun choosingTheClassicIconInToshiakiSwitchesTheLauncherAliasOnceTheAppLeavesTheScreen() {
        runBlocking { app.appStateStore.setAppIconVariant(AppIconVariant.Current) }
        rule.waitUntil(30_000) { rule.onAllNodesWithContentDescription("その他").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("その他").performClick()
        rule.onNodeWithText("設定").performClick()
        rule.onNodeWithTag("compat-settings-list-root").performScrollToNode(hasText("アプリアイコン"))
        rule.onNodeWithTag("compat-setting-appIcon").performClick()
        rule.onNodeWithTag("compat-app-icon-Classic").assertIsDisplayed().performClick()

        rule.waitUntil(20_000) { runBlocking { app.appStateStore.appIconVariant.first() } == AppIconVariant.Classic }
        val manager = AndroidLauncherAliasManager(app)
        // Held while the app is shown (B-3 (c)): the alias has not moved and the Activity is still alive.
        rule.waitForIdle()
        assertNotEquals(setOf(AndroidLauncherAliasManager.CLASSIC_ALIAS), manager.enabledAliases())
        assertNotEquals(Lifecycle.State.DESTROYED, rule.activityRule.scenario.state)

        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressHome()
        val until = System.currentTimeMillis() + 20_000
        while (manager.enabledAliases() != setOf(AndroidLauncherAliasManager.CLASSIC_ALIAS)) {
            check(System.currentTimeMillis() < until) { "the held icon change was not applied after Home: ${manager.enabledAliases()}" }
            Thread.sleep(100)
        }
    }
}
