package com.valoser.futacha.baselineprofile.smoke

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.baselineprofile.FutachaProfile
import com.valoser.futacha.baselineprofile.TARGET_PACKAGE
import com.valoser.futacha.baselineprofile.click
import com.valoser.futacha.baselineprofile.clickText
import com.valoser.futacha.baselineprofile.openTutorialThread
import com.valoser.futacha.baselineprofile.visibleSemantics
import com.valoser.futacha.baselineprofile.waitFor
import java.util.regex.Pattern

/* Phase 12, 12-1: journeys 5 (share in), 9 (read aloud) and 11 (image edit). */

/**
 * A small image the test APK adds to the gallery itself, so it owns the row and may grant read access to it.
 * (A grant from the shell is refused for a gallery row.) Deleted again by [block]'s end.
 */
internal fun <T> withSmokeImage(block: (Uri) -> T): T {
    val context = InstrumentationRegistry.getInstrumentation().context
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "futacha-smoke-${System.currentTimeMillis()}.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/futacha-smoke")
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)) { "No gallery row" }
    try {
        resolver.openOutputStream(uri).use { out ->
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 80, 40)) }
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, checkNotNull(out))) { "PNG not written" }
        }
        return block(uri)
    } finally {
        resolver.delete(uri, null, null)
    }
}

