package com.valoser.futacha.shared.ui.privacy

import androidx.compose.foundation.layout.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import com.valoser.futacha.shared.state.orSettingNotSaved
import com.valoser.futacha.shared.ui.ValueSlider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_PRIVACY_BLUR_KEY
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPrivacyBlur
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPrivacyBlurRadiusDp
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPrivacyEnabled
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.ui.toshiaki.parseCompatPercent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

internal const val PRIVACY_FILTER_KEY = "compat.privacy.screenFilter"
internal const val PRIVACY_STRENGTH_KEY = "compat.privacy.screenStrength"
internal const val PRIVACY_TITLE_KEY = "compat.privacy.futachaTitle"
internal const val PRIVACY_COMPAT_TITLE_KEY = "compat.privacy.toshiakiTitle"
internal const val PRIVACY_SCOPE_KEY = "compat.privacy.scope"
internal const val PRIVACY_IMAGE_STRENGTH_KEY = "compat.privacy.imageStrength"

internal enum class PrivacyFilter(val label: String) { DIM("暗くする"), MESH("暗くする＋網目") }
internal enum class PrivacyScope(val label: String) { IMAGES("画像のみ"), SCREEN("画面全体") }
internal enum class PrivateTitle(val label: String) {
    NORMAL("通常"), SMALL("小さくする"), FAINT("薄くする"), SMALL_FAINT("小さく・薄くする"), HIDDEN("タイトルを隠す")
}

internal data class PrivacyOptions(
    val filter: PrivacyFilter = PrivacyFilter.DIM,
    val strength: Int = 50,
    val title: PrivateTitle = PrivateTitle.NORMAL,
    val scope: PrivacyScope = PrivacyScope.IMAGES,
    val compatTitle: PrivateTitle = PrivateTitle.NORMAL,
    val imageStrength: Int? = null
)

internal fun privacyOptions(preferences: Map<String, String>): PrivacyOptions = PrivacyOptions(
    filter = PrivacyFilter.entries.firstOrNull { it.name == preferences[PRIVACY_FILTER_KEY] } ?: PrivacyFilter.DIM,
    strength = (preferences[PRIVACY_STRENGTH_KEY]?.toIntOrNull() ?: 50).coerceIn(20, 80),
    title = PrivateTitle.entries.firstOrNull { it.name == preferences[PRIVACY_TITLE_KEY] } ?: PrivateTitle.NORMAL,
    scope = PrivacyScope.entries.firstOrNull { it.name == preferences[PRIVACY_SCOPE_KEY] }
        ?: if (PRIVACY_FILTER_KEY in preferences || PRIVACY_STRENGTH_KEY in preferences) PrivacyScope.SCREEN else PrivacyScope.IMAGES,
    compatTitle = PrivateTitle.entries.firstOrNull { it.name == preferences[PRIVACY_COMPAT_TITLE_KEY] } ?: PrivateTitle.NORMAL,
    imageStrength = preferences[PRIVACY_IMAGE_STRENGTH_KEY]?.toIntOrNull()?.coerceIn(0, 100)
)

internal class PrivacyModeState(
    val enabled: Boolean,
    val options: PrivacyOptions,
    val compatibilityMode: Boolean,
    val setEnabled: (Boolean) -> Unit,
    val save: (String, String) -> Unit,
    val error: String?,
    val settingsWindows: MutableIntState,
    val inheritedImageStrength: Int = if (compatibilityMode) 80 else 50,
    /** 「プライバシーのぼかし」 of a mode whose settings show it, as chosen; null (never chosen, or not shown there) adds none. */
    val mediaBlur: ToshiakiPrivacyBlur? = null
)

internal val LocalPrivacyMode = compositionLocalOf<PrivacyModeState?> { null }

