package com.valoser.futacha.baselineprofile.smoke

import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.valoser.futacha.baselineprofile.TARGET_PACKAGE
import com.valoser.futacha.baselineprofile.click
import com.valoser.futacha.baselineprofile.visibleSemantics
import com.valoser.futacha.baselineprofile.waitFor
import java.util.regex.Pattern

/* Phase 12, 12-1: small screen helpers for the smoke journeys. Only text and descriptions on screen are used. */

/** Swipes the list up (and then back down) until [selector] is on screen. */
internal fun scrollTo(device: UiDevice, selector: BySelector, label: String, swipes: Int = 12): UiObject2 {
    device.findObject(selector)?.let { return it }
    for (down in listOf(true, false)) {
        repeat(swipes) {
            swipeList(device, down)
            device.findObject(selector)?.let { return it }
        }
    }
    error("Could not scroll to $label; visible=${visibleSemantics(device)}")
}

internal fun scrollAndClick(device: UiDevice, selector: BySelector, label: String) {
    scrollTo(device, selector, label)
    click(device, selector, label)
}

private fun swipeList(device: UiDevice, down: Boolean) {
    val x = device.displayWidth / 2
    val low = device.displayHeight * 3 / 4
    val high = device.displayHeight / 3
    if (down) device.swipe(x, low, x, high, 20) else device.swipe(x, high, x, low, 20)
    device.waitForIdle()
    // waitForIdle does not wait for a Compose fling. A tap during the fling only stops it and clicks nothing.
    Thread.sleep(LIST_SETTLE_MS)
}

private const val LIST_SETTLE_MS = 700L

/** Waits until [selector] is gone. */
internal fun waitGone(device: UiDevice, selector: BySelector, label: String, timeoutMs: Long = 15_000) {
    check(device.wait(Until.gone(selector), timeoutMs)) { "Still showing $label; visible=${visibleSemantics(device)}" }
}

/** Of several controls with the same description, the lowest on screen (a bottom bar's, not the top bar's). */
internal fun clickLowest(device: UiDevice, selector: BySelector, label: String) {
    waitFor(device, selector, label)
    val lowest = device.findObjects(selector).maxByOrNull { it.visibleBounds.centerY() }
        ?: error("No $label; visible=${visibleSemantics(device)}")
    lowest.click()
    device.waitForIdle()
}

/** Of several controls with the same description, the highest on screen. */
internal fun clickHighest(device: UiDevice, selector: BySelector, label: String) {
    waitFor(device, selector, label)
    val highest = device.findObjects(selector).minByOrNull { it.visibleBounds.centerY() }
        ?: error("No $label; visible=${visibleSemantics(device)}")
    highest.click()
    device.waitForIdle()
}

/** The app is in front and drawing. */
internal fun waitAppInFront(device: UiDevice) {
    check(device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).depth(0)), 15_000)) {
        "The app is not in front; current=${device.currentPackageName}"
    }
}

/** The folder the save journeys pick in the system folder picker; emptied at the start of each of them. */
internal const val SMOKE_SAVE_DIR = "/sdcard/Documents/futacha-smoke"

internal fun resetSmokeSaveDir(device: UiDevice) {
    device.executeShellCommand("rm -rf $SMOKE_SAVE_DIR")
    device.executeShellCommand("mkdir -p $SMOKE_SAVE_DIR")
}

/**
 * Picks [SMOKE_SAVE_DIR] in the system folder picker (DocumentsUI) and allows access. The picker's own words follow
 * the device language, so both English and Japanese are accepted.
 */
internal fun pickSmokeSaveFolder(device: UiDevice) {
    val picker = By.pkg(Pattern.compile("com\\.(google\\.)?android\\.documentsui"))
    check(device.wait(Until.hasObject(picker), 15_000)) { "The folder picker did not open; current=${device.currentPackageName}" }
    val smokeDir = By.text("futacha-smoke")
    if (!device.wait(Until.hasObject(smokeDir), 2_000)) {
        if (!device.hasObject(By.text("Documents"))) openPickerRoot(device)
        click(device, By.text("Documents"), "Documents")
    }
    click(device, smokeDir, "futacha-smoke")
    // The folder is open once its name is the title and its (empty) list shows.
    device.waitForIdle()
    click(device, By.text(Pattern.compile("(?i)use this folder|このフォルダを使用")), "use this folder")
    click(device, By.text(Pattern.compile("(?i)allow|許可")), "allow")
    waitAppInFront(device)
}

/** The picker opened somewhere else: go to the device's root from its drawer. */
private fun openPickerRoot(device: UiDevice) {
    click(device, By.desc(Pattern.compile("(?i)show roots|ルートを表示|メニューを表示|navigate up|上へ移動")), "picker roots")
    click(device, By.text(Pattern.compile(".*(SDK|Pixel|Galaxy|SM-|内部ストレージ|Internal storage).*")), "device storage")
}
