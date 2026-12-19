package com.valoser.futacha

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.compat.AndroidLauncherAliasReconciler
import com.valoser.futacha.compat.AndroidModeSwitchCoordinator
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.state.AppStateStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/**
 * Phase 12, 12-3 (b): a mode switch that fails is rolled back, the app content comes back into composition in the
 * same MainActivity, and the app lock is on again (Phase 11 B5 pinned this for FutachaApp alone; this goes through
 * MainActivity, its settings and the real switch). The failure is made in the launcher alias step, which the
 * coordinator rolls back like any other failure; the aliases themselves are not touched.
 *
 * Driven with UiAutomator only, as the black-box journeys are: a Compose test rule holds the screen's clock, and the
 * menu and the screen changes then never finish while UiAutomator waits.
 */
class ModeSwitchFailureAppLockInstrumentedTest {
    private lateinit var app: FutachaApplication
    private lateinit var store: AppStateStore
    private lateinit var originalCoordinator: AndroidModeSwitchCoordinator
    private lateinit var originalProfile: ExperienceProfile
    private val device: UiDevice get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        store = dagger.hilt.android.EntryPointAccessors.fromApplication(app, BenchmarkFixtureEntryPoint::class.java).appStateStore()
        originalProfile = app.experienceProfileStore.readActiveProfile()
        switchProfileInStore(ExperienceProfile.FUTACHA)
        originalCoordinator = app.modeSwitchCoordinator
        setCoordinator(
            AndroidModeSwitchCoordinator(
                app.experienceProfileStore,
                AndroidLauncherAliasReconciler { profile, _ ->
                    if (profile != ExperienceProfile.FUTACHA) error("injected launcher alias failure")
                },
                // Since H-09 the screen's switch leaves the aliases to the held icon change and never calls the
                // reconciler above: the failure is injected at the same point of the switch instead.
                afterProfilePersisted = {
                    if (app.experienceProfileStore.readActiveProfile() != ExperienceProfile.FUTACHA) {
                        error("injected failure after the profile was saved")
                    }
                },
            )
        )
        runBlocking { store.setAppLockPassword(PASSWORD) }
    }

    @After fun restore() {
        if (!::app.isInitialized) return
        device.pressHome()
        setCoordinator(originalCoordinator)
        runBlocking { store.clearAppLockPassword() }
        switchProfileInStore(originalProfile)
    }

    @Test fun aFailedModeSwitchLocksTheAppAgain() {
        // Started as the launcher does, through the alias.
        device.executeShellCommand(
            "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                "-n com.valoser.futacha/.MainActivityAliasCurrent"
        )
        unlock()
        // The same steps as the black-box journey 13. A tap right after the unlock can be lost while the lock screen
        // fades out: tap until the menu is open.
        for (attempt in 1..4) {
            tap(By.desc("メニュー"))
            if (device.wait(Until.hasObject(By.text("設定")), 2_000)) break
        }
        tap(By.text("設定"))
        tap(By.text("モードの切り替え"))
        tap(By.text("としあき(仮)モード"))
        device.wait(Until.hasObject(By.text("としあき(仮)モードへ切り替えますか？")), 5_000) ||
            error("no confirmation of the switch; on screen: ${screenTexts()}")
        tap(By.text("切り替える"))

        // Rolled back: still ふたちゃ, and the lock screen is back before anything of the app is shown.
        device.wait(Until.hasObject(passwordField()), 15_000) ||
            error("no lock screen after the failed switch; on screen: ${screenTexts()}")
        assertEquals(ExperienceProfile.FUTACHA, app.experienceProfileStore.readActiveProfile())
        assertEquals(null, app.experienceProfileStore.readJournal())
        assertFalse("the app showed its content under the lock", device.hasObject(By.desc("履歴を開く")))
        unlock()
        // The failure is told after the unlock (the app's dialogs stay under the lock).
        device.wait(Until.hasObject(By.textContains("現在のモードのまま使用できます")), 10_000) ||
            error("no notice of the failed switch; on screen: ${screenTexts()}")
    }

    private fun passwordField(): BySelector = By.clazz("android.widget.EditText").hasChild(By.text("パスワード"))

    private fun unlock() {
        val field = device.wait(Until.findObject(passwordField()), 15_000)
            ?: error("no lock screen; on screen: ${screenTexts()}")
        field.text = PASSWORD
        tap(By.text("解除"))
        device.wait(Until.gone(passwordField()), 10_000) || error("still locked; on screen: ${screenTexts()}")
        device.waitForIdle()
    }

    private fun tap(selector: BySelector) {
        val target = device.wait(Until.findObject(selector), 10_000)
            ?: error("not on screen: $selector; on screen: ${screenTexts()}")
        target.click()
        device.waitForIdle()
        Thread.sleep(500)
    }

    private fun screenTexts(): String {
        val dump = java.io.ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString("UTF-8")
        return Regex("""(?:text|content-desc)="([^"]+)"""").findAll(dump).map { it.groupValues[1] }.toList().toString()
    }

    /** The application's coordinator has a private setter; the test swaps it without changing the app. */
    private fun setCoordinator(coordinator: AndroidModeSwitchCoordinator) {
        FutachaApplication::class.java.getDeclaredField("modeSwitchCoordinator").apply { isAccessible = true }
            .set(app, coordinator)
    }

    private fun switchProfileInStore(target: ExperienceProfile) {
        val profiles = app.experienceProfileStore
        val current = profiles.readActiveProfile()
        if (current == target) return
        kotlinx.coroutines.runBlocking { profiles.readJournal()?.let { profiles.completeSwitch(it) } }
        kotlinx.coroutines.runBlocking { profiles.completeSwitch(profiles.persistRequestedProfile(profiles.beginSwitch(current, target))) }
    }

    private companion object {
        const val PASSWORD = "audit-password"
    }
}
