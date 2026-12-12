package com.valoser.futacha.baselineprofile.smoke

import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.baselineprofile.FutachaProfile
import com.valoser.futacha.baselineprofile.TARGET_PACKAGE
import com.valoser.futacha.baselineprofile.click
import com.valoser.futacha.baselineprofile.clickText
import com.valoser.futacha.baselineprofile.dismissTransientDialogs
import com.valoser.futacha.baselineprofile.launchTarget
import com.valoser.futacha.baselineprofile.normalizeToBoardRoot
import com.valoser.futacha.baselineprofile.openTutorialThread
import com.valoser.futacha.baselineprofile.waitFor
import com.valoser.futacha.baselineprofile.waitForTextOrDescription
import com.valoser.futacha.baselineprofile.waitForProfileRoot

/* Phase 12, 12-1: the steps of journeys 3 to 13 (docs/archive/v2-phase12-design.md, 3). No send or post button is pressed. */

/** Presses back until [selector] shows (at most four times). */
internal fun backUntil(device: UiDevice, selector: BySelector, label: String) {
    repeat(4) {
        if (device.wait(Until.hasObject(selector), 2_000)) return
        device.pressBack()
        device.waitForIdle()
    }
    waitFor(device, selector, label)
}

// ---- 3: save a thread and find it in the saved list ----

internal fun saveThreadFutacha(device: UiDevice) {
    resetSmokeSaveDir(device)
    openTutorialThread(device, FutachaProfile.FUTACHA)
    click(device, By.desc("保存"), "スレの保存")
    // A fresh install has no save folder yet: the app opens the system folder picker.
    pickSmokeSaveFolder(device)
    // The sample's images are not on any server, so the result is a partial save; the thread itself is saved.
    waitFor(device, By.text("保存結果"), "保存結果")
    clickText(device, "閉じる")
    // The thread's title also names the board, so step back explicitly: thread, catalog, board list.
    // The thread has 履歴を開く too; only the board list shows the board's address.
    backUntil(device, By.text("https://www.example.com/t/futaba.php"), "ふたちゃ板一覧への復帰")
    click(device, By.desc("メニュー"), "板一覧のメニュー")
    clickText(device, "保存済み")
    checkOneSavedTutorialThread(device)
}

internal fun saveThreadToshiakiCompat(device: UiDevice) {
    resetSmokeSaveDir(device)
    openTutorialThread(device, FutachaProfile.TOSHIAKI_COMPAT)
    // The thread's own その他 is on the bottom toolbar; the top bar's is the app menu.
    clickLowest(device, By.desc("その他"), "スレのその他")
    click(device, By.textStartsWith("ページを保存"), "ページを保存")
    clickText(device, "HTML")
    pickSmokeSaveFolder(device)
    waitGone(device, By.text("スレッドを保存中"), "スレッドを保存中", timeoutMs = 30_000)
    device.pressBack()
    waitFor(device, By.textContains("チュートリアル＠ふたちゃ"), "としあき(仮)カタログへの復帰")
    device.pressBack()
    waitFor(device, By.desc("ドロワー"), "としあき(仮)板一覧への復帰")
    clickHighest(device, By.desc("その他"), "板一覧のその他")
    clickText(device, "保存済みスレッド")
    checkOneSavedTutorialThread(device)
}

private fun checkOneSavedTutorialThread(device: UiDevice) {
    waitFor(device, By.text("保存済みスレッド"), "保存済みスレッドの画面")
    // The folder was emptied first, so exactly the one thread saved now is listed.
    waitFor(device, By.textStartsWith("1 件"), "保存済み 1 件")
    waitFor(device, By.text("チュートリアル"), "保存したチュートリアルのスレ")
    device.pressBack()
}

// ---- 4: settings, the main sections, and back ----

internal fun openSettingsFromBoardRoot(device: UiDevice, profile: FutachaProfile) {
    when (profile) {
        FutachaProfile.FUTACHA -> {
            click(device, By.desc("メニュー"), "板一覧のメニュー")
            clickText(device, "設定")
            waitFor(device, By.text("モードの切り替え"), "ふたちゃの設定")
        }
        FutachaProfile.TOSHIAKI_COMPAT -> {
            clickHighest(device, By.desc("その他"), "板一覧のその他")
            clickText(device, "設定")
            waitFor(device, COMPAT_SETTINGS_ROOT, "としあき(仮)の設定")
        }
        FutachaProfile.FUTABER -> {
            // Settings is on the catalog's top bar; the board list is the drawer.
            clickText(device, "チュートリアル＠ふたちゃ")
            waitFor(device, By.desc("カタログを更新"), "ふたばー風カタログ")
            click(device, By.desc("設定"), "ふたばー風の設定")
            waitFor(device, FUTABER_SETTINGS_ROOT, "ふたばー風の設定")
        }
        FutachaProfile.FTUTTER -> {
            click(device, By.desc("設定"), "ふたったー風の設定")
            waitFor(device, FTUTTER_SETTINGS_ROOT, "ふたったー風の設定")
        }
    }
}

