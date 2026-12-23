package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.mode.launchThroughResultGate
import com.valoser.futacha.shared.mode.ResultLaunch
import androidx.compose.runtime.mutableStateOf
import com.valoser.futacha.shared.testing.NeverCalled
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.ExperienceProfileSessionToken
import com.valoser.futacha.shared.mode.ExperienceProfileUiController
import com.valoser.futacha.shared.mode.SavedExperienceProfileResultGate
import com.valoser.futacha.shared.mode.decodeExperienceProfileSessionToken
import com.valoser.futacha.shared.mode.encodeExperienceProfileSessionToken
import org.junit.Rule

class SavedExperienceProfileResultGateTest {
    @get:Rule val never = NeverCalled()

    private val controller = ExperienceProfileUiController(
        isAvailable = true,
        activeProfile = ExperienceProfile.TOSHIAKI_COMPAT,
        sessionGeneration = 12L,
        isSessionActive = true,
        isSessionAuthoritativelyCurrent = { true }
    )

    @Test
    fun resultAfterProcessRecreationIsDeliveredFromTheSavedToken() {
        val beforeDeath = SavedExperienceProfileResultGate(mutableStateOf(null))
        val saved = mutableStateOf<String?>(null)
        assertTrue(SavedExperienceProfileResultGate(saved).markLaunched(controller))

        // The previous in-memory gate starts empty after recreation and dropped the result.
        assertNull(beforeDeath.consumeIfCurrent(controller))

        val restored = SavedExperienceProfileResultGate(mutableStateOf(saved.value))
        assertEquals(
            ExperienceProfileSessionToken(ExperienceProfile.TOSHIAKI_COMPAT, 12L),
            restored.consumeIfCurrent(controller)
        )
        // Delivered once only.
        assertNull(restored.consumeIfCurrent(controller))
    }

    @Test
    fun restoredTokenIsStillRejectedAfterAProfileChange() {
        val saved = mutableStateOf<String?>(null)
        assertTrue(SavedExperienceProfileResultGate(saved).markLaunched(controller))

        val restored = SavedExperienceProfileResultGate(mutableStateOf(saved.value))

        assertNull(restored.consumeIfCurrent(controller.copy(sessionGeneration = 13L)))
    }

    @Test
    fun clearedOrMalformedTokensAuthorizeNothing() {
        val state = mutableStateOf<String?>(null)
        val gate = SavedExperienceProfileResultGate(state)
        assertTrue(gate.markLaunched(controller))
        gate.clear()
        assertNull(gate.consumeIfCurrent(controller))

        listOf("", "toshiaki_compat", "unknown:12", "toshiaki_compat:x", ":12").forEach { value ->
            assertNull(decodeExperienceProfileSessionToken(value), value)
        }
        assertEquals(
            ExperienceProfileSessionToken(ExperienceProfile.FUTACHA, 3L),
            decodeExperienceProfileSessionToken(
                encodeExperienceProfileSessionToken(ExperienceProfileSessionToken(ExperienceProfile.FUTACHA, 3L))
            )
        )
    }

    @Test
    fun aSecondLaunchWhileOneIsWaitedForIsRefusedAndKeepsTheFirst() {
        val token = mutableStateOf<String?>(null)
        val purpose = mutableStateOf<String?>(null)
        val gate = SavedExperienceProfileResultGate(token, purpose)
        assertEquals(ResultLaunch.STARTED, launchThroughResultGate(gate, controller, "first") { })
        val firstToken = token.value
        var launchedAgain = false
        assertEquals(ResultLaunch.ALREADY_WAITING, launchThroughResultGate(gate, controller.copy(sessionGeneration = 13L), "second") { launchedAgain = true })
        assertEquals(false, launchedAgain, "the other app is not started again")
        assertEquals(firstToken, token.value)
        assertEquals("first", gate.purpose())
        // A second launch that throws does not take the first one's token away either.
        assertEquals(ResultLaunch.ALREADY_WAITING, launchThroughResultGate(gate, controller, "third") { never("never runs") })
        assertEquals("first", gate.purpose())
        assertEquals(ExperienceProfileSessionToken(ExperienceProfile.TOSHIAKI_COMPAT, 12L), gate.consumeIfCurrent(controller))
        // Answered once: the next launch starts.
        assertEquals(ResultLaunch.STARTED, launchThroughResultGate(gate, controller, "fourth") { })
    }

    @Test
    fun thePurposeComesBackToAScreenMadeAgain() {
        val token = mutableStateOf<String?>(null)
        val purpose = mutableStateOf<String?>(null)
        assertEquals(ResultLaunch.STARTED, launchThroughResultGate(SavedExperienceProfileResultGate(token, purpose), controller, "font:7") { })
        // The screen is made again from saved state: only the saved values carry over.
        val restored = SavedExperienceProfileResultGate(mutableStateOf(token.value), mutableStateOf(purpose.value))
        assertTrue(restored.waiting())
        assertEquals("font:7", restored.purpose())
        assertEquals(ExperienceProfileSessionToken(ExperienceProfile.TOSHIAKI_COMPAT, 12L), restored.consumeIfCurrent(controller))
        assertNull(restored.purpose())
    }

    @Test
    fun aLaunchThatThrowsLeavesNothingWaited() {
        val token = mutableStateOf<String?>(null)
        val purpose = mutableStateOf<String?>(null)
        val gate = SavedExperienceProfileResultGate(token, purpose)
        val thrown = runCatching { launchThroughResultGate(gate, controller, "x") { throw SecurityException("refused") } }
        assertTrue(thrown.exceptionOrNull() is SecurityException)
        assertNull(token.value)
        assertNull(purpose.value)
        assertEquals(ResultLaunch.STARTED, launchThroughResultGate(gate, controller, "y") { })
    }
}
