package com.valoser.futacha.shared.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.fragment.app.FragmentActivity
import com.valoser.futacha.shared.state.AppStateStore

/** The store the lock screens read (the device-credential screen, the stop screen); provided by FutachaApp. */
internal val LocalAppLockStateStore = staticCompositionLocalOf<AppStateStore?> { null }

internal tailrec fun Context.fragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.fragmentActivity()
    else -> null
}
