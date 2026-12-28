package com.valoser.futacha.shared.ui.aimoge

import com.valoser.futacha.shared.util.launchAlwaysCleaning
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.site.aimogeBoardOnlyShapeOf
import com.valoser.futacha.shared.network.aimoge.AIMOGE_UNSUPPORTED_MESSAGE
import com.valoser.futacha.shared.network.aimoge.AIMOGE_SAVE_FAILED_MESSAGE
import com.valoser.futacha.shared.network.aimoge.AIMOGE_UNREADABLE_MESSAGE
import com.valoser.futacha.shared.network.aimoge.AimogeAuth
import com.valoser.futacha.shared.network.aimoge.AimogeAuthRegistry
import com.valoser.futacha.shared.network.aimoge.AimogeBeginResult
import com.valoser.futacha.shared.network.aimoge.AimogeReturnResult
import com.valoser.futacha.shared.network.aimoge.AimogeRevokeResult
import com.valoser.futacha.shared.network.aimoge.aimogeExpiryText
import com.valoser.futacha.shared.network.aimoge.newAimogeDeleteKey
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.util.fieldEdit

/** The entry row's label in the 4 modes' settings. */
const val AIMOGE_SETTINGS_TITLE = "あいもげ"

/** J7: the explanation agreed to before the first write, そうだね or del (one place; AM-B9/B10 point here). */
const val AIMOGE_DELETE_KEY_CONSENT_TEXT =
    "あいもげでは、書き込みに使った削除キーがあいもげのアカウントに結び付きます（取り消せません）。" +
        "キーを変えると別のアカウントになります。" +
        "このキーは端末を替えると引き継がれません（バックアップにも入りません）。アプリを入れ直した時も消えます。" +
        "前のキーで書いたレスを消すには、キーを控えておいてください。"

const val AIMOGE_DELETE_KEY_MAX = 64

/** The slug of the first registered あいもげ board (sent as `X-Board-Key`), or null. */
fun aimogeApprovalSlugOf(boardUrls: List<String>): String? = boardUrls.firstNotNullOfOrNull { url ->
    aimogeBoardOnlyShapeOf(url)?.removeSuffix("/")?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
}

/** Whether the 4 modes show the 「あいもげ」 settings row. */
fun aimogeSettingsVisible(): Boolean = AimogeAvailability.sitesEnabled && AimogeAuthRegistry.auth != null

/**
 * The 「あいもげ」 settings page (AM-B8): approval state and expiry, approve again, revoke, the あいもげ delete key
 * (shown and copied only on a tap) and the J7 consent. Nothing is sent after approving.
 */
@Composable
fun AimogeSettingsDialog(store: ClassicStore, onDismiss: () -> Unit) {
    val auth = AimogeAuthRegistry.auth ?: return
    // The shared store holds the 4 modes' boards (D-B1), so every mode approves with the same board list.
    val boards by store.boards.collectAsStateWithLifecycle(emptyList())
    val slug = aimogeApprovalSlugOf(boards.flatMap { listOf(it.canonicalUrl, it.originalUrl) })
    val preferences by store.preferences.collectAsStateWithLifecycle(emptyMap())
    AimogeSettingsContent(auth, slug, onDismiss, supportBanner = AimogeBannerSetting(aimogeSupportBannerOn(preferences)) { on ->
        store.savePreference(AIMOGE_SUPPORT_BANNER_STORAGE_KEY, if (on) "ON" else "OFF")
    })
}

/** 「支援バナーを表示する」: off until the person turns it on. [save] throws when it could not be kept. */
internal class AimogeBannerSetting(val on: Boolean, @com.valoser.futacha.shared.util.OutlivesTheScreen val save: suspend (Boolean) -> Unit)

