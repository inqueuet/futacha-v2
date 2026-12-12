package com.valoser.futacha.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.ByteArrayOutputStream

internal const val TARGET_PACKAGE = "com.valoser.futacha"
internal const val BENCHMARK_ITERATIONS = 10

enum class FutachaProfile {
    FUTACHA,
    TOSHIAKI_COMPAT,
    FUTABER,
    FTUTTER
}

internal fun MacrobenchmarkScope.runCriticalNavigation(profile: FutachaProfile) {
    when (profile) {
        FutachaProfile.FUTACHA -> runFutachaNavigation()
        FutachaProfile.TOSHIAKI_COMPAT -> runToshiakiCompatNavigation()
        FutachaProfile.FUTABER -> runFutaberNavigation()
        FutachaProfile.FTUTTER -> runFtutterNavigation()
    }
}

internal fun ensureProfile(profile: FutachaProfile, largeThreadPosts: Int = 0) {
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    seedBenchmarkFixture(device, profile, largeThreadPosts)
    launchTarget(device)
    dismissTransientDialogs(device)
    waitForProfileRoot(device, profile)
    normalizeToBoardRoot(device, profile)
    // Compatibility mode records the consumed change-log version asynchronously.
    // Let that tiny preference write settle before BaselineProfileRule force-stops
    // the target process for its first collection iteration.
    Thread.sleep(1_000)
    device.pressHome()
}

internal fun seedBenchmarkFixture(device: UiDevice, profile: FutachaProfile, largeThreadPosts: Int) {
    val output = device.executeShellCommand(
        "am broadcast -W " +
            "-a com.valoser.futacha.action.SEED_BENCHMARK_FIXTURE " +
            "--es profile ${profile.name} " +
            "--ei largeThreadPosts $largeThreadPosts " +
            (if (profile == FutachaProfile.FUTABER) "--ez withMixBoards true " else "") +
            "-n $TARGET_PACKAGE/.BenchmarkFixtureReceiver"
    )
    check("result=-1" in output) { "Failed to seed benchmark fixture: $output" }
}

private fun MacrobenchmarkScope.runFutachaNavigation() {
    val device = device
    normalizeToBoardRoot(device, FutachaProfile.FUTACHA)
    waitFor(device, By.desc("履歴を開く"), "ふたちゃ板一覧")
    clickText(device, "チュートリアル＠ふたちゃ")
    clickText(device, "チュートリアル")
    waitFor(device, By.desc("返信"), "ふたちゃスレッド")
    device.swipe(
        device.displayWidth / 2,
        device.displayHeight * 3 / 4,
        device.displayWidth / 2,
        device.displayHeight / 4,
        12
    )
    device.waitForIdle()
    device.pressBack()
    waitFor(device, By.textContains("チュートリアル＠ふたちゃ"), "ふたちゃカタログ")
    device.pressBack()
    waitFor(device, By.desc("履歴を開く"), "ふたちゃ板一覧への復帰")
}

private fun MacrobenchmarkScope.runToshiakiCompatNavigation() {
    val device = device
    dismissTransientDialogs(device)
    normalizeToBoardRoot(device, FutachaProfile.TOSHIAKI_COMPAT)
    waitFor(device, By.desc("ドロワー"), "としあき(仮)板一覧")
    clickText(device, "チュートリアル＠ふたちゃ")
    click(device, By.desc("チュートリアル"), "チュートリアル")
    waitFor(device, By.desc("書き込み"), "としあき(仮)スレッド")
    device.swipe(
        device.displayWidth / 2,
        device.displayHeight * 3 / 4,
        device.displayWidth / 2,
        device.displayHeight / 4,
        12
    )
    device.waitForIdle()
    device.pressBack()
    waitFor(device, By.textContains("チュートリアル＠ふたちゃ"), "としあき(仮)カタログ")
    device.pressBack()
    waitFor(device, By.desc("ドロワー"), "としあき(仮)板一覧への復帰")
}