/** Both platforms share drawing and settings; no display-angle protection is claimed. */
@Composable
internal fun PrivacyModeHost(
    store: ClassicStore,
    stateStore: AppStateStore?,
    compatibilityMode: Boolean,
    /** Whose NG the windows shared by the modes apply (「板をまとめて見る」). Every root says its own. */
    ngPolicy: com.valoser.futacha.shared.ui.board.mix.MixModePolicy,
    /** The mode's settings show 「プライバシーのぼかし」 for [privacyMediaFilter]. としあき(仮) reads it for its own pictures. */
    mediaBlurOffered: Boolean = false,
    content: @Composable () -> Unit
) {
    val preferences = store.preferences.collectAsStateWithLifecycle(emptyMap())
    // The dice colour is shared by all 4 modes, and every mode is drawn inside this host (No.30).
    androidx.compose.runtime.LaunchedEffect(preferences) {
        androidx.compose.runtime.snapshotFlow { preferences.value }
            .collect { com.valoser.futacha.shared.ui.board.applyDiceColorPreference(it) }
    }
    val modernEnabled by stateStore?.isPrivacyFilterEnabled?.collectAsStateWithLifecycle(initialValue = true)
        ?: remember { mutableStateOf(false) }
    val options by remember(preferences) { derivedStateOf { privacyOptions(preferences.value) } }
    val compatEnabled by remember(preferences) { derivedStateOf { preferences.value.toshiakiPrivacyEnabled() } }
    // Read through a derived state like the options: reading the preferences here recomposed this host on every
    // saved preference, which handed every LocalPrivacyMode reader (each image cell, the title bars) a new state (L66).
    val inheritedImageStrength by remember(preferences, compatibilityMode) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (compatibilityMode) ((1f - parseCompatPercent(preferences.value.classicPreferenceValue("thread", "commonPrivacyAlpha"))) * 100f).roundToInt() else 50
        }
    }
    val mediaBlur by remember(preferences, mediaBlurOffered) {
        derivedStateOf {
            if (!mediaBlurOffered) null
            else preferences.value.classicPreferenceValue("thread", TOSHIAKI_PRIVACY_BLUR_KEY, "プライバシーのぼかし")?.let(ToshiakiPrivacyBlur::of)
        }
    }
    val enabled = if (compatibilityMode) compatEnabled else modernEnabled
    // A setting the person chose is saved even when the screen it was chosen on goes.
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val errors = com.valoser.futacha.shared.ui.rememberScreenMessage()
    var error by errors.state
    val settingsWindows = remember { mutableIntStateOf(0) }
    fun persist(@com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> Unit) {
        lastingWork.launch {
            try { block(); errors.clear() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { errors.tell("プライバシー設定を保存できませんでした。もう一度お試しください。") }
        }
    }
    val setEnabled: (Boolean) -> Unit = remember(store, stateStore, compatibilityMode, lastingWork) {
        { next -> persist {
            if (compatibilityMode) store.savePreference(TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY, if (next) "ON" else "OFF")
            else stateStore?.setPrivacyFilterEnabled(next)?.orSettingNotSaved()
        } }
    }
    val save: (String, String) -> Unit = remember(store, lastingWork) { { key, value -> persist { store.savePreference(key, value) } } }
    // A new state only when something it holds changes, so a preference unrelated to privacy recomposes no reader (L66).
    val state = remember(enabled, options, compatibilityMode, error, inheritedImageStrength, mediaBlur, setEnabled, save, settingsWindows) {
        PrivacyModeState(enabled, options, compatibilityMode,
            setEnabled = setEnabled,
            save = save, error = error,
            settingsWindows = settingsWindows,
            inheritedImageStrength = inheritedImageStrength, mediaBlur = mediaBlur)
    }
    val aimogeBoards = remember(store) {
        flow { emitAll(store.boards.map { all -> com.valoser.futacha.shared.ui.aimoge.aimogeRegisteredBoards(all.map { it.canonicalUrl to it.name }) }) }
    }
    val aimogeMixNg = remember(store, stateStore, ngPolicy) { com.valoser.futacha.shared.ui.aimoge.AimogeMixNg(store, stateStore, ngPolicy) }
    CompositionLocalProvider(
        LocalPrivacyMode provides state,
        com.valoser.futacha.shared.ui.aimoge.LocalAimogeMixNg provides aimogeMixNg,
        // The store is not asked before the window over several あいもげ boards is open.
        com.valoser.futacha.shared.ui.aimoge.LocalAimogeRegisteredBoards provides aimogeBoards,
        // あいもげの支援バナー: one setting for every mode, off until the person turns it on.
        com.valoser.futacha.shared.ui.aimoge.LocalAimogeSupportBannerOn provides com.valoser.futacha.shared.ui.aimoge.rememberAimogeSupportBannerOn(preferences),
    ) {
        val draw = enabled && options.scope == PrivacyScope.SCREEN && settingsWindows.intValue == 0
        Box(Modifier.fillMaxSize().then(if (draw) Modifier.privacyFilter(options) else Modifier)) {
            content()
        }
        // The settings show their own failure; a switch pressed elsewhere (a thread's menu) looked like nothing pressed.
        error?.takeIf { settingsWindows.intValue == 0 }?.let { told ->
            com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow { AlertDialog(
                onDismissRequest = { error = null },
                text = { Text(told) },
                confirmButton = { TextButton(onClick = { error = null }) { Text("閉じる") } }
            ) }
        }
        // あいもげ writes ask at the tap (AM-B10), the same in all 4 modes.
        com.valoser.futacha.shared.ui.aimoge.AimogeWritePromptHost(store)
    }
}