@Composable
internal fun AimogeSettingsContent(
    auth: AimogeAuth,
    slug: String?,
    onDismiss: () -> Unit,
    opener: AimogeApprovalOpener = rememberAimogeApprovalOpener(),
    supportBanner: AimogeBannerSetting? = null
) {
    val status by auth.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    var beginning by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val messages = com.valoser.futacha.shared.ui.rememberScreenMessage()
    var message by messages.state
    var keyShown by remember { mutableStateOf(false) }
    var editingKey by remember { mutableStateOf<String?>(null) }
    var shownKey by remember { mutableStateOf<String?>(null) }
    // A key that could not be read is told, never taken for "none" (a new one was offered in its place).
    suspend fun withStoredKey(use: (String?) -> Unit) = when (val stored = auth.deleteKey()) {
        is com.valoser.futacha.shared.network.aimoge.AimogeStoredDeleteKey.Held -> use(stored.key)
        com.valoser.futacha.shared.network.aimoge.AimogeStoredDeleteKey.None -> use(null)
        com.valoser.futacha.shared.network.aimoge.AimogeStoredDeleteKey.NotRead ->
            message = com.valoser.futacha.shared.network.aimoge.AIMOGE_DELETE_KEY_NOT_READ_MESSAGE
    }
    var saveFailed by remember { mutableStateOf(false) }
    var confirmRevoke by remember { mutableStateOf(false) }
    LaunchedEffect(auth) { auth.refresh() }

    FutachaAppLockAwareWindow {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(AIMOGE_SETTINGS_TITLE) },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("aimoge-settings-close")) { Text("閉じる") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!status.supported) {
                    Text(AIMOGE_UNSUPPORTED_MESSAGE)
                    return@Column
                }
                Text("承認", style = MaterialTheme.typography.titleSmall)
                val expiry = status.expiresAtMillis
                Text(
                    when {
                        status.unreadable -> AIMOGE_UNREADABLE_MESSAGE
                        !status.approved -> "承認していません"
                        status.expiresSoon && expiry != null -> "承認済み（${aimogeExpiryText(expiry)}まで）もうすぐ切れます"
                        expiry != null -> "承認済み（${aimogeExpiryText(expiry)}まで）"
                        else -> "承認済み"
                    },
                    modifier = Modifier.testTag("aimoge-settings-status")
                )
                if (status.unreadable) {
                    var confirmReset by remember { mutableStateOf(false) }
                    Text(
                        "ロックを解いても読めない時は、初期化して承認し直せます。承認と削除キーは消えます。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(
                        modifier = Modifier.testTag("aimoge-settings-reset"),
                        onClick = {
                            if (!confirmReset) confirmReset = true
                            else lastingWork.asScope.launchAlwaysCleaning(cleanUp = { confirmReset = false }) { saveFailed = !auth.resetUnreadable() }
                        }
                    ) { Text(if (confirmReset) "消して初期化する" else "初期化する") }
                }
                if (saveFailed) Text(AIMOGE_SAVE_FAILED_MESSAGE, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("aimoge-settings-save-failed"))
                Text("書き込むにはブラウザであいもげの承認が要ります。承認した後に、何かを自動で送ることはありません。", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        enabled = slug != null && !beginning,
                        modifier = Modifier.testTag("aimoge-settings-approve"),
                        onClick = {
                            val boardSlug = slug ?: return@TextButton
                            // Audit 46: a second tap while the first approval starts would replace its pending state.
                            if (beginning) return@TextButton
                            beginning = true
                            lastingWork.asScope.launchAlwaysCleaning(cleanUp = { beginning = false }) {
                                when (val begin = auth.begin(boardSlug)) {
                                    is AimogeBeginResult.Failed -> messages.tell(begin.message)
                                    is AimogeBeginResult.Open -> {
                                        val opened = opener.open(begin.authorizationUrl) { returned ->
                                            lastingWork.launch {
                                                if (returned == null) {
                                                    if (!auth.cancelPending()) messages.tell(com.valoser.futacha.shared.network.aimoge.AIMOGE_SAVE_FAILED_MESSAGE)
                                                } else when (val r = auth.handleReturn(returned)) {
                                                    AimogeReturnResult.Approved -> messages.tell("あいもげの承認が済みました")
                                                    is AimogeReturnResult.Failed -> messages.tell(r.message)
                                                    AimogeReturnResult.Ignored -> Unit
                                                }
                                            }
                                        }
                                        if (!opened) {
                                            auth.cancelPending()
                                            messages.tell("ブラウザを開けませんでした")
                                        }
                                    }
                                }
                            }
                        }
                    ) { Text(if (status.approved) "承認し直す" else "承認する") }
                    TextButton(
                        enabled = status.approved,
                        modifier = Modifier.testTag("aimoge-settings-revoke"),
                        onClick = { confirmRevoke = true }
                    ) { Text("承認を取り消す") }
                }
                if (slug == null) Text("板を追加する画面のURL欄からあいもげの板を足すと承認できます。", style = MaterialTheme.typography.bodySmall)
                message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("aimoge-settings-message")) }

                HorizontalDivider()
                Text("削除キー（あいもげ）", style = MaterialTheme.typography.titleSmall)
                Text("あいもげの板のキーです。ふたばの板のキーとは別です。", style = MaterialTheme.typography.bodySmall)
                val editing = editingKey
                if (editing != null) {
                    OutlinedTextField(
                        value = editing,
                        onValueChange = { editingKey = fieldEdit(editing, it, AIMOGE_DELETE_KEY_MAX) },
                        singleLine = true,
                        label = { Text("削除キー（64字まで）") },
                        modifier = Modifier.fillMaxWidth().testTag("aimoge-settings-key-field")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { editingKey = newAimogeDeleteKey() }) { Text("新しいキーを作る") }
                        TextButton(
                            modifier = Modifier.testTag("aimoge-settings-key-save"),
                            onClick = {
                                val value = editing.trim()
                                lastingWork.launch {
                                    if (!auth.setDeleteKey(value.ifEmpty { null })) {
                                        saveFailed = true
                                        return@launch
                                    }
                                    saveFailed = false
                                    editingKey = null
                                    keyShown = false
                                    shownKey = null
                                }
                            }
                        ) { Text("保存") }
                        TextButton(onClick = { editingKey = null }) { Text("やめる") }
                    }
                    Text("キーを変えると、次の書き込みの前にもう一度説明への同意が要ります。", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(
                        when {
                            !status.hasDeleteKey -> "まだありません"
                            keyShown -> shownKey.orEmpty()
                            else -> "••••••••"
                        },
                        modifier = Modifier.testTag("aimoge-settings-key")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (status.hasDeleteKey) {
                            TextButton(onClick = {
                                if (keyShown) { keyShown = false; shownKey = null }
                                else scope.launch {
                                    withStoredKey { shownKey = it; keyShown = it != null }
                                }
                            }) { Text(if (keyShown) "隠す" else "表示") }
                            TextButton(onClick = {
                                scope.launch { withStoredKey { key -> if (key != null && !copySensitiveText(context, key)) message = AIMOGE_KEY_NOT_COPIED_MESSAGE } }
                            }) { Text("コピー") }
                        }
                        TextButton(
                            modifier = Modifier.testTag("aimoge-settings-key-edit"),
                            onClick = { scope.launch { withStoredKey { editingKey = it ?: newAimogeDeleteKey() } } }
                        ) { Text(if (status.hasDeleteKey) "変える" else "作る") }
                    }
                }

                HorizontalDivider()
                Text("削除キーの結び付き", style = MaterialTheme.typography.titleSmall)
                Text(AIMOGE_DELETE_KEY_CONSENT_TEXT, style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = status.deleteKeyConsented,
                        enabled = status.hasDeleteKey,
                        onCheckedChange = { agreed -> lastingWork.launch { saveFailed = !auth.setDeleteKeyConsent(agreed) } },
                        modifier = Modifier.testTag("aimoge-settings-consent")
                    )
                    Text("説明を読み、同意します")
                }
                if (supportBanner != null) AimogeBannerSwitch(supportBanner, tell = { messages.tell(it) })
            }
        }
    )
    }

    if (confirmRevoke) {
        FutachaAppLockAwareWindow {
        AlertDialog(
            onDismissRequest = { confirmRevoke = false },
            title = { Text("承認を取り消す") },
            text = { Text("この端末の資格を消し、あいもげにも取り消しを送ります。") },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("aimoge-settings-revoke-confirm"), onClick = {
                    confirmRevoke = false
                    lastingWork.launch {
                        messages.tell(when (val r = auth.revoke()) {
                            AimogeRevokeResult.Revoked -> "承認を取り消しました"
                            is AimogeRevokeResult.ServerUnconfirmed -> r.message
                        })
                    }
                }) { Text("取り消す") }
            },
            dismissButton = { TextButton(onClick = { confirmRevoke = false }) { Text("やめる") } }
        )
        }
    }
}