private fun MacrobenchmarkScope.runFutaberNavigation() {
    normalizeToBoardRoot(device, FutachaProfile.FUTABER)
    clickText(device, "チュートリアル＠ふたちゃ")
    waitFor(device, By.desc("カタログを更新"), "ふたばー風カタログ")
    click(device, By.descContains("チュートリアル、"), "ふたばー風チュートリアル")
    // The header's visible text contains zero-width wrap opportunities; its
    // accessibility description preserves the plain post number after name/date/IP.
    waitFor(device, By.descContains("No."), "ふたばー風スレッド本文")
    scrollThread(device)
    click(device, By.desc("画像一覧"), "ふたばー風画像一覧")
    waitFor(device, By.desc("画像一覧を閉じる"), "ふたばー風画像一覧の表示")
    device.pressBack()
    // The title exposes return as an accessibility action, not a separate button.
    device.pressBack()
    waitFor(device, By.desc("カタログを更新"), "ふたばー風カタログへの復帰")
    normalizeToBoardRoot(device, FutachaProfile.FUTABER)
    // まとめカタログ: open it from the drawer so its screen is in the profile, then leave.
    click(device, By.text("まとめカタログ"), "ふたばー風まとめカタログの入口")
    waitFor(device, By.text("切替"), "ふたばー風まとめカタログ")
    device.pressBack()
    normalizeToBoardRoot(device, FutachaProfile.FUTABER)
}

private fun MacrobenchmarkScope.runFtutterNavigation() {
    normalizeToBoardRoot(device, FutachaProfile.FTUTTER)
    clickText(device, "チュートリアル＠ふたちゃ")
    waitFor(device, By.desc("板を選ぶ"), "ふたったー風カタログ")
    // The thumbnail's accessibility node disappears when its sample URL fails
    // to load. The title remains available regardless of image loading state.
    clickText(device, "チュートリアル")
    waitFor(device, By.textStartsWith("No."), "ふたったー風スレッド本文")
    scrollThread(device)
    click(device, By.desc("画像一覧"), "ふたったー風画像一覧")
    waitFor(device, By.desc("列を増やす"), "ふたったー風画像一覧の表示")
    device.pressBack()
    waitFor(device, By.desc("画像一覧"), "ふたったー風スレッドへの復帰")
    device.pressBack()
    waitFor(device, By.desc("板を選ぶ"), "ふたったー風カタログへの復帰")
    normalizeToBoardRoot(device, FutachaProfile.FTUTTER)
}

/** From the board list to the tutorial thread, ready to scroll. */
internal fun MacrobenchmarkScope.openTutorialThread(profile: FutachaProfile) = openTutorialThread(device, profile)

/** The same, on a plain [UiDevice] (the smoke journeys of 12-1 have no benchmark scope). */
internal fun openTutorialThread(device: UiDevice, profile: FutachaProfile) {
    dismissTransientDialogs(device)
    normalizeToBoardRoot(device, profile)
    clickText(device, "チュートリアル＠ふたちゃ")
    when (profile) {
        FutachaProfile.FUTACHA -> {
            clickText(device, "チュートリアル")
            waitFor(device, By.desc("返信"), "ふたちゃスレッド")
        }
        FutachaProfile.TOSHIAKI_COMPAT -> {
            click(device, By.desc("チュートリアル"), "チュートリアル")
            waitFor(device, By.desc("書き込み"), "としあき(仮)スレッド")
        }
        FutachaProfile.FUTABER -> {
            waitFor(device, By.desc("カタログを更新"), "ふたばー風カタログ")
            click(device, By.descContains("チュートリアル、"), "ふたばー風チュートリアル")
            waitFor(device, By.descContains("No."), "ふたばー風スレッド本文")
        }
        FutachaProfile.FTUTTER -> {
            waitFor(device, By.desc("板を選ぶ"), "ふたったー風カタログ")
            clickText(device, "チュートリアル")
            waitFor(device, By.textStartsWith("No."), "ふたったー風スレッド本文")
        }
    }
    device.waitForIdle()
}

/** Flings down through a large thread and a little back up. */
internal fun MacrobenchmarkScope.scrollLargeThread() {
    repeat(6) { flingThread(device, down = true) }
    repeat(2) { flingThread(device, down = false) }
}

/**
 * The post numbers on screen (audit D08). The large thread gives every repeated reply a new number, so the set
 * changes whenever the list really moved. Read only after the last fling has settled: it draws no frames.
 *
 * The numbers come from one dump of the window hierarchy, not from UiObject2 reads: in Futacha and としあき(仮) the
 * list keeps recycling nodes for a while after the fling (thumbnails arrive), so node-by-node reads went stale
 * every time. A dump is one snapshot and never throws for a recycled node.
 */
internal fun MacrobenchmarkScope.visiblePostNumbers(): Set<Long> {
    // Futacha and としあき(仮) show their toolbars (what openTutorialThread waits for) before the first post is laid out.
    device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).textContains("No.")), POST_NUMBER_WAIT_MS)
    val dump = ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString(Charsets.UTF_8.name())
    return POST_NUMBER.findAll(dump).map { it.groupValues[1].toLong() }.toSet()
}

private const val POST_NUMBER_WAIT_MS = 5_000L