/** Lines only the root of each settings screen has. */
private val COMPAT_SETTINGS_ROOT = By.desc("更新情報")
private val FUTABER_SETTINGS_ROOT = By.text("完了")
private val FTUTTER_SETTINGS_ROOT = By.text("統計情報")

internal fun visitMainSettings(device: UiDevice, profile: FutachaProfile) {
    openSettingsFromBoardRoot(device, profile)
    when (profile) {
        FutachaProfile.FUTACHA -> {
            // Expandable cards: the card opens in place and shows its first rows.
            listOf(
                "表示" to "スレ表示モード",
                "保存とファイラー" to "優先ファイラー",
                "AI・補助機能" to "AIアプリ操作",
                "プライバシー・セキュリティ" to "起動ロック"
            ).forEach { (card, row) ->
                scrollAndClick(device, By.text(card), "設定の $card")
                scrollTo(device, By.textContains(row), "$card の $row")
            }
            click(device, By.desc("戻る"), "設定から戻る")
            waitFor(device, By.desc("履歴を開く"), "ふたちゃ板一覧への復帰")
        }
        FutachaProfile.TOSHIAKI_COMPAT -> {
            visitSettingsPages(
                device, COMPAT_SETTINGS_ROOT,
                "ストレージ" to "容量の内訳と整理", "スレッド画面" to "スクロールバーを表示",
                "プライバシー表示" to "プライバシーモード", "AI・補助機能" to "機能ごとのAI接続"
            )
            device.pressBack()
            waitFor(device, By.desc("ドロワー"), "としあき(仮)板一覧への復帰")
        }
        FutachaProfile.FUTABER -> {
            visitSettingsPages(
                device, FUTABER_SETTINGS_ROOT,
                "スレッド" to "題名と名前の表示", "保存先・キャッシュ" to "容量の内訳と整理",
                "プライバシー表示" to "プライバシーモード", "AI・補助機能" to "機能ごとのAI接続"
            )
            clickText(device, "完了")
            waitFor(device, By.desc("カタログを更新"), "ふたばー風カタログへの復帰")
        }
        FutachaProfile.FTUTTER -> {
            visitSettingsPages(
                device, FTUTTER_SETTINGS_ROOT,
                "デザイン" to "フォント指定", "保存先・キャッシュ" to "容量の内訳と整理",
                "プライバシー表示" to "プライバシーモード", "拡張機能" to "原作のふたったーに無い機能"
            )
            device.pressBack()
            waitFor(device, By.text("板追加"), "ふたったー風板一覧への復帰")
        }
    }
}

/**
 * Opens each page of a settings list, waits for a line only that page has, goes back and finds the list's root
 * again. Some lists draw a page over themselves, so "the root is gone" is no sign that the page opened.
 */
private fun visitSettingsPages(device: UiDevice, root: BySelector, vararg pages: Pair<String, String>) {
    pages.forEach { (page, line) ->
        scrollAndClick(device, By.text(page), "設定の $page")
        // A label that a switch reads out (TalkBack) is the switch's description, not a text of its own.
        waitForTextOrDescription(device, line, "$page の「$line」")
        device.pressBack()
        device.waitForIdle()
        scrollTo(device, root, "設定の一覧（$page から戻った後）")
    }
}

// ---- 6: an external futacha:// link ----

/** `open_global_settings` is one of the few AI links that work while AI app control is off (the default). */
internal fun openSettingsByLink(device: UiDevice, profile: FutachaProfile) {
    startView(device, "futacha://ai?action=open_global_settings")
    when (profile) {
        FutachaProfile.FUTACHA -> {
            // ふたちゃ says what the link will do and waits for OK.
            waitFor(device, By.text("設定画面を開きます"), "AI 操作の確認")
            clickText(device, "OK")
            waitFor(device, By.text("モードの切り替え"), "ふたちゃの設定（リンクから）")
        }
        FutachaProfile.TOSHIAKI_COMPAT -> waitFor(device, COMPAT_SETTINGS_ROOT, "としあき(仮)の設定（リンクから）")
        FutachaProfile.FUTABER -> waitFor(device, FUTABER_SETTINGS_ROOT, "ふたばー風の設定（リンクから）")
        // This mode runs no AI command and answers each one with a notice instead (FtutterApp, L120).
        FutachaProfile.FTUTTER -> waitFor(device, By.textContains("ふたったー風モードでは使えません"), "ふたったー風の案内")
    }
}

