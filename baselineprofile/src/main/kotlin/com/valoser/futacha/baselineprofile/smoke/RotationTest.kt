package com.valoser.futacha.baselineprofile.smoke

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.valoser.futacha.baselineprofile.FutachaProfile
import com.valoser.futacha.baselineprofile.openTutorialThread
import com.valoser.futacha.baselineprofile.visibleSemantics
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 12, 12-3: MainActivity takes rotation itself (configChanges), so turning the device must keep the open thread
 * and the draft in its reply form. Per mode: open the tutorial thread, open the reply form and write a draft, turn to
 * landscape, check, turn back, check. Black box on benchmarkRelease (the design asked for a debug instrumented test;
 * the per-mode steps live here, and the R8 build is checked too). Nothing is sent.
 */
@RunWith(AndroidJUnit4::class)
class RotationTest {
    @Test fun rotationFutacha() = rotate(FutachaProfile.FUTACHA)
    @Test fun rotationToshiakiCompat() = rotate(FutachaProfile.TOSHIAKI_COMPAT)
    @Test fun rotationFutaber() = rotate(FutachaProfile.FUTABER)
    @Test fun rotationFtutter() = rotate(FutachaProfile.FTUTTER)

    private fun rotate(profile: FutachaProfile) = smokeJourney(profile) { device ->
        openTutorialThread(device, profile)
        val draft = "smoke-rotate-${profile.name.lowercase()}"
        openReplyFormField(device, profile).text = draft
        device.waitForIdle()
        try {
            device.setOrientationLeft()
            expectKept(device, profile, draft, "landscape")
            device.setOrientationNatural()
            expectKept(device, profile, draft, "portrait")
            // Then the thread itself, with the form closed (the draft is discarded; nothing is sent).
            leaveReplyForm(device, profile)
            device.setOrientationLeft()
            expectThread(device, profile, "landscape")
            device.setOrientationNatural()
            expectThread(device, profile, "portrait")
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    private fun expectThread(device: UiDevice, profile: FutachaProfile, stage: String) {
        Thread.sleep(1_500)
        device.waitForIdle()
        // The opening post's number or its poster's ID (ふたばー風 puts zero-width spaces between the characters); the
        // body text, and in ふたったー風 the number, can be off screen in landscape.
        val thread = (1..10).any {
            val dump = java.io.ByteArrayOutputStream().also { out -> device.dumpWindowHierarchy(out) }.toString("UTF-8")
            val plain = dump.replace("\u200b", "")
            // ふたったー風's thread header is the board's name with the post count; its board list has no count.
            ("No.1364612020" in plain || "ID:Mua720AI" in plain || "チュートリアル＠ふたちゃ (20)" in plain).also { found -> if (!found) Thread.sleep(500) }
        }
        report("futacha rotate|${profile.name}|$stage|thread=$thread visible=${visibleSemantics(device)}")
        check(thread) { "${profile.name}: the thread was gone after turning to $stage" }
    }

    private fun report(line: String) {
        println(line)
        InstrumentationRegistry.getInstrumentation()
            .sendStatus(2, android.os.Bundle().apply { putString("futacha-rotate", line.take(900)) })
    }

    private fun expectKept(device: UiDevice, profile: FutachaProfile, draft: String, stage: String) {
        Thread.sleep(1_500)
        device.waitForIdle()
        val draftKept = device.wait(Until.hasObject(By.textContains(draft)), 5_000)
        // The reply form covers most of the thread in some modes; leaving it is not part of this check.
        val line = "futacha rotate|${profile.name}|$stage|draft=$draftKept visible=${visibleSemantics(device)}"
        println(line)
        InstrumentationRegistry.getInstrumentation()
            .sendStatus(2, android.os.Bundle().apply { putString("futacha-rotate", line.take(900)) })
        check(draftKept) { "${profile.name}: the draft was gone after turning to $stage" }
    }
}
