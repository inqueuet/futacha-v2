package com.valoser.futacha.baselineprofile.smoke

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.baselineprofile.FutachaProfile
import com.valoser.futacha.baselineprofile.TARGET_PACKAGE
import com.valoser.futacha.baselineprofile.dismissTransientDialogs
import com.valoser.futacha.baselineprofile.launchTarget
import com.valoser.futacha.baselineprofile.normalizeToBoardRoot
import com.valoser.futacha.baselineprofile.waitFor
import com.valoser.futacha.baselineprofile.waitForProfileRoot
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 14 stage 0 (plan 12-A7, design 2-2): how long a cold start takes until the catalog can be used.
 *
 * `am start` time ends at the first frame. Work that moved behind it (a large history, a migration) would not show
 * there, so this measures to the first thread of the tutorial board's catalog being on screen, and then opens it to
 * prove the catalog takes a tap. One run: force-stop, start the launcher alias, tap the tutorial board when the board
 * list shows it, stop the clock when the catalog's first thread is found.
 *
 * UiAutomator normally waits for the UI to be idle before every lookup. With that wait the first trial (2026-12-09)
 * took 1.2 s to see a window the system reports after 0.27 s, in three to seven lookups, so the number was mostly the
 * harness. During the measured part the idle wait is therefore off and the app is started with an intent, not a shell
 * command; a lookup then takes tens of milliseconds, the same in every build. The numbers compare builds on one
 * device and are not an absolute time. The app's data is kept (no pm clear): tools/dev/
 * catalog-ready.sh restores a data archive first when the large case is measured. Only the seeded tutorial board is
 * used; nothing is fetched or sent.
 *
 * Runs only with futacha.smoke=true and futacha.catalogReady=true. `futacha.catalogReady.runs` (default 5) and
 * `futacha.catalogReady.profiles` (comma separated, default all four). Each profile's times are reported as an
 * instrumentation status `catalogReady.<PROFILE>` and a `futacha-catalog-ready` log line.
 */
@RunWith(AndroidJUnit4::class)
class CatalogReadyTimingTest {
    @Test fun coldStartToTheFirstCatalogRow() {
        assumeSmokeRun()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("runs only with futacha.catalogReady=true", args.getString("futacha.catalogReady") == "true")
        val runs = args.getString("futacha.catalogReady.runs")?.toIntOrNull() ?: 5
        val profiles = args.getString("futacha.catalogReady.profiles")
            ?.split(',')?.map { FutachaProfile.valueOf(it.trim()) }
            ?: FutachaProfile.entries
        val device = smokeDevice
        device.wakeUp()
        device.executeShellCommand("cmd statusbar collapse")
        for (profile in profiles) {
            prepare(device, profile)
            val phases = mutableListOf<Phases>()
            val times = (1..runs).map { measure(device, profile, phases) }
            report(profile, times, phases)
        }
    }

    /** The mode with only the tutorial board, at its board list, then stopped: every run starts from there. */
    private fun prepare(device: UiDevice, profile: FutachaProfile) {
        device.executeShellCommand("am force-stop $TARGET_PACKAGE")
        device.executeShellCommand("pm grant $TARGET_PACKAGE android.permission.POST_NOTIFICATIONS")
        seedSmokeFixture(device, profile)
        launchTarget(device)
        dismissTransientDialogs(device)
        waitForProfileRoot(device, profile)
        normalizeToBoardRoot(device, profile)
        // One unmeasured pass, so the first measured run is not the only one that also loads the catalog's cache.
        openCatalogAndThread(device, profile, timed = false)
        backToBoardRoot(device, profile)
    }

    /** Where one run's time went: all from the launch command, in ms; -1 when the step did not happen. */
    private data class Phases(val boardList: Long, val tapped: Long, val passes: Int)

