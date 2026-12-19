package com.valoser.futacha.baselineprofile.smoke

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.baselineprofile.FutachaProfile
import com.valoser.futacha.baselineprofile.TARGET_PACKAGE
import com.valoser.futacha.baselineprofile.click
import com.valoser.futacha.baselineprofile.normalizeToBoardRoot
import com.valoser.futacha.baselineprofile.clickText
import com.valoser.futacha.baselineprofile.launchTarget
import com.valoser.futacha.baselineprofile.openTutorialThread
import com.valoser.futacha.baselineprofile.visibleSemantics
import com.valoser.futacha.baselineprofile.waitFor
import java.io.ByteArrayOutputStream
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 12, 12-3 (a): what comes back after the process is killed in the background. Driven from this separate
 * process. Per mode: open the tutorial thread, scroll it, open the reply form and write a draft, go home, `am kill`
 * (the task and saved state stay, as when the system reclaims the app), check with `pidof` that the process is gone,
 * start the app from its launcher alias and record what is on screen.
 *
 * The recording journeys fail only when the process could not be killed or the app does not come back. What came back
 * is written to the log (`futacha recreate|…`) for the table in docs/v2-phase12-result.md: it is today's behaviour,
 * fixed as it is, and "未確認" until the owner has looked at it.
 *
 * The modes that keep a draft across the system reclaiming the process have their own required tests
 * (`aDraftComesBackAfterTheSystemReclaims*`): there a form that does not open, a draft not written, a thread not back
 * or a draft not there fails the test, where the recording journeys write false and go on. The system reclaiming the
 * process (`am kill`: saved state stays) and a force-stop (saved state dropped, no draft promised) are separate tests.
 */
@RunWith(AndroidJUnit4::class)
class ProcessRecreationTest {
    @Test fun killedInTheBackgroundFutacha() = recreate(FutachaProfile.FUTACHA)
    @Test fun killedInTheBackgroundToshiakiCompat() = recreate(FutachaProfile.TOSHIAKI_COMPAT)
    @Test fun killedInTheBackgroundFutaber() = recreate(FutachaProfile.FUTABER)
    @Test fun killedInTheBackgroundFtutter() = recreate(FutachaProfile.FTUTTER)

    @Test fun killedWithTheAppLockOnFutacha() = recreateLocked(FutachaProfile.FUTACHA)
    @Test fun killedWithTheAppLockOnToshiakiCompat() = recreateLocked(FutachaProfile.TOSHIAKI_COMPAT)
    @Test fun killedWithTheAppLockOnFutaber() = recreateLocked(FutachaProfile.FUTABER)
    @Test fun killedWithTheAppLockOnFtutter() = recreateLocked(FutachaProfile.FTUTTER)

    /**
     * Two tabs (design: "タブのあるモードはタブを2つ開く"). Only としあき(仮) and ふたったー風 make a tab when a thread
     * opens; ふたちゃ offers its tabs on Futaba boards only (the fixture board is not one) and ふたばー風's tabs hold
     * panels, not threads (docs/v2-phase12-result.md, 12-3 (a)).
     */
    @Test fun killedWithTwoTabsToshiakiCompat() = recreateWithTwoTabs(FutachaProfile.TOSHIAKI_COMPAT)
    @Test fun killedWithTwoTabsFtutter() = recreateWithTwoTabs(FutachaProfile.FTUTTER)

    /** The one force-stop row: saved state is dropped too. */
    @Test fun forceStoppedFutacha() = recreate(FutachaProfile.FUTACHA, forceStop = true)

    /** ふたちゃ keeps the draft for the reply form opened again after the system reclaimed the process. Required. */
    @Test fun aDraftComesBackAfterTheSystemReclaimsFutacha() = draftMustComeBack(FutachaProfile.FUTACHA)

    /** ふたばー風 keeps its form open with the draft after the system reclaimed the process. Required. */
    @Test fun aDraftComesBackAfterTheSystemReclaimsFutaber() = draftMustComeBack(FutachaProfile.FUTABER)

