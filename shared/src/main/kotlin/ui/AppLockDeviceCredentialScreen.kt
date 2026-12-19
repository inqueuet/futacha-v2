package com.valoser.futacha.shared.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.state.APP_LOCK_PASSWORD_MAX_LENGTH
import com.valoser.futacha.shared.state.APP_LOCK_PASSWORD_MIN_LENGTH
import com.valoser.futacha.shared.state.isValidAppLockPassword
import kotlinx.coroutines.launch

/** What the lock shows while its password is the "lost, ask the device" marker. */
internal enum class AppLockDeviceCredentialStep { Ask, NewPassword, NoScreenLock, Unavailable }

/**
 * Where the screen starts: a device without a screen lock falls back to today's unlock with a notice (owner). Only a
 * known "no screen lock" goes there; a check that failed asks the prompt instead of turning the lock off (audit
 * 2026-12-08 G24).
 */
internal fun appLockDeviceCredentialFirstStep(credential: AppLockDeviceCredential?): AppLockDeviceCredentialStep = when {
    credential == null -> AppLockDeviceCredentialStep.Unavailable
    credential.isDeviceSecure() == false -> AppLockDeviceCredentialStep.NoScreenLock
    else -> AppLockDeviceCredentialStep.Ask
}

internal const val APP_LOCK_DEVICE_CREDENTIAL_EXPLANATION =
    "設定ファイルが破損していたため、アプリロックのパスワードを読み取れませんでした。本体の画面ロックで確認してください。"
internal const val APP_LOCK_RECOVERY_SAVE_FAILED = "保存できませんでした。もう一度お試しください。"
internal const val APP_LOCK_NO_SCREEN_LOCK_EXPLANATION =
    "設定ファイルが破損していたため、アプリロックのパスワードを読み取れませんでした。本体に画面ロックがないため、アプリロックを解除します。必要な場合は設定から新しいパスワードを設定してください。"

/**
 * Owner 2026-12-07 (external review): the lock whose password a damaged settings file lost. The device's screen lock
 * is asked for first; after it, a new password (or 「あとで」, which turns the lock off as the old recovery did). A device
 * with no screen lock gets today's unlock with a notice. Nothing opens until one of these ends.
 */
