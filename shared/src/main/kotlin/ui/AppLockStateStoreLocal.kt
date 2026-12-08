package com.valoser.futacha.shared.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.fragment.app.FragmentActivity
import com.valoser.futacha.shared.state.AppStateStore
import java.security.KeyStore

/** The store the lock screens read (the device-credential screen, the stop screen); provided by FutachaApp. */
internal val LocalAppLockStateStore = staticCompositionLocalOf<AppStateStore?> { null }

internal tailrec fun Context.fragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.fragmentActivity()
    else -> null
}

/**
 * The Keystore key of the removed 「生体認証でも解除する」 (owner 2026-12-08: the app's lock screen never offered it). A device
 * that turned it on still holds the key; turning the lock off drops it, as before.
 */
internal const val APP_LOCK_BIOMETRIC_KEY_ALIAS = "futacha_app_lock_biometric"

internal fun deleteAppLockBiometricKeystoreEntry() {
    val _ = runCatching {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(APP_LOCK_BIOMETRIC_KEY_ALIAS)
    }
}