    private fun draftMustComeBack(profile: FutachaProfile) = smokeJourney(profile) { device ->
        openTutorialThread(device, profile)
        val draft = "smoke-kept-draft-${profile.name.lowercase()}"
        // No runCatching here: a form that does not open fails the test.
        openReplyFormField(device, profile).text = draft
        device.waitForIdle()
        check(device.wait(Until.hasObject(By.textContains(draft)), 3_000)) {
            "${profile.name}: the draft is not in the form before the kill; visible=${visibleSemantics(device)}"
        }
        killAndRestart(device, forceStop = false)
        // ふたばー風 comes back with its form open over the posts' text: the thread's own number then tells it. The
        // number is read from the post's description (its shown text has zero-width spaces between the characters).
        check(isTutorialThread(device) || device.hasObject(By.descContains(TUTORIAL_THREAD_NUMBER))) {
            "${profile.name}: the thread did not come back; visible=${visibleSemantics(device)}"
        }
        val onScreen = device.wait(Until.hasObject(By.textContains(draft)), 3_000)
        val inForm = onScreen || run {
            openReplyFormField(device, profile)
            device.wait(Until.hasObject(By.textContains(draft)), 5_000)
        }
        record(profile, false, "kept-draft", "onScreen=$onScreen inForm=$inForm")
        check(inForm) { "${profile.name}: the draft did not come back after the kill; visible=${visibleSemantics(device)}" }
    }

    private fun recreate(profile: FutachaProfile, forceStop: Boolean = false) = smokeJourney(profile) { device ->
        openTutorialThread(device, profile)
        scrollOnce(device)
        val before = postNumbers(device)
        val draft = "smoke-draft-${profile.name.lowercase()}"
        val wrote = writeDraft(device, profile, draft)
        record(profile, forceStop, "before", "posts=${before.sorted()} draftWritten=$wrote")
        killAndRestart(device, forceStop)
        val visible = visibleSemantics(device)
        val after = postNumbers(device)
        record(
            profile, forceStop, "after",
            "thread=${isTutorialThread(device)} draftOnScreen=${device.hasObject(By.textContains(draft))} " +
                "posts=${after.sorted()} visible=$visible"
        )
        // A form that came back closed may still hold the draft: open it once and look.
        if (!device.hasObject(By.textContains(draft)) && isTutorialThread(device)) {
            openReplyForm(device, profile)
            record(profile, forceStop, "reopened", "draftInForm=${device.wait(Until.hasObject(By.textContains(draft)), 3_000)}")
        }
    }

    private fun recreateWithTwoTabs(profile: FutachaProfile) = smokeJourney(profile) { device ->
        // The fixture's second catalog thread; the same mode again only sets it.
        seedSmokeFixture(device, profile, "--ez secondTutorialThread true")
        normalizeToBoardRoot(device, profile)
        clickText(device, "チュートリアル＠ふたちゃ")
        openFromCatalog(device, profile, "二つ目のスレ")
        device.pressBack()
        device.waitForIdle()
        openFromCatalog(device, profile, "チュートリアル")
        device.pressBack()
        device.waitForIdle()
        val tabsBefore = tabsInCatalog(device, profile)
        // Put the tab list away again (ふたったー風's strip would also take the tap on the title below).
        if (profile == FutachaProfile.FTUTTER) click(device, By.desc("タブ表示切り替え"), "タブ表示切り替え")
        else device.pressBack()
        device.waitForIdle()
        openFromCatalog(device, profile, "チュートリアル")
        val draft = "smoke-draft-tabs-${profile.name.lowercase()}"
        val wrote = writeDraft(device, profile, draft)
        record(profile, false, "tabs-before", "tabs=$tabsBefore draftWritten=$wrote")
        check(tabsBefore.size == 2) { "${profile.name}: two threads opened but the tabs were $tabsBefore" }
        killAndRestart(device, forceStop = false)
        val visible = visibleSemantics(device)
        val thread = isTutorialThread(device)
        if (thread) device.pressBack()
        normalizeToBoardRoot(device, profile)
        clickText(device, "チュートリアル＠ふたちゃ")
        record(profile, false, "tabs-after", "thread=$thread tabs=${tabsInCatalog(device, profile)} visible=$visible")
    }

