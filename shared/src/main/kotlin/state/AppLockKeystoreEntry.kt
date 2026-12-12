package com.valoser.futacha.shared.state

import java.security.KeyStore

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
