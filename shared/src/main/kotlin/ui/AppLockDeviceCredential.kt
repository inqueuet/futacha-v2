package com.valoser.futacha.shared.ui

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Owner 2026-12-07 (external review): when a damaged settings file lost the app lock's password, the app asks for the
 * device's own screen lock before it opens, then for a new password. Replaceable in tests; the Android one is
 * [AndroidAppLockDeviceCredential].
 */
internal interface AppLockDeviceCredential {
    /**
     * Whether the device has a screen lock (PIN, pattern or password) to ask for; null when that could not be found
     * out (the prompt is then asked, and fails without a screen lock; audit 2026-12-08 G24).
     */
    fun isDeviceSecure(): Boolean?
    /** True only when the device's screen lock (or a biometric it accepts) was confirmed. */
    suspend fun authenticate(): Boolean
}

internal val LocalAppLockDeviceCredentialFactory = staticCompositionLocalOf<((Context) -> AppLockDeviceCredential?)> {
    { context -> context.fragmentActivity()?.let(::AndroidAppLockDeviceCredential) }
}

@Composable
internal fun rememberAppLockDeviceCredential(): AppLockDeviceCredential? {
    val context = LocalContext.current
    val factory = LocalAppLockDeviceCredentialFactory.current
    return remember(context, factory) { factory(context) }
}

internal class AndroidAppLockDeviceCredential(private val activity: FragmentActivity) : AppLockDeviceCredential {
    override fun isDeviceSecure(): Boolean? =
        runCatching { activity.getSystemService(KeyguardManager::class.java)?.isDeviceSecure }.getOrNull()

    override suspend fun authenticate(): Boolean = suspendCancellableCoroutine { continuation ->
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (continuation.isActive) continuation.resume(false)
                }
            }
        )
        // A device credential alone is accepted from API 30; before that it goes with a (weak) biometric.
        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BIOMETRIC_STRONG or DEVICE_CREDENTIAL
        } else {
            BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("ふたちゃのロックを解除")
            .setSubtitle("本体の画面ロックで確認してください")
            .setAllowedAuthenticators(authenticators)
            .build()
        val started = runCatching { prompt.authenticate(info) }.isSuccess
        if (!started && continuation.isActive) continuation.resume(false)
        continuation.invokeOnCancellation { prompt.cancelAuthentication() }
    }
}