@Composable
internal fun AppLockDeviceCredentialScreen(
    onUnlocked: () -> Unit,
    modifier: Modifier = Modifier,
    stateStore: com.valoser.futacha.shared.state.AppStateStore? = null,
) {
    // The app's lock gate composes outside the app tree's providers, so it hands the store in (emulator 2026-12-08:
    // without it neither 「設定する」 nor 「あとで」 could do anything and the app stayed locked).
    val store = stateStore ?: LocalAppLockStateStore.current
    val credential = rememberAppLockDeviceCredential()
    var step by remember(credential) { mutableStateOf(appLockDeviceCredentialFirstStep(credential)) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var autoPrompted by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val currentOnUnlocked by rememberUpdatedState(onUnlocked)

    fun ask() {
        val active = credential ?: return
        if (busy) return
        busy = true
        scope.launch {
            val ok = try { active.authenticate() } finally { busy = false }
            if (ok) {
                message = null
                step = AppLockDeviceCredentialStep.NewPassword
            } else {
                message = "確認できませんでした。もう一度お試しください。"
            }
        }
    }

    /** Turns the lost lock off (the marker goes) and opens the app. */
    fun openWithoutLock() {
        val activeStore = store ?: return
        if (busy) return
        busy = true
        scope.launch {
            try {
                // Not kept (a write failure): the lock stays and nothing opens (audit 2026-12-08 G25).
                if (activeStore.clearAppLockPassword()) currentOnUnlocked() else message = APP_LOCK_RECOVERY_SAVE_FAILED
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(step) {
        if (step == AppLockDeviceCredentialStep.Ask && !autoPrompted) {
            autoPrompted = true
            ask()
        }
    }

    // Above the keyboard and scrollable: on a phone held sideways or with the keyboard up the card is taller than the
    // screen, and 「設定する」 was out of reach (audit 2026-12-08 G28).
    Box(modifier = modifier.fillMaxSize().imePadding().padding(24.dp), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp),
            shape = MaterialTheme.shapes.large,
            tonalElevation = 3.dp
        ) {
            Column(
                modifier = Modifier.testTag(APP_LOCK_RECOVERY_CARD_TAG).verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
                Text("ふたちゃ", style = MaterialTheme.typography.headlineSmall)
                when (step) {
                    AppLockDeviceCredentialStep.Ask -> {
                        Text(APP_LOCK_DEVICE_CREDENTIAL_EXPLANATION, style = MaterialTheme.typography.bodyMedium)
                        message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        Button(onClick = { ask() }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("app-lock-device-credential")) {
                            Text("本体の画面ロックで確認")
                        }
                    }
                    AppLockDeviceCredentialStep.NewPassword -> {
                        NewAppLockPasswordForm(
                            busy = busy,
                            onSet = { password ->
                                val activeStore = store
                                if (activeStore != null && !busy) {
                                    busy = true
                                    scope.launch {
                                        try {
                                            // Not kept: the screen stays and says so, instead of opening with no password
                                            // (audit 2026-12-08 G25).
                                            if (activeStore.setAppLockPassword(password)) currentOnUnlocked()
                                            else message = APP_LOCK_RECOVERY_SAVE_FAILED
                                        } finally {
                                            busy = false
                                        }
                                    }
                                }
                            },
                            onLater = { openWithoutLock() }
                        )
                        // Only after a failed save (audit 2026-12-08 G25).
                        message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                    AppLockDeviceCredentialStep.NoScreenLock -> {
                        Text(APP_LOCK_NO_SCREEN_LOCK_EXPLANATION, style = MaterialTheme.typography.bodyMedium)
                        message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        Button(onClick = { openWithoutLock() }, enabled = !busy && store != null, modifier = Modifier.fillMaxWidth().testTag("app-lock-no-screen-lock-ok")) {
                            Text("OK")
                        }
                    }
                    AppLockDeviceCredentialStep.Unavailable -> {
                        // Fail closed: without a way to ask, the app stays locked.
                        Text("本体の画面ロックで確認できませんでした。アプリを開き直してください。", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun NewAppLockPasswordForm(busy: Boolean, onSet: (String) -> Unit, onLater: () -> Unit) {
    // A refused paste is told under its field, and the password is not set until it is entered again (MaskedInput).
    val password = remember { MaskedInput(APP_LOCK_PASSWORD_MAX_LENGTH) }
    val confirm = remember { MaskedInput(APP_LOCK_PASSWORD_MAX_LENGTH) }
    val valid = isValidAppLockPassword(password.text)
    val matches = password.text == confirm.text
    Text("確認しました。新しいアプリロックのパスワードを設定してください。", style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        value = password.shown,
        onValueChange = password::edit,
        label = { Text("新しいパスワード（${APP_LOCK_PASSWORD_MIN_LENGTH}文字以上）") },
        singleLine = true,
        enabled = !busy,
        isError = password.refused,
        supportingText = password.refusal?.let { refusal -> { Text(refusal) } },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().testTag("app-lock-new-password")
    )
    OutlinedTextField(
        value = confirm.shown,
        onValueChange = confirm::edit,
        label = { Text("もう一度入力") },
        singleLine = true,
        enabled = !busy,
        isError = confirm.refused || (confirm.text.isNotEmpty() && !matches),
        supportingText = confirm.refusal?.let { refusal -> { Text(refusal) } }
            ?: if (confirm.text.isNotEmpty() && !matches) { { Text("パスワードが一致しません。") } } else null,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().testTag("app-lock-new-password-confirm")
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onLater, enabled = !busy, modifier = Modifier.testTag("app-lock-new-password-later")) {
            Text("あとで（ロックを解除）")
        }
        Button(onClick = { onSet(password.text) }, enabled = !busy && valid && matches && !password.refused && !confirm.refused, modifier = Modifier.testTag("app-lock-new-password-set")) {
            Text("設定する")
        }
    }
}

/** The recovery card's scrolling column (tests). */
internal const val APP_LOCK_RECOVERY_CARD_TAG = "appLockRecoveryCard"
