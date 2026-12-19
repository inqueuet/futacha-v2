package com.valoser.futacha.shared.classic

import android.content.ActivityNotFoundException
import androidx.compose.runtime.mutableStateOf
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ExperienceProfileUiController
import com.valoser.futacha.shared.mode.PICKER_UNAVAILABLE_MESSAGE
import com.valoser.futacha.shared.mode.SavedExperienceProfileResultGate
import com.valoser.futacha.shared.mode.launchPickerOrReport
import com.valoser.futacha.shared.mode.launchThroughResultGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * The MHT and font pickers: a picker the system cannot show (no files app, or refused) is told on the screen, which
 * stays, and leaves no token for a later result. Picking again then works.
 */
class PickerLaunchFailureTest {
    private val controller = ExperienceProfileUiController(
        isAvailable = true,
        activeProfile = ExperienceProfile.FUTABER,
        sessionGeneration = 3L,
        isSessionActive = true,
        isSessionAuthoritativelyCurrent = { true }
    )

    private fun pick(token: androidx.compose.runtime.MutableState<String?>, errors: MutableList<String>, failure: Throwable?) {
        val gate = SavedExperienceProfileResultGate(token)
        launchPickerOrReport({ errors += it }) {
            // A launch that does not throw starts the picker: the gate was empty before each pick.
            assertEquals(com.valoser.futacha.shared.mode.ResultLaunch.STARTED, launchThroughResultGate(gate, controller, null) { failure?.let { throw it } })
        }
    }

    @Test
    fun aPickerNoAppCanShowIsToldAndLeavesNoToken() {
        val token = mutableStateOf<String?>(null)
        val errors = mutableListOf<String>()
        pick(token, errors, ActivityNotFoundException("no files app"))
        assertEquals(listOf(PICKER_UNAVAILABLE_MESSAGE), errors)
        assertNull(token.value)
        // Picking again works and is waited for.
        pick(token, errors, null)
        assertEquals(1, errors.size)
        assertEquals(
            com.valoser.futacha.shared.mode.ExperienceProfileSessionToken(ExperienceProfile.FUTABER, 3L),
            com.valoser.futacha.shared.mode.decodeExperienceProfileSessionToken(token.value)
        )
    }

    @Test
    fun aPickerTheSystemRefusesIsToldAndLeavesNoToken() {
        val token = mutableStateOf<String?>(null)
        val errors = mutableListOf<String>()
        pick(token, errors, SecurityException("refused"))
        assertEquals(listOf(PICKER_UNAVAILABLE_MESSAGE), errors)
        assertNull(token.value)
    }

    @Test
    fun anyOtherFailureStillReachesTheCallerAndLeavesNoToken() {
        val token = mutableStateOf<String?>(null)
        assertFailsWith<IllegalStateException> { pick(token, mutableListOf(), IllegalStateException("bug")) }
        assertNull(token.value)
    }
}
