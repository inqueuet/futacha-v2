package com.valoser.futacha.shared.ui.board.settings

import com.valoser.futacha.shared.util.BoundedSavedNullableText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.valoser.futacha.shared.state.APP_LOCK_PASSWORD_MIN_LENGTH
import com.valoser.futacha.shared.state.APP_LOCK_PASSWORD_MAX_LENGTH
import com.valoser.futacha.shared.state.isValidAppLockPassword
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.rememberStableTextInputState
import com.valoser.futacha.shared.ui.board.SettingsSection


@Composable
internal fun GlobalSettingsSecuritySection(
    isAppLockEnabled: Boolean,
    onAppLockPasswordChanged: suspend (String) -> Boolean,
    onAppLockCleared: suspend () -> Boolean,
    settingsEntries: List<GlobalSettingsEntry>,
    linkCallbacks: GlobalSettingsLinkCallbacks
) {
    SettingsSection(
        title = "プライバシー・セキュリティ",
        icon = Icons.Rounded.Lock,
        description = "画面のプライバシー表示、起動ロック、Cookie、ポリシーを設定します。"
    ) {
        LocalFutachaSharedFeatures.current?.let { features ->
            TextButton(onClick = { features.openSettings("privacy") }, modifier = Modifier.fillMaxWidth()) {
                Text("プライバシー表示")
            }
        }
        GlobalSettingsAppLockControls(
            isAppLockEnabled = isAppLockEnabled,
            onAppLockPasswordChanged = onAppLockPasswordChanged,
            onAppLockCleared = onAppLockCleared
        )
        if (settingsEntries.isNotEmpty()) {
            HorizontalDivider()
            GlobalSettingsEntryRows(
                settingsEntries = settingsEntries,
                linkCallbacks = linkCallbacks
            )
        }
    }
}


@Composable
private fun GlobalSettingsAppLockControls(
    isAppLockEnabled: Boolean,
    onAppLockPasswordChanged: suspend (String) -> Boolean,
    onAppLockCleared: suspend () -> Boolean
) {
    // The save outlasts this item, and so does the telling of its failure: scrolled away or left, the person took the lock
    // for set.
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val sharedNotices = com.valoser.futacha.shared.ui.board.LocalFutachaSharedSnackbar.current
    // Not saveable: saved instance state is handed to the OS in plain text and
    // can outlive the process, so a password being typed stays only in memory
    // (like the API key editor).
    // A refused paste is told under its field, and nothing is set until it is entered again (MaskedInput).
    val password = remember(isAppLockEnabled) { com.valoser.futacha.shared.ui.MaskedInput(APP_LOCK_PASSWORD_MAX_LENGTH) }
    val confirmation = remember(isAppLockEnabled) { com.valoser.futacha.shared.ui.MaskedInput(APP_LOCK_PASSWORD_MAX_LENGTH) }
    var errorMessage by rememberSaveable(isAppLockEnabled, stateSaver = BoundedSavedNullableText) { mutableStateOf<String?>(null) }
    suspend fun tellNotSaved(message: String) {
        errorMessage = message
        sharedNotices?.tell(message)
    }
    val passwordInputState = rememberStableTextInputState(
        text = password.shown,
        onTextChange = {
            password.edit(it)
            errorMessage = null
        }
    )
    val confirmationInputState = rememberStableTextInputState(
        text = confirmation.shown,
        onTextChange = {
            confirmation.edit(it)
            errorMessage = null
        }
    )
    val actionLabel = if (isAppLockEnabled) "変更" else "有効にする"

    fun submitPassword() {
        when {
            password.refused || confirmation.refused -> {
                errorMessage = com.valoser.futacha.shared.ui.maskedInputRefusal(APP_LOCK_PASSWORD_MAX_LENGTH)
            }
            !isValidAppLockPassword(password.text) -> {
                errorMessage = "${APP_LOCK_PASSWORD_MIN_LENGTH}文字以上で入力してください。"
            }
            password.text != confirmation.text -> {
                errorMessage = "確認用パスワードが一致しません。"
            }
            else -> {
                val typed = password.text
                password.clear()
                confirmation.clear()
                errorMessage = null
                // Not saved: the old password (or no lock) stays, and the person is told instead of being left to think
                // the new one is in place.
                lastingWork.launch { if (!onAppLockPasswordChanged(typed)) tellNotSaved(APP_LOCK_PASSWORD_NOT_SAVED_MESSAGE) }
            }
        }
    }

    ListItem(
        leadingContent = {
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        headlineContent = { Text("起動ロック") },
        supportingContent = {
            Text(
                text = com.valoser.futacha.shared.ui.appLockSettingDescription(isAppLockEnabled),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = {
            if (isAppLockEnabled) {
                TextButton(
                    onClick = {
                        password.clear()
                        confirmation.clear()
                        errorMessage = null
                        lastingWork.launch { if (!onAppLockCleared()) tellNotSaved(APP_LOCK_CLEAR_NOT_SAVED_MESSAGE) }
                    }
                ) {
                    Text("解除")
                }
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = passwordInputState.value,
        onValueChange = { nextValue ->
            passwordInputState.onValueChange(nextValue)
        },
        label = { Text(if (isAppLockEnabled) "新しいパスワード" else "パスワード") },
        singleLine = true,
        isError = password.refused,
        supportingText = password.refusal?.let { refusal -> { Text(refusal) } },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().testTag("global-lock-password")
    )
    OutlinedTextField(
        value = confirmationInputState.value,
        onValueChange = { nextValue ->
            confirmationInputState.onValueChange(nextValue)
        },
        label = { Text("確認") },
        singleLine = true,
        isError = confirmation.refused || errorMessage != null,
        supportingText = (confirmation.refusal ?: errorMessage)?.let { message -> { Text(message) } },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth().testTag("global-lock-confirmation")
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Button(
            onClick = { submitPassword() },
            enabled = password.text.isNotEmpty() || confirmation.text.isNotEmpty()
        ) {
            Text(actionLabel)
        }
    }
}

internal const val APP_LOCK_PASSWORD_NOT_SAVED_MESSAGE = "パスワードを保存できませんでした。もう一度お試しください。"
internal const val APP_LOCK_CLEAR_NOT_SAVED_MESSAGE = "起動ロックを解除できませんでした。もう一度お試しください。"
