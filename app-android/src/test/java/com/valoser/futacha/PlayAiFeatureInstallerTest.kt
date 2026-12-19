package com.valoser.futacha

import com.google.android.play.core.splitinstall.model.SplitInstallErrorCode
import com.valoser.futacha.shared.media.analysis.AiFeatureFailure
import com.valoser.futacha.shared.media.analysis.AiFeatureInstallState
import org.junit.Assert.assertEquals
import org.junit.Test

/** 11-8: Play's error codes become the reasons the model dialog names. */
class PlayAiFeatureInstallerTest {
    // Play answers false when it cannot start the confirmation; only an exception left the state before, and the
    // only button (確認する) did nothing again and again.
    @Test fun aConfirmationPlayCouldNotStartLeavesAFailureToRetry() {
        val failed = AiFeatureInstallState.Failed(AiFeatureFailure.OTHER)
        assertEquals(failed, PlayAiFeatureInstaller.confirmationFailure(Result.success(false)))
        assertEquals(failed, PlayAiFeatureInstaller.confirmationFailure(Result.failure(android.content.IntentSender.SendIntentException())))
        assertEquals(null, PlayAiFeatureInstaller.confirmationFailure(Result.success(true)))
        val source = java.io.File("src/main/java/com/valoser/futacha/PlayAiFeatureInstaller.kt").readText()
        val confirm = source.substringAfter("override fun confirm()").substringBefore("\n    }\n")
        assertEquals(true, confirm.contains("confirmationFailure(started)?.let"))
    }

    @Test fun playErrorsMapToTheShownReasons() {
        assertEquals(AiFeatureFailure.NETWORK, PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.NETWORK_ERROR))
        assertEquals(AiFeatureFailure.STORAGE, PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.INSUFFICIENT_STORAGE))
        // A GitHub reference app or a device without Play: nothing to retry.
        assertEquals(AiFeatureFailure.NOT_FROM_PLAY, PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.PLAY_STORE_NOT_FOUND))
        assertEquals(AiFeatureFailure.NOT_FROM_PLAY, PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.APP_NOT_OWNED))
        assertEquals(AiFeatureFailure.NOT_FROM_PLAY, PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.API_NOT_AVAILABLE))
        assertEquals(AiFeatureFailure.OTHER, PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.INTERNAL_ERROR))
    }

    // Phase 11 audit: a base 参考アプリ installed by hand on a device with Play got a 再試行 that could never work.
    @Test fun aModulePlayDoesNotHaveForThisInstallIsNotAPlayInstall() {
        assertEquals(AiFeatureFailure.NOT_FROM_PLAY, PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.MODULE_UNAVAILABLE))
    }

    // Phase 11 audit: a request whose news never came left "preparing" for good.
    @Test fun aRequestUnderWayIsNotRepeatedUnlessPlayHasGoneQuiet() {
        val under = listOf(AiFeatureInstallState.Pending, AiFeatureInstallState.Installing, AiFeatureInstallState.Downloading(1, 10))
        under.forEach { state ->
            org.junit.Assert.assertFalse(PlayAiFeatureInstaller.shouldRequestInstall(state, sinceLastNewsMillis = 5_000))
            org.junit.Assert.assertTrue(PlayAiFeatureInstaller.shouldRequestInstall(state, PlayAiFeatureInstaller.STALE_WAIT_MILLIS))
        }
        listOf(AiFeatureInstallState.Missing, AiFeatureInstallState.NeedsConfirmation,
            AiFeatureInstallState.Failed(AiFeatureFailure.NETWORK)).forEach { state ->
            org.junit.Assert.assertTrue(PlayAiFeatureInstaller.shouldRequestInstall(state, sinceLastNewsMillis = 0))
        }
    }

    @Test fun theModuleNameIsTheFeatureProject() {
        assertEquals("feature_ai", PlayAiFeatureInstaller.MODULE)
    }

    /** Failed, canceled and installed end a session; every other status is progress of it. */
    @Test fun failedCanceledAndInstalledEndASession() {
        val s = com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus::class.java
        val statuses = s.fields.filter { it.type == Int::class.javaPrimitiveType }.associate { it.name to it.getInt(null) }
        assertEquals(
            setOf("FAILED", "CANCELED", "INSTALLED"),
            statuses.filterValues { PlayAiFeatureInstaller.isFinalSessionStatus(it) }.keys,
        )
    }
}
