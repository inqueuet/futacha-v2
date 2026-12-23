package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.state.APP_LOCK_PASSWORD_MAX_LENGTH
import com.valoser.futacha.shared.state.APP_LOCK_PASSWORD_MIN_LENGTH
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.isValidAppLockPassword
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.AppIconVariantPreview
import com.valoser.futacha.shared.ui.board.settings.resolveAppIconSectionDescription
import com.valoser.futacha.shared.ui.board.settings.resolveAppIconVariantDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/*
 * 起動ロック and アプリアイコン in としあき(仮)'s settings (feature-parity batch 3), under "ふたちゃ拡張". Both are the
 * AppState settings the other two modes already offer, so a change made here applies to all of them; the lock is the
 * lock of the whole app and the icon is the one launcher icon. Rules and wording follow ふたちゃ's settings and the
 * ふたばー風 dialog; only the colours are this mode's own (the dialogs read this mode's MaterialTheme). Both rows exist
 * only where an AppStateStore is available, and the schema of the compatibility store is not touched.
 */

internal enum class ToshiakiAppStateSetting(val preferenceKey: String, val title: String) {
    AppLock("appLock", "起動ロック"),
    AppIcon("appIcon", "アプリアイコン");

    companion object {
        fun fromPreferenceKey(key: String): ToshiakiAppStateSetting? = entries.firstOrNull { it.preferenceKey == key }
    }
}

/** The root schema with the two AppState rows after "プライバシー表示" in "ふたちゃ拡張" when [includeAppStateEntries]. */
internal fun toshiakiRootSettingsGroups(
    appVersion: String,
    includeAppStateEntries: Boolean
): List<Pair<String, List<ToshiakiSettingEntry>>> {
    val groups = toshiakiRootSettingsGroups(appVersion)
    if (!includeAppStateEntries) return groups
    return groups.map { (group, entries) ->
        if (group != "ふたちゃ拡張" || entries.any { it.preferenceKey == ToshiakiAppStateSetting.AppLock.preferenceKey }) {
            group to entries
        } else {
            val at = entries.indexOfFirst { it.route == "privacy" }.let { if (it < 0) entries.size else it + 1 }
            group to (entries.take(at) + toshiakiAppStateEntries() + entries.drop(at))
        }
    }
}

internal fun toshiakiAppStateEntries(): List<ToshiakiSettingEntry> = listOf(
    ToshiakiSettingEntry(
        ToshiakiAppStateSetting.AppLock.title, "パスワードで起動時にロック",
        preferenceKey = ToshiakiAppStateSetting.AppLock.preferenceKey
    ),
    ToshiakiSettingEntry(
        ToshiakiAppStateSetting.AppIcon.title, "デフォルト・クラシック",
        preferenceKey = ToshiakiAppStateSetting.AppIcon.preferenceKey
    )
)

/** The icons offered. "ミッドナイト" is not: the store turns it back into the default when saved (as in the other modes). */
internal val TOSHIAKI_OFFERED_APP_ICONS = listOf(AppIconVariant.Current, AppIconVariant.Classic)

internal fun toshiakiAppLockSummary(enabled: Boolean): String =
    if (enabled) "有効・起動時にパスワードを要求" else "無効・パスワードを設定すると起動時にロック"

/** Why a lock password typed here is refused, or null when it is fine to set. Same rule and wording as ふたちゃ and ふたばー風. */
internal fun toshiakiAppLockPasswordError(password: String, confirmation: String): String? = when {
    !isValidAppLockPassword(password) -> "${APP_LOCK_PASSWORD_MIN_LENGTH}文字以上で入力してください。"
    password != confirmation -> "確認用パスワードが一致しません。"
    else -> null
}

/** [limit] chars of the text; a cut between the two halves of a surrogate pair stops one character earlier. */

internal class ToshiakiAppStateSettingsState(val lockEnabled: Boolean, val icon: AppIconVariant) {
    fun summary(setting: ToshiakiAppStateSetting): String = when (setting) {
        ToshiakiAppStateSetting.AppLock -> toshiakiAppLockSummary(lockEnabled)
        ToshiakiAppStateSetting.AppIcon -> icon.label
    }
}

@Composable
internal fun rememberCompatAppStateSettings(stateStore: AppStateStore?): ToshiakiAppStateSettingsState {
    // Each flow is made once per store: one made at each composition was collected again at each composition.
    val hash by remember(stateStore) { stateStore?.appLockPasswordHash ?: flowOf<String?>(null) }.collectAsStateWithLifecycle(null)
    val icon by remember(stateStore) { stateStore?.appIconVariant ?: flowOf(AppIconVariant.Current) }.collectAsStateWithLifecycle(AppIconVariant.Current)
    return remember(hash, icon) { ToshiakiAppStateSettingsState(!hash.isNullOrBlank(), icon) }
}

