package com.valoser.futacha.shared.util

import android.content.Context
import android.content.Intent

/**
 * An intent that opens this app as its launcher entry does, built without asking the package manager: every launcher
 * entry is an alias of the main activity ([LauncherAliases.MAIN_ACTIVITY]). `getLaunchIntentForPackage` is a call to
 * the system, and the start and the read-aloud notification made it on the main thread
 * (AndroidApiPlacesArchitectureTest). The watch alert opens the app the same way.
 */
fun appOpenIntent(context: Context): Intent =
    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(context, LauncherAliases.MAIN_ACTIVITY)
