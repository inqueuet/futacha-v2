package com.valoser.futacha.shared.util

import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The launcher entries end as exactly the asked one after any failure or process kill at any step, and on Android
 * before 13 the app never has no entry in between. Before 2026-12-15 a remembered "already applied" kept two entries
 * after a change cut between enabling the new one and disabling the old.
 */
class LauncherAliasesTest {
    /** A process kill: not an Exception, so nothing in the part catches it, as nothing runs after a real one. */
    private class Killed : Error()

    private class FakeComponents(
        override val setsAtOnce: Boolean,
        val states: MutableMap<String, Int>,
        private val failAtWrite: Int = -1,
        private val killAtWrite: Int = -1,
        private val failReads: Boolean = false,
    ) : LauncherComponents {
        var writes = 0
        val shownCounts = mutableListOf<Int>()
        override fun state(className: String): Int {
            if (failReads) throw IllegalStateException("package manager died")
            return states[className] ?: COMPONENT_ENABLED_STATE_DEFAULT
        }
        override fun set(states: List<Pair<String, Int>>) {
            val index = writes++
            if (index == failAtWrite) throw SecurityException("refused")
            // A kill in a step-by-step change: the state written so far stays; at once (API 33+) it is all or nothing.
            if (index == killAtWrite) throw Killed()
            states.forEach { (name, state) -> this.states[name] = state }
            shownCounts += LauncherAliases.ALL.count { LauncherAliases.shows(it, this.states[it] ?: COMPONENT_ENABLED_STATE_DEFAULT) }
        }
    }

    private val targets = listOf(LauncherAliases.CURRENT, LauncherAliases.CLASSIC, LauncherAliases.MIDNIGHT)

    /** The states found at a start: each entry shown alone, two shown (a cut change), the old toshiaki one, none. */
    private val starts: List<Map<String, Int>> = targets.map { shown ->
        LauncherAliases.ALL.associateWith { if (it == shown) COMPONENT_ENABLED_STATE_ENABLED else COMPONENT_ENABLED_STATE_DISABLED }
    } + listOf(
        emptyMap(),
        mapOf(LauncherAliases.CLASSIC to COMPONENT_ENABLED_STATE_ENABLED),
        mapOf(LauncherAliases.CURRENT to COMPONENT_ENABLED_STATE_DISABLED, LauncherAliases.TOSHIAKI_COMPAT to COMPONENT_ENABLED_STATE_ENABLED),
        LauncherAliases.ALL.associateWith { COMPONENT_ENABLED_STATE_DISABLED },
        mapOf(LauncherAliases.MAIN_ACTIVITY to COMPONENT_ENABLED_STATE_DISABLED),
    )

    private fun assertOnly(target: String, states: Map<String, Int>, what: String) {
        val shown = LauncherAliases.ALL.filter { LauncherAliases.shows(it, states[it] ?: COMPONENT_ENABLED_STATE_DEFAULT) }
        assertEquals(listOf(target), shown, what)
        assertEquals(COMPONENT_ENABLED_STATE_DEFAULT, states[LauncherAliases.MAIN_ACTIVITY] ?: COMPONENT_ENABLED_STATE_DEFAULT, what)
    }

    @Test fun everyStartEveryTargetAndAFaultAtEveryWriteEndsWithTheOneAskedForAtTheNextRequest() {
        var faults = 0
        for (atOnce in listOf(false, true)) for (start in starts) for (target in targets) for (kill in listOf(false, true)) {
            for (step in 0 until 6) {
                val what = "atOnce=$atOnce start=$start target=$target ${if (kill) "kill" else "failure"} at write $step"
                val states = start.toMutableMap()
                val faulty = FakeComponents(atOnce, states, failAtWrite = if (kill) -1 else step, killAtWrite = if (kill) step else -1)
                val first = runCatching { LauncherAliases.show(faulty, target) }
                if (faulty.writes > step) faults++
                if (!kill && faulty.writes > step) assertTrue(first.getOrNull() is LauncherAliasChange.Failed, what)
                if (!atOnce) assertTrue(faulty.shownCounts.all { it >= 1 }, "$what: an entry is always shown: ${faulty.shownCounts}")
                // The next request (the same process after a failure, the next start after a kill) measures again.
                val next = FakeComponents(atOnce, states)
                val answer = LauncherAliases.show(next, target)
                assertTrue(answer is LauncherAliasChange.Applied || answer is LauncherAliasChange.Unchanged, "$what: $answer")
                assertOnly(target, states, what)
                // And once right, a further request writes nothing (a write makes the system hide the app's screen).
                val again = FakeComponents(atOnce, states)
                assertEquals(LauncherAliasChange.Unchanged, LauncherAliases.show(again, target), what)
                assertEquals(0, again.writes, what)
            }
        }
        assertTrue(faults > 100, "faults made: $faults")
    }

    @Test fun anEntryThatIsAlreadyRightIsNotWrittenAgain() {
        val states = mutableMapOf(LauncherAliases.CLASSIC to COMPONENT_ENABLED_STATE_ENABLED)
        val components = FakeComponents(false, states)
        assertEquals(LauncherAliasChange.Applied, LauncherAliases.show(components, LauncherAliases.CLASSIC))
        assertEquals(1, components.writes, "only CURRENT (shown by default) is written")
        assertOnly(LauncherAliases.CLASSIC, states, "")
    }

    @Test fun aReadThatFailsIsToldNotThrown() {
        val answer = LauncherAliases.show(FakeComponents(false, mutableMapOf(), failReads = true), LauncherAliases.CLASSIC)
        assertEquals("package manager died", (answer as LauncherAliasChange.Failed).reason.message)
    }

    /** The fake makes the faults it is asked for (a fake that does not would let the sweep pass having tried nothing). */
    @Test fun theFakeFailsAndKillsWhereAsked() {
        val failing = FakeComponents(false, mutableMapOf(), failAtWrite = 0)
        assertTrue(LauncherAliases.show(failing, LauncherAliases.CLASSIC) is LauncherAliasChange.Failed)
        val states = mutableMapOf<String, Int>()
        val killing = FakeComponents(false, states, killAtWrite = 1)
        assertTrue(runCatching { LauncherAliases.show(killing, LauncherAliases.CLASSIC) }.exceptionOrNull() is Killed)
        assertEquals(COMPONENT_ENABLED_STATE_ENABLED, states[LauncherAliases.CLASSIC], "the first write stayed")
    }
}
