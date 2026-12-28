package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.cutText
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.site.boardSiteOf
import com.valoser.futacha.shared.state.AppStateStore
import androidx.compose.runtime.setValue
import com.valoser.futacha.shared.model.SaveLocation
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.classic.classicPreferenceValue

internal const val TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY = "compat.common.commonPrivacy"

internal const val TOSHIAKI_CATALOG_VIEW_MODE_STORAGE_KEY = "compat.catalog.catalogViewMode"

internal const val THREAD_RELOAD_ON_OPEN_KEY = "catalogThreadOpenWithReload"

internal fun Map<String, String>.threadReloadOnOpenEnabled(): Boolean =
    classicPreferenceValue("catalog", THREAD_RELOAD_ON_OPEN_KEY) != "OFF"

private const val LEGACY_CATALOG_PRIVACY_STORAGE_KEY = "compat.catalog.プライバシー"

private const val LEGACY_THREAD_PRIVACY_STORAGE_KEY = "compat.thread.プライバシー"

private const val LEGACY_LAST_DELETE_KEY_STORAGE_KEY = "compat.lastDeleteKey"

internal const val TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH = 8

internal const val TOSHIAKI_POST_DELETE_KEY_STORAGE_KEY = "compat.common.commonPostDeleteKey"

/**
 * Matches the reference app's commonPostDeleteKey preference and accepts the temporary key used by the
 * first compatibility implementation so existing users do not lose their saved key.
 */
internal fun Map<String, String>.toshiakiStoredPostDeleteKey(): String {
    return sequenceOf(
        this[TOSHIAKI_POST_DELETE_KEY_STORAGE_KEY],
        this[LEGACY_LAST_DELETE_KEY_STORAGE_KEY]
    ).mapNotNull { value ->
        value?.trim()?.takeIf { it.isNotBlank() }
    }.firstOrNull()?.cutText(TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH).orEmpty()
}

/**
 * commonPrivacy is one shared preference in reference app. Early compatibility builds
 * accidentally created separate Catalog and Thread keys; keep those as read-only migration
 * fallbacks while every new write uses the stable shared key.
 */
internal fun Map<String, String>.toshiakiPrivacyEnabled(): Boolean =
    sequenceOf(
        this[TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY],
        this[LEGACY_CATALOG_PRIVACY_STORAGE_KEY],
        this[LEGACY_THREAD_PRIVACY_STORAGE_KEY]
    ).firstOrNull { it == "ON" || it == "OFF" } == "ON"

internal fun Map<String, String>.toshiakiCatalogLayout(
    fallback: com.valoser.futacha.shared.classic.ClassicCatalogLayout
): com.valoser.futacha.shared.classic.ClassicCatalogLayout =
    when (this[TOSHIAKI_CATALOG_VIEW_MODE_STORAGE_KEY]) {
        "0" -> com.valoser.futacha.shared.classic.ClassicCatalogLayout.GRID
        "1" -> com.valoser.futacha.shared.classic.ClassicCatalogLayout.LIST
        else -> fallback
    }

internal fun toshiakiCatalogLayoutStorageValue(
    layout: com.valoser.futacha.shared.classic.ClassicCatalogLayout
): String = if (layout == com.valoser.futacha.shared.classic.ClassicCatalogLayout.GRID) "0" else "1"

@Composable
internal fun rememberCompatPostDeleteKey(
    preferences: Map<String, String>,
    stateStore: AppStateStore?,
    boardUrl: String
): String {
    val shared = if (boardSiteOf(boardUrl) != BoardSite.AIMOGE) {
        stateStore?.observedLastUsedDeleteKey?.collectAsStateWithLifecycle(initialValue = "")?.value
    } else null
    return shared?.takeIf { it.isNotBlank() } ?: preferences.toshiakiStoredPostDeleteKey()
}

@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun ClassicStore.saveCompatPostDeleteKey(
    stateStore: AppStateStore?,
    boardUrl: String,
    value: String
) {
    if (boardSiteOf(boardUrl) == BoardSite.AIMOGE) return
    // A key longer than the reference app's eight is not remembered (never cut): the remembered key stays.
    val key = toshiakiStorableDeleteKey(value) ?: return
    // Only the remembering failed: the post or the deletion goes on with the key typed. Neither copy's failure is thrown
    // (this mode's own one was, and a deletion was then not sent at all), and one failing does not stop the other.
    val _ = runSuspendCatchingPreservingCancellation { stateStore?.setLastUsedDeleteKey(key) }
        .onFailure { failure -> Logger.e("CompatPost", "The delete key was not remembered for the other modes", failure) }
    val _ = runSuspendCatchingPreservingCancellation { savePreference(TOSHIAKI_POST_DELETE_KEY_STORAGE_KEY, key) }
        .onFailure { failure -> Logger.e("CompatPost", "The delete key was not remembered", failure) }
}