internal fun startView(device: UiDevice, uri: String) {
    val result = device.executeShellCommand(
        "am start -W -a android.intent.action.VIEW -d $uri -n $TARGET_PACKAGE/.ExternalIntentActivity"
    )
    check("Error" !in result) { "Failed to open $uri: $result" }
    waitAppInFront(device)
}

// ---- 7: the static shortcuts (their intents, as shortcuts.xml declares them) ----

internal fun openSavedShortcut(device: UiDevice) {
    startView(device, "futacha://shortcut/saved")
    waitFor(device, By.text("保存済みスレッド"), "保存済みスレッド（ショートカット）")
    device.pressBack()
}

internal fun openNewShortcut(device: UiDevice, profile: FutachaProfile) {
    // From somewhere else first (the thread), so the shortcut has to bring the board list back.
    openTutorialThread(device, profile)
    startView(device, "futacha://shortcut/new")
    waitForProfileRoot(device, profile)
}

// ---- 10: the support section (no Play billing on the AOSP image) ----

internal fun openSupportSection(device: UiDevice) {
    openSettingsFromBoardRoot(device, FutachaProfile.FUTACHA)
    scrollAndClick(device, By.text("開発を応援"), "開発を応援")
    // Without Play billing the section shows why and a reload button; with Play it lists the products with their
    // prices (「開発を応援 ￥200」). Either is a pass. A product is never tapped: buying is 12-R.
    scrollTo(device, By.text(java.util.regex.Pattern.compile("再読み込み|.*[￥¥]\\s?[0-9,]+.*")), "開発を応援の再読み込みか商品")
    click(device, By.desc("戻る"), "設定から戻る")
    waitFor(device, By.desc("履歴を開く"), "ふたちゃ板一覧への復帰")
}

// ---- 12: app lock ----

internal const val SMOKE_LOCK_PASSWORD = "smoke1234"

internal fun lockAndUnlock(device: UiDevice) {
    openSettingsFromBoardRoot(device, FutachaProfile.FUTACHA)
    scrollAndClick(device, By.text("プライバシー・セキュリティ"), "プライバシー・セキュリティ")
    scrollTo(device, passwordField("確認"), "起動ロックの確認欄")
    typeInto(device, "パスワード", SMOKE_LOCK_PASSWORD)
    typeInto(device, "確認", SMOKE_LOCK_PASSWORD)
    scrollAndClick(device, By.text("有効にする"), "起動ロックを有効にする")
    scrollTo(device, By.text("変更"), "起動ロックが有効")
    // Locks at ON_STOP: go home and come back.
    device.pressHome()
    device.waitForIdle()
    launchTarget(device)
    waitFor(device, passwordField("パスワード"), "鍵の画面")
    waitFor(device, By.text("解除"), "鍵の画面の解除")
    typeInto(device, "パスワード", SMOKE_LOCK_PASSWORD)
    click(device, By.text("解除"), "解除")
    waitGone(device, passwordField("パスワード"), "鍵の画面")
    // Unlocked: the settings screen is back where it was, with the lock still on.
    waitFor(device, By.textStartsWith("有効です。"), "解錠後の設定（起動ロックは有効のまま）")
}

private fun passwordField(label: String): BySelector = By.clazz("android.widget.EditText").hasChild(By.text(label))

private fun typeInto(device: UiDevice, label: String, value: String) {
    // Set the text without tapping the field: no keyboard opens to cover the next field or the button.
    val field = scrollTo(device, passwordField(label), "欄 $label")
    field.text = value
    device.waitForIdle()
}

// ---- 13: switch modes ----

/**
 * One mode switch from [from] to [to] through that mode's settings. After the switch the app closes its screen and
 * reopens itself at the new mode's board list. Returns whether it came back by itself; when it did not, it is started
 * from the launcher so the new mode can still be checked, and the caller fails the journey with the reason.
 */
internal fun switchMode(device: UiDevice, from: FutachaProfile, to: FutachaProfile): Boolean {
    openSettingsFromBoardRoot(device, from)
    val entry = if (from == FutachaProfile.FUTABER) "モード" else "モードの切り替え"
    scrollAndClick(device, By.text(entry), "${from.name} の $entry")
    scrollAndClick(device, By.text(MODE_NAMES.getValue(to)), MODE_NAMES.getValue(to))
    // としあき(仮) picks the mode in its own dialog and switches with that dialog's button; the others ask once more.
    if (from != FutachaProfile.TOSHIAKI_COMPAT) waitFor(device, By.textEndsWith("へ切り替えますか？"), "切り替えの確認")
    clickText(device, "切り替える")
    // The app first closes its screen and reopens itself 1.5 s later (FutachaApplication.scheduleProfileRootRelaunch):
    // look only after that, so the closing screen is not taken for the reopened one.
    Thread.sleep(4_000)
    val cameBack = device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).depth(0)), 10_000)
    if (!cameBack) {
        launchTarget(device)
        dismissTransientDialogs(device)
    }
    waitForProfileRoot(device, to)
    normalizeToBoardRoot(device, to)
    // 12-3 (b): nothing of the mode left behind, neither its screen nor an activity of it under the new one.
    check(!device.hasObject(rootMarker(from))) { "${from.name}'s screen is still shown after switching to ${to.name}" }
    val activities = Regex("""Hist\s+#\d+: ActivityRecord\{[^}]*$TARGET_PACKAGE/[^}]*\}""")
        .findAll(device.executeShellCommand("dumpsys activity activities")).map { it.value }.toList()
    check(activities.size == 1) { "After switching to ${to.name} the app has ${activities.size} activities: $activities" }
    return cameBack
}

