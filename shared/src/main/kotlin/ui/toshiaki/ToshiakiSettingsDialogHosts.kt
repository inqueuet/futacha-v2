@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.image.clearFutachaImageCaches
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.util.StateRef
import coil3.ImageLoader
import com.valoser.futacha.shared.util.fieldEdit

@Composable
internal fun ToshiakiSettingsPtmtDialogHost(
    cookieRepository: CookieRepository?,
    launchSettingsSafelyFn: (androidx.compose.runtime.MutableState<Boolean>?, suspend () -> Unit) -> Unit,
    settingsDialogs: ToshiakiSettingsDialogState,
    settingsStorage: ToshiakiSettingsStorageState,
    path: String,
) {
    var ptmtCheck by settingsDialogs.ptmtCheckState
    var ptmtConfigured by settingsDialogs.ptmtConfiguredState
    var ptmtDialogOpen by settingsDialogs.ptmtDialogOpenState
    var ptmtMessage by settingsDialogs.ptmtMessageState
    var ptmtValue by settingsDialogs.ptmtValueState
    var transientNotice by settingsStorage.transientNoticeState
    fun launchSettingsSafely(running: androidx.compose.runtime.MutableState<Boolean>? = null, block: suspend () -> Unit): Unit = launchSettingsSafelyFn(running, block)
    if (ptmtDialogOpen) {
        val repository = cookieRepository
        FutachaAppLockAwareWindow { AlertDialog(
            modifier = Modifier.testTag("compat-ptmt-dialog"),
            onDismissRequest = { ptmtDialogOpen = false },
            title = { Text("ptmtクッキーの編集") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextField(
                        value = ptmtValue,
                        onValueChange = { ptmtValue = fieldEdit(ptmtValue, it, 2048) },
                        label = { Text("ptmtクッキー") },
                        singleLine = true,
                        modifier = Modifier
                            .testTag("compat-ptmt-value")
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = SecondaryTeal,
                            unfocusedIndicatorColor = Color.Gray
                        )
                    )
                    TextField(
                        value = ptmtCheck,
                        onValueChange = { ptmtCheck = fieldEdit(ptmtCheck, it, 32) },
                        label = { Text("後悔しませんね？") },
                        singleLine = true,
                        modifier = Modifier
                            .testTag("compat-ptmt-check")
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = SecondaryTeal,
                            unfocusedIndicatorColor = Color.Gray
                        )
                    )
                    Text(
                        "・ptmtはキャリア回線で書き込む際に必要なCookieです\n" +
                            "・リセットか空欄にすると削除します\n" +
                            "・誤操作防止の為、「後悔しません」と入力して下さい",
                        fontSize = 18.sp,
                        modifier = Modifier.padding(8.dp)
                    )
                    ptmtMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag("compat-ptmt-change"),
                    onClick = {
                        val error = validateCompatPtmtValue(ptmtValue, ptmtCheck)
                        if (error != null) {
                            ptmtMessage = error
                        } else {
                            launchSettingsSafely {
                                val existing = repository?.listCookies()?.firstOrNull {
                                    it.name == "ptmt" && it.domain.trimStart('.').endsWith("2chan.net")
                                }
                                val notice = toshiakiPtmtMutationNotice(existing?.value, ptmtValue)
                                if (notice == "変更はありません") {
                                    // No storage mutation is needed, but the reference still shows a toast.
                                } else if (ptmtValue.isBlank()) {
                                    if (existing != null) {
                                        repository.deleteCookie(existing.domain, existing.path, existing.name)
                                    }
                                    ptmtConfigured = false
                                } else {
                                    repository?.let {
                                        saveCompatPtmtCookie(it, ptmtValue, Clock.System.now().toEpochMilliseconds())
                                    }
                                    ptmtConfigured = true
                                }
                                transientNotice = notice
                                ptmtDialogOpen = false
                            }
                        }
                    }
                ) { Text("変更する") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        modifier = Modifier.testTag("compat-ptmt-reset"),
                        onClick = {
                            val checkError = validateCompatPtmtCheck(ptmtCheck)
                            if (checkError != null) {
                                ptmtMessage = checkError
                            } else {
                                launchSettingsSafely {
                                    val existing = repository?.listCookies()?.firstOrNull {
                                        it.name == "ptmt" && it.domain.trimStart('.').endsWith("2chan.net")
                                    }
                                    if (existing == null) {
                                        ptmtMessage = "既にありません"
                                    } else {
                                        repository.deleteCookie(existing.domain, existing.path, existing.name)
                                        ptmtConfigured = false
                                        ptmtDialogOpen = false
                                    }
                                }
                            }
                        }
                    ) { Text("リセット") }
                    TextButton(
                        modifier = Modifier.testTag("compat-ptmt-cancel"),
                        onClick = { ptmtDialogOpen = false }
                    ) { Text("キャンセル") }
                }
            }
        ) }
    }
}