/** Fails the iteration when the flings left the same posts on screen, so a run that never scrolled is not kept. */
internal fun checkThreadScrolled(before: Set<Long>, after: Set<Long>, profile: FutachaProfile) {
    check(before.isNotEmpty()) { "${profile.name}: no post number visible before scrolling" }
    check(after.isNotEmpty() && after != before) {
        "${profile.name}: the thread did not scroll (before=${before.sorted()}, after=${after.sorted()})"
    }
    // Six flings down and two up end well past the first screen of a 1,200-post thread.
    check(after.max() > before.max()) {
        "${profile.name}: the thread ended above where it started (before=${before.sorted()}, after=${after.sorted()})"
    }
}

private val POST_NUMBER = Regex("""No\.\s*(\d+)""")

/**
 * The part every mode shares (audit D09): from the board list, open the tutorial thread, scroll it once and come
 * back to the board list. [runCriticalNavigation] differs per mode (Futaber also visits the image list and まとめ
 * カタログ), so it compares builds of one mode; this journey compares modes with each other.
 */
internal fun MacrobenchmarkScope.runCommonThreadRoundTrip(profile: FutachaProfile) =
    runCommonThreadRoundTrip(device, profile)

internal fun runCommonThreadRoundTrip(device: UiDevice, profile: FutachaProfile) {
    openTutorialThread(device, profile)
    scrollThread(device)
    device.pressBack()
    if (profile == FutachaProfile.FUTABER) {
        // Futaber's thread returns to its catalog; the drawer is the board list.
        waitFor(device, By.desc("カタログを更新"), "ふたばー風カタログへの復帰")
    }
    if (profile == FutachaProfile.TOSHIAKI_COMPAT) {
        // としあき(仮)'s catalog also has the drawer button and no back button, so normalizeToBoardRoot would take it
        // for the board list: step back from the catalog first, as runToshiakiCompatNavigation does.
        waitFor(device, By.textContains("チュートリアル＠ふたちゃ"), "としあき(仮)カタログへの復帰")
        device.pressBack()
        waitFor(device, By.desc("ドロワー"), "としあき(仮)板一覧への復帰")
    }
    normalizeToBoardRoot(device, profile)
}

private fun flingThread(device: UiDevice, down: Boolean) {
    val x = device.displayWidth / 2
    val low = device.displayHeight * 4 / 5
    val high = device.displayHeight / 5
    if (down) device.swipe(x, low, x, high, 8) else device.swipe(x, high, x, low, 8)
    device.waitForIdle()
}

private fun scrollThread(device: UiDevice) {
    device.swipe(
        device.displayWidth / 2,
        device.displayHeight * 3 / 4,
        device.displayWidth / 2,
        device.displayHeight / 4,
        12
    )
    device.waitForIdle()
}

internal fun launchTarget(device: UiDevice) {
    // MainActivity is not exported (L153): start it as the launcher does, through the enabled launcher alias.
    // A package-restricted implicit start requires DEFAULT matching, whereas a
    // launcher filter has LAUNCHER. Resolve the enabled alias and start that
    // component explicitly, exactly as a launcher does.
    val component = device.executeShellCommand(
        "cmd package resolve-activity --brief -a android.intent.action.MAIN " +
            "-c android.intent.category.LAUNCHER $TARGET_PACKAGE"
    ).lineSequence().map(String::trim).firstOrNull { it.startsWith("$TARGET_PACKAGE/") }
    check(component != null) { "No enabled launcher alias for $TARGET_PACKAGE" }
    val result = device.executeShellCommand(
        "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $component"
    )
    check("Error:" !in result) { "Failed to start launcher alias: $result" }
    device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).depth(0)), 15_000)
    device.waitForIdle()
}

internal fun dismissTransientDialogs(device: UiDevice) {
    repeat(4) {
        if (device.hasObject(By.text("更新履歴")) && device.hasObject(By.desc("戻る"))) {
            device.findObject(By.desc("戻る")).click()
            device.waitForIdle()
            return@repeat
        }
        val button = listOf("後で", "閉じる", "OK")
            .firstNotNullOfOrNull { label -> device.findObject(By.text(label)) }
            ?: return
        button.click()
        device.waitForIdle()
    }
}

