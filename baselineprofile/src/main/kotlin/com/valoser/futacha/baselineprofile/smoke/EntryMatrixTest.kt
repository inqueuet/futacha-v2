package com.valoser.futacha.baselineprofile.smoke

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.baselineprofile.FutachaProfile
import com.valoser.futacha.baselineprofile.TARGET_PACKAGE
import com.valoser.futacha.baselineprofile.click
import com.valoser.futacha.baselineprofile.launchTarget
import com.valoser.futacha.baselineprofile.openTutorialThread
import com.valoser.futacha.baselineprofile.visibleSemantics
import com.valoser.futacha.baselineprofile.waitFor
import com.valoser.futacha.baselineprofile.waitForProfileRoot
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 12, 12-3 (c): the entry points that had no test in some mode (docs/archive/v2-phase12-entry-matrix.md), black box on
 * benchmarkRelease. Each test fixes today's behaviour as it is; what it saw also goes to the runner's output
 * (`futacha entry|…`).
 *
 * The thread links all point at `may.2chan.net/b/res/1364612020.htm`. ふたばー風 and ふたったー風 have that board (the
 * fixture's mix boards), としあき(仮) offers to add it, ふたちゃ offers to open it in としあき(仮) (cancelled). Opening it
 * would fetch the thread, so those tests run on an emulator in airplane mode and only check that the thread screen
 * opened. (`img.2chan.net/b/` is not used: in としあき(仮) the fixture's tutorial board sits at that address with an
 * example.com origin, which the app refuses as "Invalid Futaba board URL".) Nothing is ever sent.
 */
@RunWith(AndroidJUnit4::class)
class EntryMatrixTest {
    // ---- launcher aliases: the icon chosen in ふたちゃ's settings, then each mode started from it ----
    @Test fun classicIconFutacha() = classicIcon(FutachaProfile.FUTACHA)
    @Test fun classicIconToshiakiCompat() = classicIcon(FutachaProfile.TOSHIAKI_COMPAT)
    @Test fun classicIconFutaber() = classicIcon(FutachaProfile.FUTABER)
    @Test fun classicIconFtutter() = classicIcon(FutachaProfile.FTUTTER)

    /** Aliases the app no longer chooses (kept only to switch old installs off): what a start from one does. */
    @Test fun legacyAliasMidnight() = legacyAlias("MainActivityAliasMidnight")
    @Test fun legacyAliasToshiakiCompat() = legacyAlias("MainActivityAliasToshiakiCompat")

    // ---- the static shortcuts outside ふたちゃ: taken after the unlock, the screen stays (decision S-2) ----
    @Test fun shortcutNewFutaber() = shortcutStays(FutachaProfile.FUTABER, "new")
    @Test fun shortcutNewFtutter() = shortcutStays(FutachaProfile.FTUTTER, "new")
    @Test fun shortcutSavedToshiakiCompat() = shortcutStays(FutachaProfile.TOSHIAKI_COMPAT, "saved")
    @Test fun shortcutSavedFutaber() = shortcutStays(FutachaProfile.FUTABER, "saved")
    @Test fun shortcutSavedFtutter() = shortcutStays(FutachaProfile.FTUTTER, "saved")

    // ---- a thread link from outside; the read-aloud "continue" shortcut sends this same intent ----
    @Test fun threadLinkFutacha() = threadEntry(FutachaProfile.FUTACHA, Entry.LINK)
    @Test fun threadLinkToshiakiCompat() = threadEntry(FutachaProfile.TOSHIAKI_COMPAT, Entry.LINK)
    @Test fun threadLinkFutaber() = threadEntry(FutachaProfile.FUTABER, Entry.LINK)
    @Test fun threadLinkFtutter() = threadEntry(FutachaProfile.FTUTTER, Entry.LINK)

    // ---- a shared text with a thread address in it ----
    @Test fun sharedThreadTextFutacha() = threadEntry(FutachaProfile.FUTACHA, Entry.SHARED_TEXT)
    @Test fun sharedThreadTextToshiakiCompat() = threadEntry(FutachaProfile.TOSHIAKI_COMPAT, Entry.SHARED_TEXT)
    @Test fun sharedThreadTextFutaber() = threadEntry(FutachaProfile.FUTABER, Entry.SHARED_TEXT)
    @Test fun sharedThreadTextFtutter() = threadEntry(FutachaProfile.FTUTTER, Entry.SHARED_TEXT)

    // ---- a watch-word notification with one match: tapping it opens that thread ----
    @Test fun watchAlertOneMatchFutacha() = threadEntry(FutachaProfile.FUTACHA, Entry.NOTIFICATION)
    @Test fun watchAlertOneMatchToshiakiCompat() = threadEntry(FutachaProfile.TOSHIAKI_COMPAT, Entry.NOTIFICATION)
    @Test fun watchAlertOneMatchFutaber() = threadEntry(FutachaProfile.FUTABER, Entry.NOTIFICATION)
    @Test fun watchAlertOneMatchFtutter() = threadEntry(FutachaProfile.FTUTTER, Entry.NOTIFICATION)

    // ---- an あいもげ thread link (あいもげ is on in every Android build); the offers are cancelled ----
    @Test fun aimogeLinkFutacha() = aimogeLink(FutachaProfile.FUTACHA)
    @Test fun aimogeLinkToshiakiCompat() = aimogeLink(FutachaProfile.TOSHIAKI_COMPAT)
    @Test fun aimogeLinkFutaber() = aimogeLink(FutachaProfile.FUTABER)
    @Test fun aimogeLinkFtutter() = aimogeLink(FutachaProfile.FTUTTER)

    // ---- AppFunctions (Android 16): one safe function through the system's own runner ----
    @Test fun appFunctionFutacha() = appFunction(FutachaProfile.FUTACHA)
    @Test fun appFunctionToshiakiCompat() = appFunction(FutachaProfile.TOSHIAKI_COMPAT)
    @Test fun appFunctionFutaber() = appFunction(FutachaProfile.FUTABER)
    @Test fun appFunctionFtutter() = appFunction(FutachaProfile.FTUTTER)

    private enum class Entry { LINK, SHARED_TEXT, NOTIFICATION }

    /**
     * Today: ふたちゃ offers to open it in としあき(仮), としあき(仮) and ふたばー風 offer to add the board and open it, and
     * ふたったー風 says it cannot read the address (a toast, not seen here) and stays on its board list. Every offer is
     * cancelled, so nothing is fetched; airplane mode on an emulator all the same.
     */
    private fun aimogeLink(profile: FutachaProfile) = smokeJourney(profile) { device ->
        val offline = isEmulator(device)
        if (offline) device.executeShellCommand("cmd connectivity airplane-mode enable")
        try {
            startView(device, AIMOGE_THREAD_URL)
            val offer = when (profile) {
                FutachaProfile.FUTACHA -> By.textContains("この板はふたちゃに登録されていません")
                FutachaProfile.TOSHIAKI_COMPAT -> By.textContains("を板一覧へ追加してスレッドを開きますか")
                FutachaProfile.FUTABER -> By.textContains("を板一覧に追加して開きますか")
                FutachaProfile.FTUTTER -> null
            }
            if (offer != null) {
                val offered = device.wait(Until.hasObject(offer), 10_000)
                record(profile, "aimoge", "offer=$offered visible=${visibleSemantics(device)}")
                check(offered) { "${profile.name}: no offer for the あいもげ link" }
                click(device, By.text("キャンセル"), "キャンセル")
            } else {
                Thread.sleep(3_000)
                record(profile, "aimoge", "visible=${visibleSemantics(device)}")
            }
            waitForProfileRoot(device, profile)
        } finally {
            if (offline) device.executeShellCommand("cmd connectivity airplane-mode disable")
        }
    }

    /**
     * `cmd app_function execute-app-function` calls the app's AppFunctionService as an assistant would. ふたちゃ takes
     * the command and, with AI app control off (the default), says so; the other modes refuse it as not theirs and
     * leave the screen as it is.
     */
    private fun appFunction(profile: FutachaProfile) {
        assumeTrue("AppFunctions need Android 16", android.os.Build.VERSION.SDK_INT >= 36)
        smokeJourney(profile) { device ->
            val result = device.executeShellCommand(
                "cmd app_function execute-app-function --package $TARGET_PACKAGE --function open_saved_threads --parameters {}"
            )
            val status = Regex(""""status":\s*\[\s*"([a-z_]+)"""").find(result)?.groupValues?.get(1)
            Thread.sleep(3_000)
            record(profile, "app-function", "status=$status visible=${visibleSemantics(device)}")
            if (profile == FutachaProfile.FUTACHA) {
                check(status == "accepted_pending_execution") { "ふたちゃ: $result" }
                waitFor(device, By.textContains("AIアプリ操作は設定でOFFです"), "AIアプリ操作がOFFの案内")
                click(device, By.text("OK"), "OK")
            } else {
                check(status == "inactive_profile") { "${profile.name}: $result" }
            }
            waitForProfileRoot(device, profile)
        }
    }

    private fun classicIcon(profile: FutachaProfile) = smokeJourney(FutachaProfile.FUTACHA) { device ->
        try {
            openSettingsFromBoardRoot(device, FutachaProfile.FUTACHA)
            scrollAndClick(device, By.text("表示"), "表示")
            scrollAndClick(device, By.text("クラシック"), "クラシック")
            // From API 33 the alias changes once the app is no longer on screen (a change closes the task).
            leaveAndWaitForAlias(device, CLASSIC)
            if (profile != FutachaProfile.FUTACHA) {
                // The fixture switches as the app does, keeping the chosen icon.
                seedSmokeFixture(device, profile)
                Thread.sleep(4_000)
                // API 36 reopens the app by itself after the switch; API 35 does not (12-1, finding 1).
                if (!device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).depth(0)), 6_000)) launchTarget(device)
                waitForProfileRoot(device, profile)
                record(profile, "classic","afterSwitch alias=${launcherAlias(device)}")
                leaveAndWaitForAlias(device, CLASSIC)
            }
            device.executeShellCommand("am force-stop $TARGET_PACKAGE")
            launchTarget(device)
            waitForProfileRoot(device, profile)
            record(profile, "classic", "started alias=${launcherAlias(device)}")
            check(launcherAlias(device).endsWith(CLASSIC)) { "${profile.name}: started from ${launcherAlias(device)}" }
        } finally {
            restoreLauncherDefaults(device)
        }
    }

    private fun legacyAlias(alias: String) = smokeJourney(FutachaProfile.FUTACHA) { device ->
        try {
            device.executeShellCommand("am force-stop $TARGET_PACKAGE")
            assumeTrue("the shell may not change this app's launcher aliases here", setOnlyAliasEnabled(device, alias))
            device.executeShellCommand("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $TARGET_PACKAGE/.$alias")
            Thread.sleep(6_000)
            val inFront = device.hasObject(By.pkg(TARGET_PACKAGE).depth(0))
            record(FutachaProfile.FUTACHA, alias, "inFront=$inFront aliasAfter=${launcherAlias(device)} visible=${visibleSemantics(device)}")
            // Whatever the first start did, the launcher must end on the chosen icon and start the app from it.
            device.pressHome()
            Thread.sleep(2_000)
            check(launcherAlias(device).endsWith(CURRENT)) { "$alias: the launcher stayed on ${launcherAlias(device)}" }
            launchTarget(device)
            waitForProfileRoot(device, FutachaProfile.FUTACHA)
        } finally {
            restoreLauncherDefaults(device)
        }
    }

    private fun shortcutStays(profile: FutachaProfile, shortcut: String) = smokeJourney(profile) { device ->
        openTutorialThread(device, profile)
        startView(device, "futacha://shortcut/$shortcut")
        Thread.sleep(2_000)
        device.waitForIdle()
        val stayed = isTutorialThread(device)
        record(profile, "shortcut-$shortcut", "stayedOnThread=$stayed visible=${visibleSemantics(device)}")
        check(stayed) { "${profile.name}: the $shortcut shortcut left the thread" }
    }

    private fun threadEntry(profile: FutachaProfile, entry: Entry) {
        if (profile != FutachaProfile.FUTACHA) {
            assumeTrue("needs an emulator in airplane mode (the thread would be fetched)", isEmulator(smokeDevice))
        }
        smokeJourney(profile) { device ->
            if (profile == FutachaProfile.FTUTTER) {
                // The 2chan boards are registered the same way as for ふたばー風 (the fixture's mix boards).
                seedSmokeFixture(device, profile, "--ez withMixBoards true")
                Thread.sleep(4_000)
                launchTarget(device)
                waitForProfileRoot(device, profile)
            }
            val offline = isEmulator(device)
            if (offline) device.executeShellCommand("cmd connectivity airplane-mode enable")
            try {
                send(device, entry)
                expectThread(device, profile, entry)
            } finally {
                if (offline) device.executeShellCommand("cmd connectivity airplane-mode disable")
            }
        }
    }

    private fun send(device: UiDevice, entry: Entry) {
        when (entry) {
            Entry.LINK -> startView(device, THREAD_URL)
            Entry.SHARED_TEXT -> {
                shareToApp(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "見て $THREAD_URL"))
                waitAppInFront(device)
            }
            Entry.NOTIFICATION -> {
                val output = device.executeShellCommand(
                    "am broadcast -W -a com.valoser.futacha.action.POST_BENCHMARK_WATCH_ALERT " +
                        "--es boardUrl $BOARD_URL -n $TARGET_PACKAGE/.BenchmarkWatchAlertReceiver"
                )
                check("result=-1" in output) { "The watch alert was not posted: $output" }
                device.pressHome()
                device.openNotification()
                val alert = By.pkg("com.android.systemui").text("監視ワードに一致しました")
                waitFor(device, alert, "監視ワードの通知")
                click(device, alert, "監視ワードの通知")
                waitAppInFront(device)
            }
        }
    }

    private fun expectThread(device: UiDevice, profile: FutachaProfile, entry: Entry) {
        val tag = entry.name.lowercase()
        when (profile) {
            FutachaProfile.FUTACHA -> {
                // ふたちゃ has only the tutorial board: it offers to open the thread in としあき(仮). Cancelled here.
                val offer = By.textContains("この板はふたちゃに登録されていません")
                val offered = device.wait(Until.hasObject(offer), 10_000)
                record(profile, tag, "switchOffer=$offered visible=${visibleSemantics(device)}")
                check(offered) { "ふたちゃ: no offer to open the thread in としあき(仮)" }
                click(device, By.text("キャンセル"), "キャンセル")
                waitForProfileRoot(device, profile)
            }
            FutachaProfile.TOSHIAKI_COMPAT -> {
                // The board is not registered here: it offers to add it and open the thread.
                val offer = By.textContains("を板一覧へ追加してスレッドを開きますか")
                val offered = device.wait(Until.hasObject(offer), 10_000)
                record(profile, tag, "addBoardOffer=$offered visible=${visibleSemantics(device)}")
                check(offered) { "としあき(仮): no offer to add the board" }
                click(device, By.text("追加して開く"), "追加して開く")
                val opened = device.wait(Until.hasObject(By.text("No.1364612020")), 15_000)
                record(profile, tag, "threadScreen=$opened visible=${visibleSemantics(device)}")
                check(opened) { "としあき(仮): the thread screen did not open" }
            }
            FutachaProfile.FUTABER -> {
                // Its board list is a drawer; a link opens the thread behind it when the drawer is open.
                val drawer = device.wait(Until.hasObject(By.text("まとめカタログ")), 3_000)
                if (drawer) device.pressBack()
                val opened = device.wait(Until.hasObject(By.desc("スレッドを更新")), 15_000)
                record(profile, tag, "drawerWasOpen=$drawer threadScreen=$opened visible=${visibleSemantics(device)}")
                check(opened) { "ふたばー風: the thread screen did not open" }
            }
            FutachaProfile.FTUTTER -> {
                val opened = device.wait(Until.hasObject(By.desc("レス検索")), 15_000)
                record(profile, tag, "threadScreen=$opened visible=${visibleSemantics(device)}")
                check(opened) { "ふたったー風: the thread screen did not open" }
            }
        }
    }

    private fun leaveAndWaitForAlias(device: UiDevice, alias: String) {
        device.pressHome()
        val deadline = System.currentTimeMillis() + 10_000
        while (!launcherAlias(device).endsWith(alias) && System.currentTimeMillis() < deadline) Thread.sleep(500)
    }

    private fun launcherAlias(device: UiDevice): String = device.executeShellCommand(
        "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $TARGET_PACKAGE"
    ).lineSequence().map(String::trim).firstOrNull { it.startsWith("$TARGET_PACKAGE/") } ?: "none"

    /**
     * Sets the aliases from the shell. Only where the shell may change another app's components (an emulator image);
     * a real device refuses it for a build that is not debuggable (SecurityException). Returns false there.
     */
    private fun setOnlyAliasEnabled(device: UiDevice, alias: String): Boolean = ALIASES.all { name ->
        val state = if (name == alias) "enable" else "disable"
        "Exception" !in device.executeShellCommand("pm $state $TARGET_PACKAGE/.$name")
    }

    /** pm clear leaves the launcher aliases as they are; the next journey must start from the default one. */
    private fun restoreLauncherDefaults(device: UiDevice) {
        device.executeShellCommand("am force-stop $TARGET_PACKAGE")
        // Through the app's own fixture receiver: the shell may not change the aliases on a real device.
        seedSmokeFixture(device, FutachaProfile.FUTACHA, "--ez restoreLauncherDefaults true")
        // A real device (Samsung, API 36) closes the app's task a moment after its launcher alias changes; a journey
        // started at once lost its window to that. Wait until the change is seen, then a little more.
        val deadline = System.currentTimeMillis() + 10_000
        while (!launcherAlias(device).endsWith(CURRENT) && System.currentTimeMillis() < deadline) Thread.sleep(500)
        Thread.sleep(3_000)
    }

    private fun isTutorialThread(device: UiDevice): Boolean =
        device.hasObject(By.textContains("ここは操作を試すサンプル板です")) || device.hasObject(By.textContains("テスト1"))

    private fun record(profile: FutachaProfile, entry: String, what: String) {
        val line = "futacha entry|${profile.name}|$entry|$what"
        println(line)
        InstrumentationRegistry.getInstrumentation()
            .sendStatus(2, android.os.Bundle().apply { putString("futacha-entry", line.take(900)) })
    }

    private companion object {
        const val BOARD_URL = "https://may.2chan.net/b/"
        const val THREAD_URL = "https://may.2chan.net/b/res/1364612020.htm"
        const val AIMOGE_THREAD_URL = "https://nijiurachan.net/b/smoke/thread/00000000-0000-4000-8000-000000000001"
        const val CURRENT = "MainActivityAliasCurrent"
        const val CLASSIC = "MainActivityAliasClassic"
        val ALIASES = listOf(CURRENT, CLASSIC, "MainActivityAliasMidnight", "MainActivityAliasToshiakiCompat")
    }
}
