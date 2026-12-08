package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppIconDeferralTest {
    @Test
    fun aliasChangeFromAVisibleActivityIsHeldOnEveryVersion() {
        assertTrue(shouldDeferLauncherAliasChange(sdkInt = 37, requestedFromActivity = true))
        assertTrue(shouldDeferLauncherAliasChange(sdkInt = 38, requestedFromActivity = true))
        // B-3 (c): older versions close the task when the alias it came from is disabled, so they hold it too.
        assertTrue(shouldDeferLauncherAliasChange(sdkInt = 36, requestedFromActivity = true))
        assertTrue(shouldDeferLauncherAliasChange(sdkInt = 26, requestedFromActivity = true))
        // The held request itself is applied through the application context.
        assertFalse(shouldDeferLauncherAliasChange(sdkInt = 37, requestedFromActivity = false))
    }

    @Test
    fun heldChangeIsAppliedOnlyWhenNoTaskOfTheAppIsVisible() {
        assertTrue(shouldApplyDeferredIconOnStop(isChangingConfigurations = false, anyAppTaskVisible = false))
        // A picker over the app's task, or a relaunched root, keeps a task visible.
        assertFalse(shouldApplyDeferredIconOnStop(isChangingConfigurations = false, anyAppTaskVisible = true))
        assertFalse(shouldApplyDeferredIconOnStop(isChangingConfigurations = true, anyAppTaskVisible = false))
    }

    // Gemini 12-07 H-06: below API 32 every stop counted as "nothing visible".
    @Test
    fun belowApi32APickerOrAStartedActivityKeepsTheAppVisible() {
        val own = "com.valoser.futacha"
        // Home pressed: nothing of the app is started and its task shows its own Activity on top.
        assertFalse(appLooksVisibleBelowApi32(processStarted = false, topActivityPackages = listOf(own), ownPackage = own))
        // Gemini 12-07 r2 R2-H5: a top Activity the system does not name counts as shown (it may be a picker).
        assertTrue(appLooksVisibleBelowApi32(processStarted = false, topActivityPackages = listOf(null), ownPackage = own))
        // A picker of another package shown in the app's task.
        assertTrue(appLooksVisibleBelowApi32(false, listOf(own, "com.android.documentsui"), own))
        // SavedHtmlViewerActivity or a mode switch's new root is started.
        assertTrue(appLooksVisibleBelowApi32(true, listOf(own), own))
    }

    // Gemini 12-07 r2 R2-H5: a picker in its own task left the app's task hidden; the change closed it and the result
    // was lost.
    @Test
    fun aHeldChangeWaitsForEveryAwaitedResult() {
        assertFalse(shouldApplyDeferredIconOnStop(isChangingConfigurations = false, anyAppTaskVisible = false, resultsAwaited = 1))
        val before = activityResultsAwaited()
        noteActivityResultAwaited()
        noteActivityResultAwaited()
        noteActivityResultReturned()
        kotlin.test.assertEquals(before + 1, activityResultsAwaited())
        noteActivityResultReturned()
        noteActivityResultReturned() // a result for a request not counted never goes below none
        kotlin.test.assertEquals(maxOf(0, before - 1), activityResultsAwaited())
    }
}