    /** Opens a thread from the board's catalog and stays a moment, as a person reading it would (the tab is kept then). */
    private fun openFromCatalog(device: UiDevice, profile: FutachaProfile, title: String) {
        val item = if (profile == FutachaProfile.TOSHIAKI_COMPAT) By.desc(title) else By.text(title)
        // Back from a thread can land on the board list instead of the catalog: go into the board again.
        if (!device.wait(Until.hasObject(item), 3_000)) {
            record(profile, false, "back-from-thread", "landed on visible=${visibleSemantics(device)}")
            clickText(device, "チュートリアル＠ふたちゃ")
        }
        click(device, item, title)
        device.wait(Until.hasObject(By.textContains("ここは操作を試すサンプル板です")), 10_000) ||
            error("${profile.name}: $title did not open; visible=${visibleSemantics(device)}")
        Thread.sleep(2_000)
        device.waitForIdle()
    }

    /** The titles of the open tabs, read from the board's catalog (the tab list is left open: only read). */
    private fun tabsInCatalog(device: UiDevice, profile: FutachaProfile): List<String> = when (profile) {
        FutachaProfile.TOSHIAKI_COMPAT -> {
            click(device, if (device.hasObject(By.desc("タブ"))) By.desc("タブ") else By.text("タブ"), "タブ")
            device.wait(Until.hasObject(By.descContains("、未読")), 5_000)
            device.findObjects(By.descContains("、未読")).map { it.contentDescription.substringBefore("、未読") }
        }
        else -> {
            click(device, By.desc("タブ表示切り替え"), "タブ表示切り替え")
            // The strip sits above the bottom bar; the catalog's own titles are above it.
            val strip = device.displayHeight * 4 / 5
            fun inStrip() = device.findObjects(By.text(java.util.regex.Pattern.compile("チュートリアル|二つ目のスレ")))
                .filter { it.visibleBounds.top > strip }.map { it.text }
            val deadline = System.currentTimeMillis() + 5_000
            var tabs = inStrip()
            while (tabs.size < 2 && System.currentTimeMillis() < deadline) { Thread.sleep(500); tabs = inStrip() }
            tabs
        }
    }

    private fun recreateLocked(profile: FutachaProfile) = smokeJourney(FutachaProfile.FUTACHA) { device ->
        enableAppLock(device)
        // The lock is shared by all modes: switch to the mode under test with the fixture, keeping the lock.
        if (profile != FutachaProfile.FUTACHA) {
            seedSmokeFixture(device, profile)
            // The switch closes the screen and reopens it a moment later; let that settle first.
            Thread.sleep(4_000)
        }
        device.pressHome()
        // The lock is applied when the activity stops; give it that moment before coming back.
        Thread.sleep(2_000)
        launchTarget(device)
        unlock(device)
        openTutorialThread(device, profile)
        killAndRestart(device, forceStop = false)
        val locked = device.wait(Until.hasObject(passwordFieldSelector("パスワード")), 10_000) &&
            device.hasObject(By.text("解除"))
        record(profile, false, "locked", "lockScreen=$locked visible=${visibleSemantics(device)}")
        check(locked) { "${profile.name}: the app came back without the lock screen after the process was killed" }
        unlock(device)
        record(profile, false, "unlocked", "thread=${isTutorialThread(device)} visible=${visibleSemantics(device)}")
    }