internal fun shareToApp(intent: Intent) {
    val context = InstrumentationRegistry.getInstrumentation().context
    context.startActivity(
        intent.setClassName(TARGET_PACKAGE, "$TARGET_PACKAGE.ExternalIntentActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

// ---- 5: share in ----

/**
 * Text without a thread address only gets a notice and leaves the screen as it is. An image waits for the next reply
 * form, which offers to attach it; it is attached and the form is closed. Nothing is sent.
 */
internal fun shareIn(device: UiDevice, profile: FutachaProfile) {
    shareToApp(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "futacha smoke"))
    waitAppInFront(device)
    waitFor(device, By.text("チュートリアル＠ふたちゃ"), "共有の後の板一覧")
    withSmokeImage { uri ->
        shareToApp(
            Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
        waitAppInFront(device)
        openTutorialThread(device, profile)
        // In ふたちゃ 返信 is also the form's send button: openReplyFormField presses it only this once, on the thread.
        openReplyFormField(device, profile)
        scrollAndClick(device, By.text("共有された画像を添付"), "共有された画像を添付")
        // The offer goes away once the image is attached.
        waitGone(device, By.text("共有された画像を添付"), "共有された画像を添付の案内")
        leaveReplyForm(device, profile)
    }
}

internal fun leaveReplyForm(device: UiDevice, profile: FutachaProfile) {
    when (profile) {
        FutachaProfile.FUTACHA -> clickHighest(device, By.desc("閉じる"), "返信の欄を閉じる")
        FutachaProfile.TOSHIAKI_COMPAT -> click(device, By.desc("内容の破棄"), "内容の破棄")
        FutachaProfile.FUTABER -> {
            val close = Pattern.compile("書き込みを閉じる.*")
            click(device, if (device.hasObject(By.desc(close))) By.desc(close) else By.text(close), "書き込みを閉じる")
        }
        // Its form is a dialog ("閉じる" is the scrim around it); back closes it, after the keyboard if one is up.
        FutachaProfile.FTUTTER -> run {
            val field = By.pkg(TARGET_PACKAGE).clazz("android.widget.EditText")
            repeat(3) {
                if (!device.hasObject(field)) return@run
                device.pressBack()
                Thread.sleep(700)
                val discard = By.text(Pattern.compile("破棄|破棄する|OK|はい"))
                if (device.hasObject(discard)) click(device, discard, "下書きの破棄")
            }
        }
    }
    // Leaving with an attachment asks first; discard (the button names differ by mode, and none of them sends).
    val discard = By.text(Pattern.compile("破棄|破棄する|閉じる|OK|はい"))
    if (device.wait(Until.hasObject(discard), 3_000)) click(device, discard, "下書きの破棄")
    waitGone(device, By.text("共有された画像を添付"), "返信の欄")
}

// ---- 9: read aloud ----

/** The device's speech engine (TTS). The AOSP emulator image has none. */
internal fun hasSpeechEngine(device: UiDevice): Boolean =
    "packageName=" in device.executeShellCommand("cmd package query-services -a android.intent.action.TTS_SERVICE")

internal fun isEmulator(device: UiDevice): Boolean =
    device.executeShellCommand("getprop ro.kernel.qemu").trim() == "1" ||
        device.executeShellCommand("getprop ro.boot.qemu").trim() == "1" ||
        device.executeShellCommand("getprop ro.hardware").trim() in setOf("ranchu", "goldfish")

internal fun checkMediaVolumeIsZero(device: UiDevice) {
    // An emulator (the managed one starts at 5) is muted here; a real device must already be at 0, or nothing runs.
    val emulator = isEmulator(device)
    val setOutput = if (emulator) {
        // media_session's own --set can be ignored on a headless image; the audio service's volume call is not.
        device.executeShellCommand("cmd media_session volume --stream 3 --set 0") +
            device.executeShellCommand("cmd audio set-volume 3 0")
    } else ""
    val volume = device.executeShellCommand("cmd media_session volume --stream 3 --get")
    check(Regex("""volume is 0 in""").containsMatchIn(volume)) {
        "Media volume is not 0, so nothing is read aloud: $volume (emulator=$emulator, set: $setOutput)"
    }
}

/**
 * Opens read-aloud and starts it. With a speech engine the notification appears and its 停止 stops reading. Without
 * one (the emulator image) only the opening and the start are checked: the screen must not fall over.
 */
internal fun readAloud(device: UiDevice, profile: FutachaProfile) {
    checkMediaVolumeIsZero(device)
    openTutorialThread(device, profile)
    when (profile) {
        FutachaProfile.FUTACHA -> {
            clickLowest(device, By.desc("設定"), "スレの設定")
            clickText(device, "読み上げ")
            waitFor(device, By.text("読み上げプレーヤー"), "読み上げプレーヤー")
            clickText(device, "再生")
        }
        FutachaProfile.FUTABER -> {
            click(device, By.desc("操作メニュー"), "操作メニュー")
            scrollAndClick(device, By.text("読み上げを開始"), "読み上げを開始")
        }
        else -> error("read-aloud is checked in ふたちゃ and ふたばー風 only")
    }
    if (!hasSpeechEngine(device)) {
        if (profile == FutachaProfile.FUTACHA) {
            // B-3 (b): without an engine the failure is said inside the player, which covers the screen's message.
            val failure = Pattern.compile("日本語TTSが有効になっていません|読み上げ中にエラーが発生しました.*")
            waitFor(device, By.text(failure), "読み上げの失敗の案内")
            // The screen's own message is under the sheet; the one that counts is in the player, beside its title.
            val player = checkNotNull(device.findObject(By.text("読み上げプレーヤー"))?.parent) { "no player" }
            check(player.hasObject(By.text(failure))) { "the failure is not shown inside the player: ${visibleSemantics(device)}" }
        }
        Thread.sleep(3_000)
        waitAppInFront(device)
        return
    }
    stopFromNotification(device, profile)
}

/** The read-aloud foreground service, running while reading or paused. */
private fun speechServiceRunning(device: UiDevice): Boolean =
    "SpeechPlaybackService" in device.executeShellCommand("dumpsys activity services $TARGET_PACKAGE")

/**
 * Stops reading from the notification. Where the shade shows the notification's own 停止 (older system UI), that
 * stops it. Where it shows the media session as a player instead (Android 13 and later, Samsung), only 一時停止 is
 * offered: it is paused there and stopped with the app's own stop button. Either way the service must end.
 */
private fun stopFromNotification(device: UiDevice, profile: FutachaProfile) {
    check(waitUntil(10_000) { speechServiceRunning(device) }) { "Reading did not start (no read-aloud service)" }
    device.openNotification()
    val systemUi = "com.android.systemui"
    val stop = By.pkg(systemUi).desc("停止")
    val pause = By.pkg(systemUi).desc("一時停止")
    check(device.wait(Until.hasObject(By.pkg(systemUi).desc(Pattern.compile("停止|一時停止"))), 10_000)) {
        "No stop or pause control for read-aloud in the notification shade"
    }
    if (device.hasObject(stop)) {
        println("futacha smoke: read-aloud stopped with the notification's 停止")
        click(device, stop, "通知の停止")
        device.executeShellCommand("cmd statusbar collapse")
    } else {
        println("futacha smoke: the shade offers only 一時停止 (media player); paused there, stopped in the app")
        click(device, pause, "通知の一時停止")
        device.executeShellCommand("cmd statusbar collapse")
        waitAppInFront(device)
        when (profile) {
            FutachaProfile.FUTACHA -> {
                waitFor(device, By.text("再開"), "一時停止した読み上げプレーヤー")
                clickText(device, "停止")
            }
            else -> {
                // The reading chip shows while reading; once paused, the operation menu still offers the stop.
                if (!device.wait(Until.hasObject(By.desc("読み上げを停止")), 3_000)) {
                    click(device, By.desc("操作メニュー"), "操作メニュー")
                }
                click(device, By.desc("読み上げを停止"), "読み上げを停止")
            }
        }
    }
    check(waitUntil(10_000) { !speechServiceRunning(device) }) { "Reading did not stop (the read-aloud service stayed)" }
    waitAppInFront(device)
}

private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (condition()) return true
        Thread.sleep(500)
    }
    return condition()
}

// ---- 11: image edit ----

/** Turns image edit on, picks an image in the system photo picker, opens 「モデル」 and sees the AI section. */
internal fun imageEditAiSection(device: UiDevice) = withSmokeImage {
    openModelScreen(device)
    // Only seen here: the install button and the downloads belong to 12-2.
    waitFor(device, By.text("AI の部品"), "AI の部品の欄")
    clickText(device, "閉じる")
    clickText(device, "戻る")
    waitFor(device, By.text("モードの切り替え"), "画像編集から設定への復帰")
}

/**
 * Phase 12, 12-2: the AI feature imported from the model screen, as a person does after a Play install that came
 * without it (here a bundletool --local-testing install, tools/dev/ai-split.sh). Done when the section goes or says
 * the feature was imported (today: 「AI の部品を取り込みました。アプリを一度閉じて開き直すと使えます。」); fails on
 * 再試行 (a failed import). A local-testing split is kept in the app's own files, not in `pm path`, so whether it
 * really loads is seen by the detection run after the app restarts (BenchmarkDetectionReceiver).
 */
internal fun importAiFeature(device: UiDevice) = withSmokeImage {
    openModelScreen(device)
    waitFor(device, By.text("AI の部品"), "AI の部品の欄")
    click(device, By.text("取り込む"), "取り込む")
    val imported = By.textContains("取り込みました")
    val deadline = System.currentTimeMillis() + 180_000
    while (device.hasObject(By.text("AI の部品")) && !device.hasObject(imported) && System.currentTimeMillis() < deadline) {
        if (device.hasObject(By.text("確認する"))) click(device, By.text("確認する"), "確認する")
        check(!device.hasObject(By.text("再試行"))) { "The import failed; visible=${visibleSemantics(device)}" }
        Thread.sleep(1_000)
    }
    check(!device.hasObject(By.text("AI の部品")) || device.hasObject(imported)) {
        "The AI section neither went nor said it was imported in 3 minutes; visible=${visibleSemantics(device)}"
    }
    InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
        putString("futacha-ai-import", "futacha ai-import|${device.findObject(imported)?.text ?: "the section went"}")
    })
    clickText(device, "閉じる")
    clickText(device, "戻る")
}