/** What only the board root of [profile] shows (see waitForProfileRoot). */
private fun rootMarker(profile: FutachaProfile): BySelector = when (profile) {
    FutachaProfile.FUTACHA -> By.desc("履歴を開く")
    FutachaProfile.TOSHIAKI_COMPAT -> By.desc("ドロワー")
    FutachaProfile.FUTABER -> By.desc("板一覧を開く")
    FutachaProfile.FTUTTER -> By.text("板追加")
}

private val MODE_NAMES = mapOf(
    FutachaProfile.FUTACHA to "ふたちゃモード",
    FutachaProfile.TOSHIAKI_COMPAT to "としあき(仮)モード",
    FutachaProfile.FUTABER to "ふたばー風モード",
    FutachaProfile.FTUTTER to "ふたったー風モード"
)

// ---- 8: a watch-word notification ----

/**
 * Posts one match through the real notifier (the benchmarkRelease-only receiver), opens it from the notification
 * shade and sees the app in front. The match is the tutorial thread on example.com, which is not a 2chan address, so
 * the notification resumes the app instead of opening the thread; opening a real 2chan thread stays in 12-R (D).
 */
internal fun openWatchAlert(device: UiDevice) {
    val output = device.executeShellCommand(
        "am broadcast -W -a com.valoser.futacha.action.POST_BENCHMARK_WATCH_ALERT " +
            "-n $TARGET_PACKAGE/.BenchmarkWatchAlertReceiver"
    )
    check("result=-1" in output) { "The watch alert was not posted: $output" }
    device.pressHome()
    device.openNotification()
    val alert = By.pkg("com.android.systemui").text("監視ワードに一致しました")
    waitFor(device, alert, "監視ワードの通知")
    click(device, alert, "監視ワードの通知")
    waitAppInFront(device)
    waitForProfileRoot(device, FutachaProfile.FUTACHA)
    // Auto-cancel: opening it takes it away.
    val shown = device.executeShellCommand("dumpsys notification --noredact")
    check("監視ワードに一致しました" !in shown) { "The watch notification stayed after it was opened" }
}

// ---- the reply form of each mode (5, 12-3) ----

/** Opens the reply form on the open thread and returns its first text field. Nothing is ever sent. */
internal fun openReplyFormField(device: UiDevice, profile: FutachaProfile): androidx.test.uiautomator.UiObject2 {
    when (profile) {
        // Only the thread's own 返信 is pressed; inside the form the same description is the send button.
        FutachaProfile.FUTACHA -> click(device, By.desc("返信"), "スレの返信")
        FutachaProfile.TOSHIAKI_COMPAT -> click(device, By.desc("書き込み"), "スレの書き込み")
        FutachaProfile.FUTABER -> {
            click(device, By.desc("操作メニュー"), "操作メニュー")
            if (!device.wait(Until.hasObject(By.text("書き込む")), 2_000)) click(device, By.text("その他の機能"), "その他の機能")
            scrollAndClick(device, By.text("書き込む"), "書き込む")
        }
        FutachaProfile.FTUTTER -> {
            clickLowest(device, By.desc(java.util.regex.Pattern.compile("その他|メニュー|操作")), "スレのメニュー")
            if (!device.wait(Until.hasObject(By.text("書き込む")), 2_000)) click(device, By.text("その他の機能"), "その他の機能")
            click(device, By.text("書き込む"), "書き込む")
        }
    }
    val first = device.wait(Until.findObject(By.pkg(TARGET_PACKAGE).clazz("android.widget.EditText")), 10_000)
        ?: error("${profile.name}: no text field in the reply form")
    // The comment (body) field where the form labels it; ふたったー風's first field is the subject.
    return device.findObject(
        By.pkg(TARGET_PACKAGE).clazz("android.widget.EditText").hasChild(By.text(java.util.regex.Pattern.compile("コメント|本文")))
    ) ?: first
}