    private fun killAndRestart(device: UiDevice, forceStop: Boolean) {
        device.pressHome()
        device.waitForIdle()
        // Give the activity time to save its state (onStop) before the kill.
        Thread.sleep(2_000)
        device.executeShellCommand(if (forceStop) "am force-stop $TARGET_PACKAGE" else "am kill $TARGET_PACKAGE")
        val deadline = System.currentTimeMillis() + 10_000
        while (pid(device).isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(300)
        // A running foreground service (read aloud, saving) makes am kill do nothing; none is started here.
        check(pid(device).isEmpty()) { "The process is still there after ${if (forceStop) "force-stop" else "am kill"}: ${pid(device)}" }
        launchTarget(device)
        waitAppInFront(device)
        Thread.sleep(2_000)
        device.waitForIdle()
    }

    private fun pid(device: UiDevice): String = device.executeShellCommand("pidof $TARGET_PACKAGE").trim()

    /** Scrolls the thread off its first post. A swipe made while the thread is still settling can be lost: retried. */
    private fun scrollOnce(device: UiDevice) {
        val x = device.displayWidth / 2
        device.waitForIdle()
        Thread.sleep(1_000)
        repeat(3) {
            device.swipe(x, device.displayHeight * 3 / 4, x, device.displayHeight / 3, 20)
            Thread.sleep(1_500)
            if (1_364_612_020L !in postNumbers(device)) return
        }
    }

    private fun postNumbers(device: UiDevice): Set<Long> {
        val dump = ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString(Charsets.UTF_8.name())
        // Futaber puts zero-width spaces between the characters of its header.
        return Regex("""N\W?o\W?\.\W?((?:\d\W?){6,})""").findAll(dump.replace("​", ""))
            .mapNotNull { it.groupValues[1].filter(Char::isDigit).toLongOrNull() }.toSet()
    }

    /** The tutorial thread's opening post number, shown only in that thread. */
    private val TUTORIAL_THREAD_NUMBER = "No.1364612020"

    private fun isTutorialThread(device: UiDevice): Boolean =
        device.hasObject(By.textContains("ここは操作を試すサンプル板です")) || device.hasObject(By.textContains("テスト1"))

    /** Opens the mode's reply form and writes [text] into its first text field. Returns false when no form opened. */
    private fun writeDraft(device: UiDevice, profile: FutachaProfile, text: String): Boolean {
        val field = openReplyForm(device, profile) ?: return false
        field.text = text
        device.waitForIdle()
        return true
    }

    /** Opens the mode's reply form and returns its first text field, or null when no form opened. */
    private fun openReplyForm(device: UiDevice, profile: FutachaProfile): androidx.test.uiautomator.UiObject2? =
        runCatching { openReplyFormField(device, profile) }
            .onFailure { record(profile, false, "draft", "no reply form: ${it.message?.take(300)}") }
            .getOrNull()

    private fun enableAppLock(device: UiDevice) {
        openSettingsFromBoardRoot(device, FutachaProfile.FUTACHA)
        scrollAndClick(device, By.text("プライバシー・セキュリティ"), "プライバシー・セキュリティ")
        scrollTo(device, passwordFieldSelector("確認"), "起動ロックの確認欄").text = SMOKE_LOCK_PASSWORD
        scrollTo(device, passwordFieldSelector("パスワード"), "起動ロックの欄").text = SMOKE_LOCK_PASSWORD
        scrollAndClick(device, By.text("有効にする"), "起動ロックを有効にする")
        scrollTo(device, By.text("変更"), "起動ロックが有効")
    }

    private fun unlock(device: UiDevice) {
        waitFor(device, passwordFieldSelector("パスワード"), "鍵の画面").text = SMOKE_LOCK_PASSWORD
        click(device, By.text("解除"), "解除")
        waitGone(device, passwordFieldSelector("パスワード"), "鍵の画面")
    }

    private fun record(profile: FutachaProfile, forceStop: Boolean, stage: String, what: String) {
        val line = "futacha recreate|${profile.name}|${if (forceStop) "force-stop" else "am kill"}|$stage|$what"
        println(line)
        // Each journey clears logcat first, so the line also goes to the runner's own output (am instrument -r).
        InstrumentationRegistry.getInstrumentation()
            .sendStatus(2, android.os.Bundle().apply { putString("futacha-recreate", line) })
    }
}

internal fun passwordFieldSelector(label: String) = By.clazz("android.widget.EditText").hasChild(By.text(label))