    private fun measure(device: UiDevice, profile: FutachaProfile, phases: MutableList<Phases>): Long {
        device.executeShellCommand("am force-stop $TARGET_PACKAGE")
        SystemClock.sleep(1_000)
        // Phase 14 stage 3 (the two humps of 12-A7): the history refresh that a start enqueues may still run when the
        // app is stopped; JobScheduler then starts the job again at once, and the process with it, so about half of
        // the runs launched into a process up a second already (some 200 ms quicker to the board list). Stopped
        // again until no process is left, every run is a cold start.
        repeat(5) {
            if (device.executeShellCommand("pidof $TARGET_PACKAGE").isBlank()) return@repeat
            device.executeShellCommand("am force-stop $TARGET_PACKAGE")
            SystemClock.sleep(1_000)
        }
        check(device.executeShellCommand("pidof $TARGET_PACKAGE").isBlank()) { "$TARGET_PACKAGE kept being started" }
        val component = device.executeShellCommand(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN " +
                "-c android.intent.category.LAUNCHER $TARGET_PACKAGE"
        ).lineSequence().map(String::trim).first { it.startsWith("$TARGET_PACKAGE/") }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName.unflattenFromString(component))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val configurator = Configurator.getInstance()
        val idleTimeout = configurator.waitForIdleTimeout
        val elapsed = try {
            configurator.waitForIdleTimeout = 0
            val start = SystemClock.uptimeMillis()
            InstrumentationRegistry.getInstrumentation().context.startActivity(intent)
            openCatalogAndThread(device, profile, timed = true, start = start, phases = phases) {
                configurator.waitForIdleTimeout = idleTimeout
            }
        } finally {
            configurator.waitForIdleTimeout = idleTimeout
        }
        backToBoardRoot(device, profile)
        return elapsed
    }

    /**
     * Taps the tutorial board once the board list shows it and returns the time at which the catalog's first thread
     * was found; then opens that thread, which fails the run when the catalog does not take the tap.
     */
    private fun openCatalogAndThread(
        device: UiDevice,
        profile: FutachaProfile,
        timed: Boolean,
        start: Long = SystemClock.uptimeMillis(),
        phases: MutableList<Phases>? = null,
        afterClock: () -> Unit = {}
    ): Long {
        val row = catalogRow(profile)
        val board = By.text(BOARD)
        val deadline = start + 30_000
        var tapped = false
        var found = -1L
        var boardList = -1L
        var tappedAt = -1L
        var passes = 0
        while (SystemClock.uptimeMillis() < deadline) {
            passes++
            // Each lookup is a round trip to the app's accessibility tree (some 40 ms): after the tap only the row is
            // looked for, and before it the row only where a start can open the catalog by itself (ふたばー風).
            if ((tapped || profile == FutachaProfile.FUTABER || !timed) && device.hasObject(row)) {
                found = SystemClock.uptimeMillis() - start; break
            }
            if (!tapped && boardListShown(device, profile)) {
                if (boardList < 0) boardList = SystemClock.uptimeMillis() - start
                try {
                    device.findObject(board)?.let {
                        it.click(); tapped = true; tappedAt = SystemClock.uptimeMillis() - start
                    }
                } catch (_: StaleObjectException) {
                    // The list recomposed between the lookup and the tap: look again on the next pass.
                }
            } else if (!timed) {
                dismissTransientDialogs(device)
            }
        }
        check(found >= 0) { "${profile.name}: the catalog's first thread did not appear within 30 s" }
        phases?.add(Phases(boardList, tappedAt, passes))
        afterClock()
        // Not timed: the catalog must take a tap. Tapped at once after a cold start, ふたばー風 showed "スレッドが
        // 見つかりませんでした" for the tutorial thread once (2026-12-09, noted in the Phase 14 result for stage 1), so
        // the tap waits for the catalog to settle and a thread that failed to load is reloaded once.
        // futacha.catalogReady.tapAtOnce=true taps without that wait, to look for the failure again.
        if (InstrumentationRegistry.getArguments().getString("futacha.catalogReady.tapAtOnce") != "true") device.waitForIdle()
        try {
            device.findObject(row).click()
        } catch (_: StaleObjectException) {
            waitFor(device, row, "${profile.name} catalog row").click()
        }
        val marker = threadMarker(profile)
        if (!device.wait(Until.hasObject(marker), 5_000)) {
            device.findObject(By.text("再読み込み"))?.let {
                Log.w("futacha-catalog-ready", "${profile.name}: the thread did not load at the first tap; reloading")
                it.click()
            }
        }
        waitFor(device, marker, "${profile.name} thread")
        return found
    }

    /** The catalog also shows the board's name (its title), so the board row counts only on the board list. */
    private fun boardListShown(device: UiDevice, profile: FutachaProfile): Boolean = when (profile) {
        FutachaProfile.FUTACHA -> device.hasObject(By.desc("履歴を開く")) && device.hasObject(By.text(BOARD))
        FutachaProfile.TOSHIAKI_COMPAT ->
            device.hasObject(By.desc("ドロワー")) && !device.hasObject(By.desc("戻る")) && device.hasObject(By.text(BOARD))
        FutachaProfile.FUTABER -> device.hasObject(By.text("掲示板")) && device.hasObject(By.text(BOARD))
        FutachaProfile.FTUTTER -> device.hasObject(By.text("板追加")) && device.hasObject(By.text(BOARD))
    }

    private fun catalogRow(profile: FutachaProfile): BySelector = when (profile) {
        FutachaProfile.FUTACHA, FutachaProfile.FTUTTER -> By.text("チュートリアル")
        FutachaProfile.TOSHIAKI_COMPAT -> By.desc("チュートリアル")
        FutachaProfile.FUTABER -> By.descContains("チュートリアル、")
    }

    private fun threadMarker(profile: FutachaProfile): BySelector = when (profile) {
        FutachaProfile.FUTACHA -> By.desc("返信")
        FutachaProfile.TOSHIAKI_COMPAT -> By.desc("書き込み")
        FutachaProfile.FUTABER -> By.descContains("No.")
        FutachaProfile.FTUTTER -> By.textStartsWith("No.")
    }

    private fun backToBoardRoot(device: UiDevice, profile: FutachaProfile) {
        device.pressBack()
        device.waitForIdle()
        if (profile == FutachaProfile.TOSHIAKI_COMPAT) {
            // Its catalog has the drawer button and no back button, like its board list: leave the catalog first.
            waitFor(device, By.textContains(BOARD), "としあき(仮) catalog")
            device.pressBack()
            waitFor(device, By.desc("ドロワー"), "としあき(仮) board list")
        }
        if (profile == FutachaProfile.FUTACHA) {
            // Its catalog shows the board's name as its title, which normalizeToBoardRoot would take for the board
            // list. Every run must end on the board list, or the next cold start would open the catalog by itself.
            waitFor(device, By.textContains(BOARD), "ふたちゃ catalog")
            device.pressBack()
            waitFor(device, By.desc("履歴を開く"), "ふたちゃ board list")
        }
        normalizeToBoardRoot(device, profile)
    }

    private fun report(profile: FutachaProfile, times: List<Long>, phases: List<Phases>) {
        val sorted = times.sorted()
        val median = if (sorted.size % 2 == 1) sorted[sorted.size / 2].toDouble()
        else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
        val line = "catalog ready ms ${profile.name}: min=${sorted.first()} median=$median max=${sorted.last()} " +
            "(n=${sorted.size}) runs=${times.joinToString(",")} " +
            "phases(boardList/tapped/passes)=" +
            phases.joinToString(",") { "${it.boardList}/${it.tapped}/${it.passes}" }
        Log.i("futacha-catalog-ready", line)
        InstrumentationRegistry.getInstrumentation()
            .sendStatus(0, Bundle().apply { putString("catalogReady.${profile.name}", line) })
    }

    private companion object {
        const val BOARD = "チュートリアル＠ふたちゃ"
    }
}
