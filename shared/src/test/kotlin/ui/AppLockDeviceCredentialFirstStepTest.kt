package com.valoser.futacha.shared.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/** Audit 2026-12-08 G24: a screen-lock check that failed went to the "no screen lock" path, whose OK turns the lock off. */
class AppLockDeviceCredentialFirstStepTest {
    private fun credential(secure: Boolean?) = object : AppLockDeviceCredential {
        override fun isDeviceSecure(): Boolean? = secure
        override suspend fun authenticate(): Boolean = false
    }

    @Test fun aCheckThatFailedAsksThePromptInsteadOfTurningTheLockOff() {
        assertEquals(AppLockDeviceCredentialStep.Ask, appLockDeviceCredentialFirstStep(credential(null)))
    }

    @Test fun theKnownAnswersKeepTheirSteps() {
        assertEquals(AppLockDeviceCredentialStep.Ask, appLockDeviceCredentialFirstStep(credential(true)))
        assertEquals(AppLockDeviceCredentialStep.NoScreenLock, appLockDeviceCredentialFirstStep(credential(false)))
        assertEquals(AppLockDeviceCredentialStep.Unavailable, appLockDeviceCredentialFirstStep(null))
    }
}