@Composable
private fun AimogeBannerSwitch(setting: AimogeBannerSetting, tell: (String) -> Unit) {
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val change: (Boolean) -> Unit = { on ->
        lastingWork.launch {
            com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { setting.save(on) }.onFailure { tell("設定を保存できませんでした") }
        }
    }
    HorizontalDivider()
    Row(
        Modifier.fillMaxWidth().toggleable(value = setting.on, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = change).testTag("aimoge-settings-banner"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("支援バナー（広告）を表示する", Modifier.weight(1f))
        androidx.compose.material3.Switch(checked = setting.on, onCheckedChange = null)
    }
    Text(
        "あいもげの板とスレの上に、あいもげの支援バナーを1つ出します。はじめは無効です。有効にすると、画面を開くたびにあいもげの広告のサーバーから読み込みます。",
        style = MaterialTheme.typography.bodySmall
    )
}

internal const val AIMOGE_KEY_NOT_COPIED_MESSAGE = "削除キーをコピーできませんでした。「表示」で確かめてください"

/**
 * Copies a secret with the sensitive flag, so Android 13+ does not show it in the copy preview. False when the system
 * refused it (P12-29.3, as NAV-10 for PlainTextClipboard: a managed-profile SecurityException, a too-large
 * transaction) instead of ending the app. Nothing is logged: auth sources never log (AimogeAuthSourceContractTest). [setClip]: tests only.
 */
@com.valoser.futacha.shared.util.OutcomeOfARequest
internal fun copySensitiveText(
    context: android.content.Context,
    text: String,
    setClip: ((android.content.ClipData) -> Unit)? = null
): Boolean {
    val clip = android.content.ClipData.newPlainText("", text)
    clip.description.extras = android.os.PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    return try {
        val set = setClip ?: (context.getSystemService(android.content.ClipboardManager::class.java) ?: return false)::setPrimaryClip
        set(clip)
        true
    } catch (failure: Exception) {
        false
    }
}