internal fun waitForProfileRoot(device: UiDevice, profile: FutachaProfile) {
    val selector = when (profile) {
        FutachaProfile.FUTACHA -> By.desc("履歴を開く")
        FutachaProfile.TOSHIAKI_COMPAT -> By.desc("ドロワー")
        FutachaProfile.FUTABER -> By.desc("板一覧を開く")
        FutachaProfile.FTUTTER -> By.text("板追加")
    }
    val deadline = System.currentTimeMillis() + 15_000
    while (System.currentTimeMillis() < deadline) {
        // With no remembered board, Futaber starts directly in its drawer.
        if (profile == FutachaProfile.FUTABER && device.hasObject(By.text("掲示板"))) return
        device.findObject(selector)?.let { return }
        if (device.hasObject(By.text("更新履歴")) && device.hasObject(By.desc("戻る"))) {
            device.findObject(By.desc("戻る")).click()
            device.waitForIdle()
        } else {
            device.wait(Until.hasObject(selector), 500)
        }
    }
    error("Timed out waiting for ${profile.name} root")
}

internal fun normalizeToBoardRoot(device: UiDevice, profile: FutachaProfile) {
    if (profile == FutachaProfile.FUTABER) {
        // The catalog remembers its board. Open the drawer explicitly rather
        // than treating the catalog's board title as a board-list row.
        if (!device.hasObject(By.text("掲示板"))) {
            click(device, By.desc("板一覧を開く"), "ふたばー風板一覧")
        }
        waitFor(device, By.text("掲示板"), "ふたばー風板一覧の表示")
        waitFor(device, By.text("チュートリアル＠ふたちゃ"), "ふたばー風チュートリアル板")
        return
    }
    if (profile == FutachaProfile.FTUTTER) {
        repeat(5) {
            if (device.wait(Until.hasObject(By.text("板追加")), 2_000)) return
            device.pressBack()
            device.waitForIdle()
        }
        error("Timed out returning FTUTTER to the seeded board list; visible=${visibleSemantics(device)}")
    }
    val board = By.text("チュートリアル＠ふたちゃ")
    repeat(5) {
        if (device.wait(Until.hasObject(board), 2_000)) return
        dismissTransientDialogs(device)
        if (device.hasObject(board)) return
        if (
            profile == FutachaProfile.TOSHIAKI_COMPAT &&
            device.hasObject(By.desc("ドロワー")) &&
            !device.hasObject(By.desc("戻る"))
        ) {
            if (device.wait(Until.hasObject(board), 10_000)) return
            error(
                "TOSHIAKI_COMPAT board root did not receive the seeded board; " +
                    "visible=${visibleSemantics(device)}"
            )
        }
        device.pressBack()
        device.waitForIdle()
    }
    error(
        "Timed out returning ${profile.name} to the seeded board list; " +
            "visible=${visibleSemantics(device)}"
    )
}

// Only for messages and records. A screen that is still settling (a thread whose offline load turns into the error
// view right after its toolbar appeared) drops nodes between findObjects and getText: read the tree again once the
// UI is idle instead of failing the journey on its diagnostic line (12-final).
internal fun visibleSemantics(device: UiDevice): List<String> {
    repeat(4) {
        try {
            return readVisibleSemantics(device)
        } catch (_: StaleObjectException) {
            device.waitForIdle()
        }
    }
    return readVisibleSemantics(device)
}

private fun readVisibleSemantics(device: UiDevice): List<String> =
    device.findObjects(By.pkg(TARGET_PACKAGE))
        .flatMap { node -> listOfNotNull(node.text, node.contentDescription) }
        .filter(String::isNotBlank)
        .distinct()
        .take(30)

internal fun clickText(device: UiDevice, text: String) {
    click(device, By.text(text), text)
}

internal fun click(device: UiDevice, selector: androidx.test.uiautomator.BySelector, label: String) {
    repeat(3) { attempt ->
        try {
            waitFor(device, selector, label).click()
            device.waitForIdle()
            return
        } catch (stale: androidx.test.uiautomator.StaleObjectException) {
            // Compose can replace a semantics node between lookup and click.
            // Look up the same control again; keep every journey assertion.
            if (attempt == 2) throw stale
            device.waitForIdle()
        }
    }
}

/** Waits for a line that starts with [prefix], shown as a text or read out as a control's description. */
internal fun waitForTextOrDescription(device: UiDevice, prefix: String, label: String) {
    val deadline = System.currentTimeMillis() + 15_000
    while (System.currentTimeMillis() < deadline) {
        if (device.hasObject(By.textStartsWith(prefix)) || device.hasObject(By.descStartsWith(prefix))) return
        device.wait(Until.hasObject(By.textStartsWith(prefix)), 500)
    }
    error("Timed out waiting for $label; visible=${visibleSemantics(device)}")
}

internal fun waitFor(
    device: UiDevice,
    selector: androidx.test.uiautomator.BySelector,
    label: String
): androidx.test.uiautomator.UiObject2 = checkNotNull(
    device.wait(Until.findObject(selector), 15_000)
) { "Timed out waiting for $label; visible=${visibleSemantics(device)}" }