/** The post's delete key to remember, or null when it is longer than the reference app's eight: a key is never cut. */
internal fun toshiakiStorableDeleteKey(value: String): String? =
    value.trim().takeIf { it.length <= TOSHIAKI_POST_DELETE_KEY_MAX_LENGTH }

internal fun parseCompatPercent(value: String?, defaultPercent: Int = 20): Float =
    (value?.filter(Char::isDigit)?.toIntOrNull() ?: defaultPercent)
        .coerceIn(0, 100) / 100f

/**
 * The legacy setting stores the visible image alpha percentage.  The reference app's
 * Catalog/Thread ImageViews use the value directly and its Viewer draws a
 * black overlay with the inverse value. Keep this conversion in one place so
 * all Compose surfaces match that behavior.
 */
internal fun toshiakiPrivacyContentAlpha(transparency: Float): Float =
    transparency.coerceIn(0f, 1f)

internal fun toshiakiPrivacyRenderAlpha(enabled: Boolean, transparency: Float): Float =
    if (enabled) toshiakiPrivacyContentAlpha(transparency) else 1f

internal fun toshiakiPrivacyOverlayAlpha(enabled: Boolean, transparency: Float): Float =
    (1f - toshiakiPrivacyRenderAlpha(enabled, transparency)).coerceIn(0f, 1f)

/**
 * Privacy mode affects media only.  The reference UI does not dim the text or
 * the whole window; it makes attached images harder to identify. Keep the
 * reference alpha and add a small, density-independent blur so the behavior
 * is useful even when a nearly transparent image is still legible.
 */
@androidx.compose.runtime.Composable
internal fun Modifier.toshiakiPrivacyImageEffect(contentAlpha: Float): Modifier {
    val alpha = com.valoser.futacha.shared.ui.privacy.privacyImageContentAlpha(contentAlpha).coerceIn(0f, 1f)
    // 「入れる」 is for the time the privacy mode is on (the setting's own words), not for every picture.
    val privacyOff = com.valoser.futacha.shared.ui.privacy.LocalPrivacyMode.current?.enabled == false
    val radius = if (privacyOff) 0f else toshiakiPrivacyBlurRadiusDp(alpha, ToshiakiPrivacyBlurState.mode)
    if (alpha >= 0.999f && radius == 0f) return this
    val blurred = if (radius > 0f) blur(radius.dp) else this
    return if (alpha >= 0.999f) blurred else blurred.graphicsLayer { this.alpha = alpha }
}

/** 設定「プライバシーのぼかし」（スレッド設定の画面表示）。暗さとぼかしを別々に選べる。 */
internal const val TOSHIAKI_PRIVACY_BLUR_KEY = "commonPrivacyBlur"

/** 操作設定のふたちゃ拡張（既定OFF）。 */
internal const val TOSHIAKI_VIEWER_DOUBLE_TAP_ZOOM_KEY = "controlViewerDoubleTapZoom"

internal const val TOSHIAKI_THREAD_EDGE_SWIPE_BACK_KEY = "controlThreadEdgeSwipeBack"

internal enum class ToshiakiPrivacyBlur(val label: String) {
    FOLLOW("暗さに合わせる"), OFF("入れない"), ON("入れる");
    companion object {
        fun of(value: String?): ToshiakiPrivacyBlur = entries.firstOrNull { it.label == value || it.name == value } ?: FOLLOW
    }
}

internal object ToshiakiPrivacyBlurState {
    var mode by androidx.compose.runtime.mutableStateOf(ToshiakiPrivacyBlur.FOLLOW)
}

/** 0 = ぼかさない。FOLLOW は今までどおり暗い分だけ（暗くしない時はぼかさない）。 */
internal fun toshiakiPrivacyBlurRadiusDp(alpha: Float, mode: ToshiakiPrivacyBlur): Float = when (mode) {
    ToshiakiPrivacyBlur.OFF -> 0f
    ToshiakiPrivacyBlur.ON -> 12f
    ToshiakiPrivacyBlur.FOLLOW -> if (alpha >= 0.999f) 0f else ((1f - alpha) * 18f).coerceIn(2f, 18f)
}

internal fun parseCompatSaveLocation(value: String?): SaveLocation? {
    val normalized = value?.trim().orEmpty()
    if (normalized.isBlank() || normalized in setOf("未選択", "標準フォルダー", "一時保存")) return null
    return SaveLocation.fromString(normalized)
}
