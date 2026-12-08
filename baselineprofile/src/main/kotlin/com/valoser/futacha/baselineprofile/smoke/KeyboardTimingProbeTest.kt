package com.valoser.futacha.baselineprofile.smoke

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.baselineprofile.FutachaProfile
import com.valoser.futacha.baselineprofile.TARGET_PACKAGE
import com.valoser.futacha.baselineprofile.click
import com.valoser.futacha.baselineprofile.openTutorialThread
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 12, 12-4: two waits that Phase 11 added to tests (11-1, 0c19128 and 99d23b0) avoid states a person can reach.
 * This probe looks at those states in the real app, with the animations as they are on the device, and reports what
 * happened. It only fails when it cannot drive the app; what it finds is written as `futacha-kbprobe` lines.
 *
 * A: the reply form of としあき(仮) focuses the comment and the rising keyboard moves the buttons. 手書き is tapped where
 *    it first appeared, 100–300 ms after it appeared; did the drawing screen open?
 * B: the thread search of としあき(仮), restored after the process is killed in the background, asks for the keyboard
 *    again. Back is pressed 0–300 ms after the restored field appears; how many Backs close the search (the compat
 *    test expects 3)?
 *
 * Runs only with futacha.smoke=true and futacha.keyboardProbe=true. Nothing is sent.
 */
@RunWith(AndroidJUnit4::class)
class KeyboardTimingProbeTest {
    private val delays = listOf(100L, 150L, 200L, 250L, 300L)

    @Test fun drawingButtonWhileTheKeyboardRisesLandscape() = probeDrawing(landscape = true)
    @Test fun drawingButtonWhileTheKeyboardRisesPortrait() = probeDrawing(landscape = false)
    @Test fun backRightAfterTheSearchIsRestored() = probeRestoredBack()

    private fun assumeProbe() {
        assumeTrue("the keyboard probe runs only with futacha.keyboardProbe=true",
            InstrumentationRegistry.getArguments().getString("futacha.keyboardProbe") == "true")
    }

    private fun probeDrawing(landscape: Boolean) {
        assumeProbe()
        val trials = InstrumentationRegistry.getArguments().getString("futacha.kbTrials")?.toIntOrNull() ?: 4
        smokeJourney(FutachaProfile.TOSHIAKI_COMPAT) { device ->
            openTutorialThread(device, FutachaProfile.TOSHIAKI_COMPAT)
            try {
                if (landscape) device.setOrientationLeft() else device.setOrientationNatural()
                Thread.sleep(1_500)
                val stage = if (landscape) "landscape" else "portrait"
                for (delay in delays) repeat(trials) { trial ->
                    waitForThread(device)
                    click(device, By.desc("書き込み"), "スレの書き込み")
                    val first = device.wait(Until.findObject(By.desc("手書き")), 10_000)
                        ?: error("no 手書き in the reply form")
                    val appeared = System.currentTimeMillis()
                    val where = Rect(first.visibleBounds)
                    Thread.sleep((delay - (System.currentTimeMillis() - appeared)).coerceAtLeast(0))
                    device.click(where.centerX(), where.centerY())
                    val drawing = device.wait(Until.hasObject(By.desc("元に戻す")), 3_000)
                    val settled = device.findObject(By.desc("手書き"))?.visibleBounds
                    report("A|$stage|delay=$delay|trial=${trial + 1}|drawing=$drawing|first=$where|settled=$settled|" +
                        "ime=${imeShown(device)}")
                    leaveForm(device)
                }
            } finally {
                device.setOrientationNatural()
                device.unfreezeRotation()
            }
        }
    }

    private fun probeRestoredBack() {
        assumeProbe()
        val trials = InstrumentationRegistry.getArguments().getString("futacha.kbTrials")?.toIntOrNull() ?: 2
        for (delay in listOf(0L) + delays) repeat(trials) { trial ->
            smokeJourney(FutachaProfile.TOSHIAKI_COMPAT) { device ->
                openTutorialThread(device, FutachaProfile.TOSHIAKI_COMPAT)
                click(device, By.desc("レス検索"), "レス検索")
                val field = device.wait(Until.findObject(By.pkg(TARGET_PACKAGE).clazz("android.widget.EditText")), 10_000)
                    ?: error("no thread search field")
                field.text = "チュートリアル"
                device.waitForIdle()
                Thread.sleep(1_000)
                device.pressHome()
                device.waitForIdle()
                Thread.sleep(2_000)
                device.executeShellCommand("am kill $TARGET_PACKAGE")
                val deadline = System.currentTimeMillis() + 10_000
                while (device.executeShellCommand("pidof $TARGET_PACKAGE").isNotBlank() &&
                    System.currentTimeMillis() < deadline) Thread.sleep(300)
                check(device.executeShellCommand("pidof $TARGET_PACKAGE").isBlank()) { "the process is still there" }
                com.valoser.futacha.baselineprofile.launchTarget(device)
                val restored = device.wait(Until.findObject(By.pkg(TARGET_PACKAGE).clazz("android.widget.EditText")), 15_000)
                if (restored == null) {
                    report("B|delay=$delay|trial=${trial + 1}|restored=false")
                    return@smokeJourney
                }
                val appeared = System.currentTimeMillis()
                Thread.sleep((delay - (System.currentTimeMillis() - appeared)).coerceAtLeast(0))
                val imeAtFirstBack = imeShown(device)
                var backs = 0
                while (backs < 6 && device.hasObject(By.pkg(TARGET_PACKAGE).clazz("android.widget.EditText"))) {
                    device.pressBack()
                    backs++
                    Thread.sleep(800)
                }
                val stillOpen = device.hasObject(By.pkg(TARGET_PACKAGE).clazz("android.widget.EditText"))
                report("B|delay=$delay|trial=${trial + 1}|restored=true|text=${restored.text}|" +
                    "imeAtFirstBack=$imeAtFirstBack|backsToClose=${if (stillOpen) "more than 6" else backs}")
            }
        }
    }

    private fun waitForThread(device: UiDevice) {
        check(device.wait(Until.hasObject(By.desc("書き込み")), 10_000)) { "not on the thread" }
    }

    /** Leaves the drawing screen or the reply form without sending; an empty form closes on Back. */
    private fun leaveForm(device: UiDevice) {
        repeat(6) {
            if (device.hasObject(By.desc("書き込み")) && !device.hasObject(By.desc("手書き"))) return
            // The drawing screen leaves by its own 戻る (on the real device it did not take the Back key).
            val back = device.findObject(By.text("戻る"))
            if (back != null) back.click() else device.pressBack()
            device.waitForIdle()
            Thread.sleep(600)
            // A discard question, if the drawing or the form asks one.
            // The drawing asks 「画像が保存されていません」 and leaves by 「送信画面に戻る」.
            device.findObject(By.text(java.util.regex.Pattern.compile("送信画面に戻る|破棄|閉じる|はい")))?.click()
        }
    }

    private fun imeShown(device: UiDevice): Boolean =
        device.executeShellCommand("dumpsys input_method").lineSequence().any { it.trim() == "mInputShown=true" }

    private fun report(line: String) {
        println(line)
        InstrumentationRegistry.getInstrumentation()
            .sendStatus(2, android.os.Bundle().apply { putString("futacha-kbprobe", line.take(900)) })
    }
}
