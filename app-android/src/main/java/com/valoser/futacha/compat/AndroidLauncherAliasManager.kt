package com.valoser.futacha.compat

import android.content.Context
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.util.AndroidLauncherComponents
import com.valoser.futacha.shared.util.LauncherAliasChange
import com.valoser.futacha.shared.util.LauncherAliases

fun interface AndroidLauncherAliasReconciler {
    fun reconcile(profile: ExperienceProfile, preferredFutachaIcon: AppIconVariant)
}

/** The mode switch's view of the launcher entries, through [LauncherAliases] (the one part that changes them). */
class AndroidLauncherAliasManager(context: Context) : AndroidLauncherAliasReconciler {
    private val components = context.applicationContext.let { AndroidLauncherComponents(it.packageManager, it.packageName) }

    /** Every mode shows the user's chosen icon. A change that fails throws, as the switch expects. */
    override fun reconcile(profile: ExperienceProfile, preferredFutachaIcon: AppIconVariant) {
        val target = when (preferredFutachaIcon) {
            AppIconVariant.Current -> CURRENT_ALIAS
            AppIconVariant.Classic -> CLASSIC_ALIAS
            AppIconVariant.Midnight -> MIDNIGHT_ALIAS
        }
        when (val change = LauncherAliases.show(components, target)) {
            LauncherAliasChange.Applied, LauncherAliasChange.Unchanged -> Unit
            is LauncherAliasChange.Failed -> throw change.reason
        }
    }

    fun enabledAliases(): Set<String> = LauncherAliases.shown(components)

    companion object {
        const val CURRENT_ALIAS = LauncherAliases.CURRENT
        const val CLASSIC_ALIAS = LauncherAliases.CLASSIC
        const val MIDNIGHT_ALIAS = LauncherAliases.MIDNIGHT
        const val TOSHIAKI_COMPAT_ALIAS = LauncherAliases.TOSHIAKI_COMPAT
        val ALL_ALIASES = LauncherAliases.ALL
    }
}