@Composable
internal fun PrivacySettingsExemption() {
    val state = LocalPrivacyMode.current ?: return
    if (!state.compatibilityMode) return
    DisposableEffect(state.settingsWindows) {
        state.settingsWindows.intValue++
        onDispose { state.settingsWindows.intValue-- }
    }
}

@Composable
internal fun Modifier.privacyWindowFilter(): Modifier {
    val state = LocalPrivacyMode.current
    return if (state?.enabled == true && state.options.scope == PrivacyScope.SCREEN) privacyFilter(state.options) else this
}

/** Legacy media keeps its existing opacity until an image strength is explicitly selected. */
@Composable
internal fun privacyImageContentAlpha(legacyAlpha: Float): Float {
    val state = LocalPrivacyMode.current ?: return legacyAlpha
    if (!state.enabled || state.options.scope == PrivacyScope.SCREEN) return 1f
    return state.options.imageStrength?.let { 1f - it / 100f }
        ?: if (!state.compatibilityMode && legacyAlpha >= .999f) .5f else legacyAlpha
}

/** Apply only to the media surface, never its title, caption or controls. */
@Composable
internal fun Modifier.privacyMediaFilter(): Modifier {
    val state = LocalPrivacyMode.current ?: return this
    if (!state.enabled || state.options.scope != PrivacyScope.IMAGES) return this
    val strength = state.options.imageStrength ?: 50
    val blurDp = state.mediaBlur?.let { toshiakiPrivacyBlurRadiusDp(1f - strength / 100f, it) } ?: 0f
    return drawWithCache { onDrawWithContent {
        drawContent()
        drawRect(Color.Black.copy(alpha = strength / 100f))
    } }.then(if (blurDp > 0f) Modifier.blur(blurDp.dp) else Modifier)
}

internal fun Modifier.privacyFilter(options: PrivacyOptions): Modifier =
    testTag("privacy-screen-filter").semantics { stateDescription = "${options.filter.label} ${options.strength}%" }
        .drawWithCache {
            val mesh = Path()
            if (options.filter == PrivacyFilter.MESH) {
                val spacing = 5.dp.toPx()
                var x = -size.height
                while (x < size.width) {
                    mesh.moveTo(x, 0f); mesh.lineTo(x + size.height, size.height)
                    x += spacing
                }
            }
            val stroke = Stroke(width = 1.dp.toPx())
            onDrawWithContent {
                drawContent()
                drawRect(Color.Black.copy(alpha = options.strength.coerceIn(20, 80) / 100f))
                if (options.filter == PrivacyFilter.MESH) drawPath(mesh, Color.Black.copy(alpha = 0.45f), style = stroke)
            }
        }