@Composable
internal fun ToshiakiAppStateSettingDialogs(
    stateStore: AppStateStore?,
    open: ToshiakiAppStateSetting?,
    state: ToshiakiAppStateSettingsState,
    onDismiss: () -> Unit
) {
    if (stateStore == null || open == null) return
    when (open) {
        ToshiakiAppStateSetting.AppLock -> ToshiakiAppLockDialog(stateStore, state.lockEnabled, onDismiss)
        ToshiakiAppStateSetting.AppIcon -> ToshiakiAppIconDialog(stateStore, state.icon, onDismiss)
    }
}

/** Sets, changes or removes the start-up lock password. The password stays in memory only (not saved with the screen state). */
@Composable
private fun ToshiakiAppLockDialog(stateStore: AppStateStore, enabled: Boolean, onDismiss: () -> Unit) {
    // A refused paste is told under its field, and nothing is set until it is entered again (MaskedInput).
    val password = remember { com.valoser.futacha.shared.ui.MaskedInput(APP_LOCK_PASSWORD_MAX_LENGTH) }
    val confirmation = remember { com.valoser.futacha.shared.ui.MaskedInput(APP_LOCK_PASSWORD_MAX_LENGTH) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun save(block: suspend () -> Unit) {
        scope.launch {
            try { block(); onDismiss() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "設定を保存できませんでした。" }
        }
    }
    FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(ToshiakiAppStateSetting.AppLock.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        com.valoser.futacha.shared.ui.appLockSettingDescription(enabled),
                        color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp
                    )
                    OutlinedTextField(
                        value = password.shown,
                        onValueChange = { password.edit(it); error = null },
                        label = { Text(if (enabled) "新しいパスワード" else "パスワード") },
                        singleLine = true,
                        isError = password.refused,
                        supportingText = password.refusal?.let { refusal -> { Text(refusal) } },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions.Default.copy(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("compat-lock-password")
                    )
                    OutlinedTextField(
                        value = confirmation.shown,
                        onValueChange = { confirmation.edit(it); error = null },
                        label = { Text("確認") },
                        singleLine = true,
                        isError = confirmation.refused || error != null,
                        supportingText = (confirmation.refusal ?: error)?.let { message -> { Text(message) } },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions.Default.copy(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("compat-lock-confirmation")
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val problem = if (password.refused || confirmation.refused) {
                            com.valoser.futacha.shared.ui.maskedInputRefusal(APP_LOCK_PASSWORD_MAX_LENGTH)
                        } else {
                            toshiakiAppLockPasswordError(password.text, confirmation.text)
                        }
                        val chosen = password.text
                        if (problem != null) error = problem else save { check(stateStore.setAppLockPassword(chosen)) { "the password was not saved" } }
                    },
                    modifier = Modifier.testTag("compat-lock-save")
                ) { Text(if (enabled) "変更" else "有効にする") }
            },
            dismissButton = {
                Column {
                    if (enabled) TextButton(
                        onClick = { save { check(stateStore.clearAppLockPassword()) { "the lock was not cleared" } } },
                        modifier = Modifier.testTag("compat-lock-clear")
                    ) { Text("解除") }
                    TextButton(onClick = onDismiss) { Text("キャンセル") }
                }
            }
    ) }
}

/**
 * The icon choice. Selecting one saves it at once through [AppStateStore.setAppIconVariant], the one path every mode
 * uses; the launcher alias is applied from that setting by the host (held until the app is backgrounded on Android 37,
 * which closes the visible task on an alias change), and the mode switch keeps the choice.
 */
@Composable
private fun ToshiakiAppIconDialog(stateStore: AppStateStore, selected: AppIconVariant, onDismiss: () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(ToshiakiAppStateSetting.AppIcon.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(resolveAppIconSectionDescription(), color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
                    TOSHIAKI_OFFERED_APP_ICONS.forEach { variant ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(selected = selected == variant, role = Role.RadioButton) {
                                    scope.launch {
                                        error = if (stateStore.setAppIconVariant(variant)) null else "設定を保存できませんでした。"
                                    }
                                }
                                .testTag("compat-app-icon-${variant.name}"),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AppIconVariantPreview(variant, Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)))
                            Column(Modifier.weight(1f)) {
                                Text(variant.label, color = MaterialTheme.colorScheme.onSurface)
                                Text(
                                    resolveAppIconVariantDescription(variant),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp
                                )
                            }
                            RadioButton(selected = selected == variant, onClick = null)
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }
    ) }
}