private fun openModelScreen(device: UiDevice) {
    openSettingsFromBoardRoot(device, FutachaProfile.FUTACHA)
    scrollAndClick(device, By.text("メディア機能"), "メディア機能")
    scrollAndClick(device, By.text("画像編集を有効にする"), "画像編集を有効にする")
    scrollAndClick(device, By.text("画像を選んで編集"), "画像を選んで編集")
    // The picker differs by device: the AOSP media module has thumbnails by id, Google's newer picker (com.google.
    // android.photopicker) only a description per photo ("Photo taken on …" / "…に撮影した写真").
    val photo = By.desc(Pattern.compile("(?i)photo taken on.*|.*に撮影した写真"))
    check(device.wait(Until.hasObject(photo), 15_000)) {
        val pkg = device.currentPackageName
        val nodes = device.findObjects(By.pkg(pkg)).mapNotNull { node ->
            listOfNotNull(node.resourceName, node.text, node.contentDescription).joinToString("/").ifBlank { null }
        }.distinct().take(40)
        "The photo picker did not show a photo; current=$pkg nodes=$nodes"
    }
    // The newest photo, first in the grid, is the one this journey just added; it is only opened, never saved.
    val pickerPackage = device.currentPackageName
    device.findObjects(photo).minWith(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left })).click()
    if (!device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).text("画像編集")), 5_000)) {
        // Some pickers select first and return on their confirm button.
        val confirm = By.pkg(pickerPackage).text(Pattern.compile("(?i)完了|追加|done|add|選択|select"))
        check(device.wait(Until.hasObject(confirm), 5_000)) {
            val nodes = device.findObjects(By.pkg(pickerPackage)).mapNotNull { node ->
                listOfNotNull(node.resourceName, node.text, node.contentDescription).joinToString("/").ifBlank { null }
            }.distinct().take(40)
            "The picker neither returned nor offered a confirm button; nodes=$nodes"
        }
        click(device, confirm, "ピッカーの確定")
    }
    waitFor(device, By.text("画像編集"), "画像編集の画面")
    click(device, By.text("モデル"), "モデル")
    waitFor(device, By.text("自動編集用モデル"), "自動編集用モデル")
}