internal fun privateTitleStyle(style: TextStyle, appearance: PrivateTitle): TextStyle =
    if (appearance == PrivateTitle.SMALL || appearance == PrivateTitle.SMALL_FAINT)
        style.copy(fontSize = style.fontSize * 0.7f) else style

internal fun privateTitleAlpha(appearance: PrivateTitle): Float =
    if (appearance == PrivateTitle.FAINT || appearance == PrivateTitle.SMALL_FAINT) 0.35f else 1f

@Composable
internal fun PrivacySettingsControls() {
    val state = LocalPrivacyMode.current ?: return
    var strength by remember(state.options.strength) { mutableFloatStateOf(state.options.strength.toFloat()) }
    var imageStrength by remember(state.options.imageStrength, state.inheritedImageStrength) { mutableFloatStateOf((state.options.imageStrength ?: state.inheritedImageStrength).toFloat()) }
    val title = if (state.compatibilityMode) state.options.compatTitle else state.options.title
    val titleKey = if (state.compatibilityMode) PRIVACY_COMPAT_TITLE_KEY else PRIVACY_TITLE_KEY
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(state.enabled, role = Role.Switch, onValueChange = state.setEnabled)
            .testTag("privacy-mode-toggle"), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("プライバシーモード", modifier = Modifier.weight(1f))
            Switch(state.enabled, onCheckedChange = null)
        }
        Text("画像のみ、または文字を含む画面全体を暗くします。設定画面は通常の明るさで操作できます。", style = MaterialTheme.typography.bodyMedium)
        Text("周囲から読みにくくする表示です。画面の視野角を変える機能ではありません。", style = MaterialTheme.typography.bodyMedium)
        PrivacyScope.entries.forEach { scope ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(state.options.scope == scope, role = Role.RadioButton,
                onClick = { state.save(PRIVACY_SCOPE_KEY, scope.name) }).testTag("privacy-scope-${scope.name}"), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(state.options.scope == scope, onClick = null)
                Text(scope.label, Modifier.padding(start = 8.dp))
            }
        }
        if (state.options.scope == PrivacyScope.IMAGES) {
            Text("画像の暗さ ${imageStrength.roundToInt()}%")
            ValueSlider(imageStrength, { imageStrength = it }, valueRange = 0f..100f, steps = 9,
                onValueChangeFinished = { state.save(PRIVACY_IMAGE_STRENGTH_KEY, imageStrength.roundToInt().toString()) },
                modifier = Modifier.testTag("privacy-image-strength"))
            Text("文字と操作ボタンの明るさは変えません。未調整の場合は既存の画像透明度を使います。")
        } else {
        PrivacyFilter.entries.forEach { filter ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(state.options.filter == filter, role = Role.RadioButton,
                onClick = { state.save(PRIVACY_FILTER_KEY, filter.name) }).testTag("privacy-filter-${filter.name}").padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(state.options.filter == filter, onClick = null)
                Text(filter.label, Modifier.padding(start = 8.dp))
            }
        }
        Text("フィルターの強さ ${strength.roundToInt()}%")
        ValueSlider(strength, { strength = it }, valueRange = 20f..80f, steps = 5,
            onValueChangeFinished = { state.save(PRIVACY_STRENGTH_KEY, strength.roundToInt().toString()) },
            modifier = Modifier.testTag("privacy-filter-strength"))
        Text("強くすると自分からも読みにくくなります。カタログ・スレッドの「プライバシー」からも切り替えられます。", style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider()
        Text(if (state.compatibilityMode) "としあき(仮)のスレッドタイトル" else "ふたちゃのスレッドタイトル", style = MaterialTheme.typography.titleMedium)
        Text("このモードの上部タイトルに適用します。プライバシーモードがOFFでも有効です。", style = MaterialTheme.typography.bodyMedium)
        PrivateTitle.entries.forEach { choice ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(title == choice, role = Role.RadioButton,
                onClick = { state.save(titleKey, choice.name) }).testTag("privacy-title-${choice.name}").padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(title == choice, onClick = null)
                Text(choice.label, Modifier.padding(start = 8.dp))
            }
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
