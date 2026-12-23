package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandId
import com.valoser.futacha.shared.ai.futachaAiCommandParameterRefusal
import com.valoser.futacha.shared.ai.acceptFutachaAiCommandParameters
import com.valoser.futacha.shared.ai.FutachaAiParameters
import com.valoser.futacha.shared.ai.withoutFutachaAiCommandIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A command from another app (an assistant through App Functions) is refused before it is queued while the app is
 * locked or AI commands are off; its parameters are kept whole or refused, never cut; its id is read as the app reads it.
 */
class ExternalAiCommandAdmissionTest {
    private val search = FutachaAiCommand(FutachaAiAction.entries.first { !FutachaAiCommand(it).isAllowedWhenAiCommandsDisabled() })
    private val settings = FutachaAiCommand(FutachaAiAction.OpenGlobalSettings)

    @Test fun everyCombinationOfLockAndSettingIsDecided() {
        for (lockSet in listOf(false, true)) for (shown in listOf(false, true)) for (on in listOf(false, true)) {
            for (command in listOf(search, settings)) {
                val refusal = externalAiCommandRefusal(lockSet, shown, on, command)
                val expected = when {
                    lockSet && !shown -> ExternalAiCommandRefusal.Locked
                    !on && command === search -> ExternalAiCommandRefusal.AiCommandsOff
                    else -> null
                }
                assertEquals(expected, refusal, "lock $lockSet, shown unlocked $shown, AI on $on, ${command.action}")
            }
        }
    }

    /** The lock holder tells the process-wide flag at each change; a new process starts locked. */
    @Test fun theLockHolderTellsWhetherTheAppIsShownUnlocked() {
        val holder = FutachaAppLockHolder()
        assertFalse(AppShownUnlocked.value, "a holder not yet unlocked counts as locked")
        holder.unlockSession()
        holder.setContentVisible(true)
        assertTrue(AppShownUnlocked.value)
        holder.lockSession()
        assertFalse(AppShownUnlocked.value, "locked again: another app's command is refused")
    }

    @Test fun parametersAreKeptWholeOrRefusedAtEveryLimit() {
        val max = 12_000
        assertNull(futachaAiCommandParameterRefusal(mapOf("text" to "a".repeat(max))))
        assertNotNull(futachaAiCommandParameterRefusal(mapOf("text" to "a".repeat(max + 1))), "cut to 12,000 and run")
        assertNull(futachaAiCommandParameterRefusal(mapOf("k".repeat(64) to "v")))
        assertNotNull(futachaAiCommandParameterRefusal(mapOf("k".repeat(65) to "v")))
        assertNull(futachaAiCommandParameterRefusal((1..32).associate { "p$it" to "v" }))
        assertNotNull(futachaAiCommandParameterRefusal((1..33).associate { "p$it" to "v" }))
        assertNotNull(futachaAiCommandParameterRefusal(mapOf("text" to "a\u0000b")))
        // What is not refused is kept whole.
        val kept = mapOf("text" to "a".repeat(max), "k".repeat(64) to "v")
        assertEquals(FutachaAiParameters.Accepted(kept), acceptFutachaAiCommandParameters(kept))
    }

    /** An over-long id is unusable as the app reads it (never a fresh random id); the aliases go with any spelling. */
    @Test fun theIdIsReadAsTheAppReadsIt() {
        val long = "x".repeat(129)
        assertEquals(FutachaAiCommandId.Unusable, FutachaAiCommand(search.action, mapOf("command_id" to long)).id())
        assertEquals(FutachaAiCommandId.Id("abc"), FutachaAiCommand(search.action, mapOf("CommandId" to "abc")).id())
        assertEquals(mapOf("q" to "1"), mapOf("command-id" to "a", "commandId" to "b", "q" to "1").withoutFutachaAiCommandIds())
    }

    private fun queue(
        arrival: ExternalAiArrival,
        lockSet: Boolean,
        aiOn: Boolean = true,
        command: FutachaAiCommand = search,
        meanwhile: () -> Unit = {},
        full: Boolean = false,
    ): Pair<ExternalAiQueueing, List<FutachaAiCommand>> {
        val queued = mutableListOf<FutachaAiCommand>()
        val answer = kotlinx.coroutines.runBlocking {
            queueExternalAiCommand(
                command = command,
                arrival = arrival,
                // The waits before the queue (reading the settings) are where the lock may change.
                readLockSet = { meanwhile(); lockSet },
                readAiCommandsOn = { aiOn },
                lockThread = kotlinx.coroutines.Dispatchers.Unconfined,
                enqueue = { if (full) false else { queued += it; true } },
            )
        }
        return answer to queued
    }

    private fun shown(unlocked: Boolean): ExternalAiArrival {
        AppShownUnlocked.resetForTest()
        AppShownUnlocked.report(unlocked)
        return ExternalAiArrival.now()
    }

    /**
     * The lock is checked again where the command is queued, in the same step: a command that arrived while locked is
     * refused although the app was unlocked meanwhile, and one that arrived unlocked is refused when the app was locked
     * meanwhile (or locked and unlocked again). Nothing is queued for any of them.
     */
    @Test fun aLockChangeWhileTheCommandWaitsRefusesIt() {
        val locked = shown(unlocked = false)
        assertEquals(ExternalAiQueueing.Refused(ExternalAiCommandRefusal.Locked) to emptyList(), queue(locked, lockSet = true, meanwhile = { AppShownUnlocked.report(true) }))
        val unlocked = shown(unlocked = true)
        assertEquals(ExternalAiQueueing.Refused(ExternalAiCommandRefusal.Locked) to emptyList(), queue(unlocked, lockSet = true, meanwhile = { AppShownUnlocked.report(false) }))
        val again = shown(unlocked = true)
        val relocked = queue(again, lockSet = true, meanwhile = { AppShownUnlocked.report(false); AppShownUnlocked.report(true) })
        assertEquals(ExternalAiQueueing.Refused(ExternalAiCommandRefusal.Locked) to emptyList(), relocked)
        AppShownUnlocked.resetForTest()
    }

    /** What must still go in: shown unlocked throughout, or no lock set at all (the app shown or opened meanwhile). */
    @Test fun aCommandThatMayRunIsQueued() {
        val unlocked = shown(unlocked = true)
        assertEquals(ExternalAiQueueing.Queued to listOf(search), queue(unlocked, lockSet = true))
        val notShown = shown(unlocked = false)
        assertEquals(ExternalAiQueueing.Queued to listOf(search), queue(notShown, lockSet = false, meanwhile = { AppShownUnlocked.report(true) }))
        // AI commands off: refused, except a command allowed then; a full queue is told apart from a refusal.
        assertEquals(ExternalAiQueueing.Refused(ExternalAiCommandRefusal.AiCommandsOff) to emptyList(), queue(shown(true), lockSet = false, aiOn = false))
        assertEquals(ExternalAiQueueing.Queued to listOf(settings), queue(shown(true), lockSet = false, aiOn = false, command = settings))
        assertEquals(ExternalAiQueueing.Busy to emptyList(), queue(shown(true), lockSet = false, full = true))
        AppShownUnlocked.resetForTest()
    }
}
