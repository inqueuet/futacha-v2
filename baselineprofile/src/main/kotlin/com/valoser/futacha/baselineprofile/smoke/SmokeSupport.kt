package com.valoser.futacha.baselineprofile.smoke

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.valoser.futacha.baselineprofile.FutachaProfile
import com.valoser.futacha.baselineprofile.TARGET_PACKAGE
import com.valoser.futacha.baselineprofile.dismissTransientDialogs
import com.valoser.futacha.baselineprofile.launchTarget
import com.valoser.futacha.baselineprofile.normalizeToBoardRoot
import com.valoser.futacha.baselineprofile.waitForProfileRoot
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue

/*
 * Phase 12, 12-1: black-box smoke journeys on the R8-strict benchmarkRelease build. Only what is on screen (text,
 * description) is used; no app class is called. No network, no real site, no send or post button.
 */

/** Runs only when asked (`futacha.smoke=true`), so profile generation and benchmarks never pick these up. */
internal fun assumeSmokeRun() {
    val args = InstrumentationRegistry.getArguments()
    assumeTrue("smoke journeys run only with futacha.smoke=true", args.getString("futacha.smoke") == "true")
}

internal val smokeDevice: UiDevice get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

/** Whether the notification shade (or the lock screen, which lives in the same window) has the input focus. */
private fun shadeHasFocus(device: UiDevice): Boolean =
    device.executeShellCommand("dumpsys window").lineSequence()
        .firstOrNull { "mCurrentFocus=" in it }.orEmpty().contains("NotificationShade")

/**
 * Closes the notification shade, and checks it closed. The only way the journeys close it. On a moto g13 (Android 14)
 * `cmd statusbar collapse`, Back and a swipe up all left an open shade open: every journey after one that opened it
 * (a notification's stop button, the watch alert) timed out behind it, 68 of 86. Turning the screen off and on
 * closes it there. A shade that stays open fails here with that reason, not as a later wait that ran out.
 */
internal fun closeNotificationShade(device: UiDevice) {
    device.executeShellCommand("cmd statusbar collapse")
    if (!shadeHasFocus(device)) return
    device.sleep()
    Thread.sleep(1_000)
    device.wakeUp()
    device.executeShellCommand("wm dismiss-keyguard")
    Thread.sleep(1_000)
    check(!shadeHasFocus(device)) { "The notification shade stays open over the app" }
}

/** Errors that mean R8 or resources broke something; none may appear in the app's log during a journey. */
internal val SMOKE_FATAL_PATTERNS = listOf(
    "FATAL EXCEPTION", "Fatal signal", "ClassNotFoundException", "NoClassDefFoundError", "NoSuchMethodException",
    "NoSuchMethodError", "NoSuchFieldError", "InstantiationException", "VerifyError", "AbstractMethodError",
    "ExceptionInInitializerError", "Resources\$NotFoundException", "Serializer for class"
)

/**
 * One journey: clears the app, seeds the benchmark fixture for [profile], starts it at its board list, runs [body],
 * then checks the crash buffer and the app's own log lines for [SMOKE_FATAL_PATTERNS].
 */
/** [clearData] false keeps the app's data (12-2: a --local-testing install keeps its split APKs in the app's files). */
internal fun smokeJourney(profile: FutachaProfile, clearData: Boolean = true, body: (UiDevice) -> Unit) {
    assumeSmokeRun()
    val device = smokeDevice
    // A real device turns its screen off between journeys; the taps of a journey keep it on afterwards.
    device.wakeUp()
    // A journey that failed with the notification shade open must not leave the next one behind it.
    closeNotificationShade(device)
    device.executeShellCommand("am force-stop $TARGET_PACKAGE")
    if (clearData) device.executeShellCommand("pm clear $TARGET_PACKAGE")
    // pm clear also takes back runtime permissions; the read-aloud and watch journeys need the notification one.
    device.executeShellCommand("pm grant $TARGET_PACKAGE android.permission.POST_NOTIFICATIONS")
    device.executeShellCommand("logcat -c -b main -b system -b crash")
    seedSmokeFixture(device, profile)
    launchTarget(device)
    dismissTransientDialogs(device)
    waitForProfileRoot(device, profile)
    normalizeToBoardRoot(device, profile)
    val before = currentPids(device)
    try {
        body(device)
    } finally {
        closeNotificationShade(device)
        assertNoFatalLog(device, before + currentPids(device) + startedPids(device))
    }
}

internal fun seedSmokeFixture(device: UiDevice, profile: FutachaProfile, extra: String = "") {
    // pm clear leaves the package stopped; an explicit broadcast must include stopped packages to reach it.
    val output = device.executeShellCommand(
        "am broadcast -W -f 0x20 -a com.valoser.futacha.action.SEED_BENCHMARK_FIXTURE " +
            "--es profile ${profile.name} " +
            (if (profile == FutachaProfile.FUTABER) "--ez withMixBoards true " else "") +
            "$extra -n $TARGET_PACKAGE/.BenchmarkFixtureReceiver"
    )
    check("result=-1" in output) { "Failed to seed the smoke fixture: $output" }
}

/**
 * The one line allowed through: the app leaves out `play-services-ads-identifier` on purpose (Phase 11, A2: no
 * advertising ID is sent), and Firebase Analytics catches the missing class itself and logs it under its `FA` tag.
 * Only that tag and that class pass; any other missing class still fails the journey.
 */
private fun isExpectedLogLine(line: String): Boolean =
    Regex("""\s[EWI] FA\s*:""").containsMatchIn(line) &&
        "Lcom/google/android/gms/ads/identifier/AdvertisingIdClient;" in line &&
        listOf("ClassNotFoundException", "NoClassDefFoundError").any { it in line } &&
        SMOKE_FATAL_PATTERNS.filter { it != "NoClassDefFoundError" && it != "ClassNotFoundException" }.none { it in line }

private fun currentPids(device: UiDevice): Set<String> =
    device.executeShellCommand("pidof $TARGET_PACKAGE").trim().split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()

/**
 * Every process of the app the system started since the log was cleared (its own "Start proc <pid>:<name>/..." lines).
 * One that started and ended between the two looks at the running processes (a crash in a restart, the `:ai` or widget
 * process) was in neither, and its missing class or resource passed.
 */
private fun startedPids(device: UiDevice): Set<String> =
    Regex("""Start proc (\d+):${Regex.escape(TARGET_PACKAGE)}[:/]""")
        .findAll(device.executeShellCommand("logcat -d -b system -s ActivityManager")).map { it.groupValues[1] }.toSet()

private fun assertNoFatalLog(device: UiDevice, pids: Set<String>) {
    // No process to read the log of is not a clean log.
    assertTrue("no process of $TARGET_PACKAGE was seen during the journey", pids.isNotEmpty())
    val crash = device.executeShellCommand("logcat -d -b crash")
        .lineSequence().filter { TARGET_PACKAGE in it || pids.any { pid -> " $pid " in it } }.toList()
    val own = pids.flatMap { pid -> device.executeShellCommand("logcat -d -b main -b system --pid=$pid").lines() }
    val bad = (crash + own)
        .filter { line -> SMOKE_FATAL_PATTERNS.any { it in line } && !isExpectedLogLine(line) }
        .distinct()
    assertTrue("fatal log lines in ${TARGET_PACKAGE}:\n" + bad.take(20).joinToString("\n"), bad.isEmpty())
}