@Composable
internal fun ToshiakiSettingsEditDialogHost(
    settingsDialogs: ToshiakiSettingsDialogState,
    settingsStorage: ToshiakiSettingsStorageState,
    imageLoader: ImageLoader,
    launchSettingsSafelyFn: (androidx.compose.runtime.MutableState<Boolean>?, suspend () -> Unit) -> Unit,
    saveShownSettingFn: (Set<String>, ToshiakiShownSetting, androidx.compose.runtime.MutableState<Boolean>?, ((Throwable) -> Unit)?, suspend () -> Unit) -> Unit,
    path: String,
    removableCacheAvailable: Boolean,
    savedValuesRef: StateRef<Map<String, String>>,
    store: ClassicStore,
    tell: (String, (String) -> Unit) -> Unit,
) {
    var backgroundAlwaysNotice by settingsDialogs.backgroundAlwaysNoticeState
    var cacheAvailableBytes by settingsStorage.cacheAvailableBytesState
    var editingEntry by settingsDialogs.editingEntryState
    var infoDialog by settingsDialogs.infoDialogState
    var savedValues by savedValuesRef
    var transientNotice by settingsStorage.transientNoticeState
    fun launchSettingsSafely(running: androidx.compose.runtime.MutableState<Boolean>? = null, block: suspend () -> Unit): Unit = launchSettingsSafelyFn(running, block)
    /** Saves a setting the person changed; [shown] says how the screen shows it (see the settings screen). */
    fun saveShownSetting(
        keys: Set<String>,
        shown: ToshiakiShownSetting,
        running: androidx.compose.runtime.MutableState<Boolean>? = null,
        tellFailure: ((Throwable) -> Unit)? = null,
        save: suspend () -> Unit,
    ): Unit = saveShownSettingFn(keys, shown, running, tellFailure, save)
    editingEntry?.let { entry ->
        // The dialog occupies the same Compose slot for every preference.
        // Key its scroll state by the actual preference so opening a short
        // option list after scrolling a long one cannot inherit an out-of-
        // range firstVisibleItemIndex and render an apparently empty dialog.
        val optionListState = remember(entry.preferenceKey) { LazyListState() }
        val cacheLocationEntry = path == "storage" && entry.preferenceKey in setOf(
            "dummyImageCacheLocation",
            "dummyCatalogImageCacheLocation"
        )
        val options = if (cacheLocationEntry) {
            toshiakiCacheLocationOptions(
                removableAvailable = removableCacheAvailable,
                includeInternal = entry.preferenceKey == "dummyCatalogImageCacheLocation"
            )
        } else {
            toshiakiPreferenceOptions(path, entry)
        }
        val selectedValue = toshiakiPreferenceDisplayValue(
            entry.preferenceKey,
            savedValues[entry.preferenceKey] ?: entry.summary
        )
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { editingEntry = null },
            title = { Text(toshiakiPreferenceDialogTitle(entry)) },
            text = {
                LazyColumn(
                    state = optionListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("compat-setting-options")
                        .heightIn(min = 48.dp, max = 520.dp)
                ) {
                    items(options, key = { it }) { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (cacheLocationEntry) 60.dp else 48.dp)
                                .combinedClickable(
                                    onClick = {
                                        if (option == "外部SDカード(利用不可)") {
                                            editingEntry = null
                                            infoDialog = "外部SDカードが見つかりません"
                                            return@combinedClickable
                                        }
                                        val storedValue = toshiakiPreferenceStoredValue(entry.preferenceKey, option)
                                        savedValues = savedValues + (entry.preferenceKey to storedValue)
                                        editingEntry = null
                                        if (
                                            path == "design" && entry.preferenceKey in setOf(
                                                "designTheme", "designTabSelectorLocation"
                                            )
                                        ) {
                                            transientNotice = "画面の再描画時に反映されます"
                                        }
                                        if (
                                            path == "background" && option == "常に確認する" &&
                                            entry.preferenceKey in setOf(
                                                "backgroundThreadExistCheck",
                                                "backgroundThreadUpdateCheck"
                                            )
                                        ) {
                                            backgroundAlwaysNotice = entry
                                        }
                                        saveShownSetting(
                                            setOf(classicPreferenceStorageKey(path, entry.preferenceKey)),
                                            ToshiakiShownSetting.SavedValue(entry.preferenceKey),
                                            running = ToshiakiSettingsWork.cacheLocationChange.takeIf { cacheLocationEntry },
                                            tellFailure = { failure -> tell("設定の保存に失敗しました: ${failure.message.orEmpty()}") { infoDialog = it } },
                                        ) {
                                                applyCompatCacheLocationChange(
                                                    preferenceKey = entry.preferenceKey,
                                                    storedValue = storedValue,
                                                    clearOrdinaryImageCache = {
                                                        withContext(AppDispatchers.io) {
                                                            imageLoader.memoryCache?.clear()
                                                            clearFutachaImageCaches(imageLoader, clearMemory = false)
                                                        }
                                                    },
                                                    savePreference = { value ->
                                                        store.savePreference(
                                                            classicPreferenceStorageKey(path, entry.preferenceKey),
                                                            value
                                                        )
                                                    }
                                                )
                                        }
                                    },
                                    onLongClick = {}
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = option == selectedValue, onClick = null)
                            Column(
                                modifier = Modifier.weight(1f).padding(start = 4.dp, end = 16.dp)
                            ) {
                                Text(option)
                                if (cacheLocationEntry) {
                                    Text(
                                        toshiakiCacheLocationNote(
                                            option,
                                            cacheAvailableBytes[toshiakiCacheLocation(option)]
                                        ),
                                        fontSize = 11.sp,
                                        color = LocalCompatibilityPalette.current.uiSecondaryText
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { editingEntry = null }) { Text("キャンセル") } }
        ) }
    }
}
