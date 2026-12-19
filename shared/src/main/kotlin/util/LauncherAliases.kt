@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build

/** What [LauncherAliases.show] did. */
sealed interface LauncherAliasChange {
    /** The launcher entries were changed to show the asked one. */
    data object Applied : LauncherAliasChange

    /** They showed it already: nothing was written (a write makes the system hide the app's screen for a moment). */
    data object Unchanged : LauncherAliasChange

    /** A read or a write failed ([reason]); some entries may have changed. The next request measures them again. */
    data class Failed(val reason: Throwable) : LauncherAliasChange
}

/** The system's component states, as [LauncherAliases] reads and writes them (a test gives a fake). */
interface LauncherComponents {
    /** The state of [className]: a `PackageManager.COMPONENT_ENABLED_STATE_…` value. */
    fun state(className: String): Int

    /** Whether [set] changes every component in one step (API 33 and later). */
    val setsAtOnce: Boolean

    /** Sets each state, in order (or all at once when [setsAtOnce]), keeping the app running. */
    fun set(states: List<Pair<String, Int>>)
}

/** [LauncherComponents] of this app on the device. */
class AndroidLauncherComponents(private val packageManager: PackageManager, private val packageName: String) : LauncherComponents {
    override fun state(className: String): Int = packageManager.getComponentEnabledSetting(ComponentName(packageName, className))

    override val setsAtOnce: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    override fun set(states: List<Pair<String, Int>>) {
        if (setsAtOnce) {
            packageManager.setComponentEnabledSettings(states.map { (className, state) ->
                PackageManager.ComponentEnabledSetting(ComponentName(packageName, className), state, PackageManager.DONT_KILL_APP)
            })
        } else {
            states.forEach { (className, state) ->
                packageManager.setComponentEnabledSetting(ComponentName(packageName, className), state, PackageManager.DONT_KILL_APP)
            }
        }
    }
}

/**
 * The one part that changes which launcher entry (an activity alias) shows the app; a structural test fails any other
 * read or write of component states. It measures every entry each time and remembers nothing: before 2026-12-15 the
 * icon code returned early on a remembered "already applied", so on Android before 13 a change cut between enabling the
 * new entry and disabling the old one (a failure, the process ending) left two icons until the user chose another; a
 * mode switch and the benchmark receiver wrote the entries by themselves too.
 *
 * Before Android 13 the asked entry is enabled first, then each other one disabled, so the app never has no entry.
 */
object LauncherAliases {
    const val MAIN_ACTIVITY = "com.valoser.futacha.MainActivity"
    const val CURRENT = "com.valoser.futacha.MainActivityAliasCurrent"
    const val CLASSIC = "com.valoser.futacha.MainActivityAliasClassic"
    const val MIDNIGHT = "com.valoser.futacha.MainActivityAliasMidnight"

    /** The old toshiaki icon: never shown now, only disabled on installs that still have it. */
    const val TOSHIAKI_COMPAT = "com.valoser.futacha.MainActivityAliasToshiakiCompat"
    val ALL = listOf(CURRENT, CLASSIC, MIDNIGHT, TOSHIAKI_COMPAT)

    /** Makes [target] (one of [ALL]) the only launcher entry, and the main activity's own state the manifest's. */
    fun show(components: LauncherComponents, target: String): LauncherAliasChange {
        require(target in ALL && target != TOSHIAKI_COMPAT) { "not a launcher entry: $target" }
        return try {
            val wrong = ALL.filter { alias -> shows(alias, components.state(alias)) != (alias == target) }
            val mainWrong = components.state(MAIN_ACTIVITY) != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            if (wrong.isEmpty() && !mainWrong) return LauncherAliasChange.Unchanged
            val aliases = (listOf(target) + ALL.filter { it != target }).map { alias ->
                alias to if (alias == target) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            // Rewriting a right entry emits a change too: only the wrong ones (the asked one first) are written.
            val writes = aliases.filter { (alias, _) -> alias in wrong } +
                listOfNotNull((MAIN_ACTIVITY to PackageManager.COMPONENT_ENABLED_STATE_DEFAULT).takeIf { mainWrong })
            if (components.setsAtOnce) components.set(writes) else writes.forEach { components.set(listOf(it)) }
            LauncherAliasChange.Applied
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // a system call that fails is told, not thrown
            LauncherAliasChange.Failed(failure)
        }
    }

    /** The entries shown now, measured. */
    fun shown(components: LauncherComponents): Set<String> = ALL.filterTo(mutableSetOf()) { shows(it, components.state(it)) }

    /** Puts every entry back to the manifest's state (the benchmark's fixture only). */
    fun restoreDefaults(components: LauncherComponents) =
        components.set(ALL.map { it to PackageManager.COMPONENT_ENABLED_STATE_DEFAULT })

    /** Whether [alias] in [state] is shown: the manifest enables only [CURRENT]. */
    fun shows(alias: String, state: Int): Boolean = when (state) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> alias == CURRENT
        else -> false
    }
}
