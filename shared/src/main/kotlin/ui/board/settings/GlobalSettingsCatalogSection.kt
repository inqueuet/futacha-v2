package com.valoser.futacha.shared.ui.board.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import com.valoser.futacha.shared.model.CATALOG_FETCH_ROW_OPTIONS
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.model.DEFAULT_CATALOG_FETCH_COLUMNS
import com.valoser.futacha.shared.model.ThemeMode
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.ThreadBodyTextSize
import com.valoser.futacha.shared.model.ThreadDisplayMode
import com.valoser.futacha.shared.model.ThreadPostImageSize
import com.valoser.futacha.shared.ui.image.HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY
import com.valoser.futacha.shared.ui.image.HIGH_QUALITY_THUMBNAIL_PREFERENCE_PATH
import com.valoser.futacha.shared.ui.image.HighQualityThumbnailMode
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.ui.board.FutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.SettingsSection
@Composable
internal fun GlobalSettingsCatalogFetchSection(
    catalogFetchRows: Int,
    onCatalogFetchRowsChanged: (Int) -> Unit
) {
    SettingsSection(
        title = "カタログ取得",
        icon = Icons.Rounded.History,
        description = "カタログ更新時に Futaba へ要求する取得量を変更します。"
    ) {
        ListItem(
            headlineContent = { Text("取得量") },
            supportingContent = {
                Text(
                    text = "監視ワードも取得できたカタログ内から探します。増やすと拾える範囲が広がりますが、通信量と更新時間も増えます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        CATALOG_FETCH_ROW_OPTIONS.forEach { rows ->
            GlobalSettingsRadioOptionRow(
                label = "約${DEFAULT_CATALOG_FETCH_COLUMNS * rows}スレ",
                description = if (rows == catalogFetchRows) {
                    "現在の設定です。次回のカタログ取得から反映します。"
                } else {
                    "Futaba のカタログ設定を ${DEFAULT_CATALOG_FETCH_COLUMNS}列 x ${rows}行で初期化します。"
                },
                selected = catalogFetchRows == rows,
                onClick = { onCatalogFetchRowsChanged(rows) }
            )
        }
    }
}

@Composable
internal fun globalSettingsDisplaySectionItems(
    themeMode: ThemeMode,
    onThemeModeChanged: (ThemeMode) -> Unit,
    themePalette: ThemePalette,
    onThemePaletteChanged: (ThemePalette) -> Unit,
    threadBodyTextSize: ThreadBodyTextSize,
    onThreadBodyTextSizeChanged: (ThreadBodyTextSize) -> Unit,
    threadPostImageSize: ThreadPostImageSize,
    onThreadPostImageSizeChanged: (ThreadPostImageSize) -> Unit,
    isCompactThreadHeaderEnabled: Boolean,
    onCompactThreadHeaderChanged: (Boolean) -> Unit,
    threadDisplayMode: ThreadDisplayMode,
    onThreadDisplayModeChanged: (ThreadDisplayMode) -> Unit,
    appIconVariant: AppIconVariant,
    onAppIconVariantChanged: (AppIconVariant) -> Unit
): List<@Composable () -> Unit> {
    val sharedFeatures = LocalFutachaSharedFeatures.current
    return listOf(
        {
        ThreadDisplayQuickSetting(threadDisplayMode, onThreadDisplayModeChanged)
        },
        {
        SharedSettingsLink("design", "フォント・タブ一覧", "フォントとタブ一覧の設定を両モードで共有します。配色はふたちゃのテーマに従います。")
        SharedSettingsLink("thread", "スレッドの表示・画像サイズ", "レスの文字・画像・NG・抽出・スクロール")
        SharedSettingsLink("speech", "読み上げ", "日本語音声・速さ・声の高さ・試聴")
        ListItem(
            headlineContent = { Text("テーマモード") },
            supportingContent = {
                Text(
                    text = "ライト / ダークを固定するか、端末設定に合わせます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        ThemeMode.entries.forEach { mode ->
            GlobalSettingsRadioOptionRow(
                label = mode.label,
                description = when (mode) {
                    ThemeMode.System -> "端末のライト / ダーク設定に追従します。"
                    ThemeMode.Light -> "常にライトテーマで表示します。"
                    ThemeMode.Dark -> "常にダークテーマで表示します。"
                },
                selected = themeMode == mode,
                onClick = { onThemeModeChanged(mode) }
            )
        }
        },
        {
        ListItem(
            headlineContent = { Text("テーマ種類") },
            supportingContent = {
                Text(
                    text = "ふたちゃテーマを標準に、ふたばクラシック、ふたばブラック、ミッドナイトを選べます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        ThemePalette.entries.forEach { palette ->
            GlobalSettingsRadioOptionRow(
                label = palette.label,
                description = when (palette) {
                    ThemePalette.Current -> "ふたちゃ標準の配色です。"
                    ThemePalette.FutabaClassic -> "生成りとえんじを基調にした、ふたば寄りの配色です。"
                    ThemePalette.FutabaBlack -> "上下バーとシステムバーを黒系で統一し、本文側はふたば寄りの読みやすさを残します。"
                    ThemePalette.Midnight -> "暗所向けの高コントラスト配色です。"
                    ThemePalette.FutabaCalm -> "生成りに落ち着いた茶系を合わせた配色です。"
                },
                selected = themePalette == palette,
                onClick = { onThemePaletteChanged(palette) }
            )
        }
        },
        {
        ListItem(
            headlineContent = { Text("文字サイズ") },
            supportingContent = {
                Text(
                    text = "板画面、設定画面、履歴、レス、投稿フォームなどアプリ全体の文字サイズを変更します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        ThreadBodyTextSize.entries.forEach { size ->
            GlobalSettingsRadioOptionRow(
                label = size.label,
                description = when (size) {
                    ThreadBodyTextSize.Small -> "情報量を優先してアプリ内の文字を少し小さく表示します。"
                    ThreadBodyTextSize.Standard -> "標準の文字サイズで表示します。"
                    ThreadBodyTextSize.Large -> "読みやすさを優先してアプリ内の文字を少し大きく表示します。"
                    ThreadBodyTextSize.ExtraLarge -> "アプリ内の文字を大きく表示します。"
                },
                selected = threadBodyTextSize == size,
                onClick = { onThreadBodyTextSizeChanged(size) }
            )
        }
        Text(
            text = "カタログ画面はカード崩れを避けるため、この設定ではなく列数に合わせて文字の見え方が自動で変わります。カタログを見やすくしたい場合は表示切替の列数を調整してください。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        },
        {
        ListItem(
            headlineContent = { Text("コンパクトヘッダー") },
            supportingContent = {
                Text(
                    text = "スレ上部のバーを低くし、レスのヘッダー情報を詰めて表示します。狭い画面では折り返します。通常表示・ツリー表示・引用プレビューに反映されます。カタログでも上のバーを低くし、下のバーはアイコンだけにします。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            trailingContent = {
                Switch(checked = isCompactThreadHeaderEnabled, onCheckedChange = null)
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("compact-thread-header-switch")
                .toggleable(
                    value = isCompactThreadHeaderEnabled,
                    role = Role.Switch,
                    onValueChange = {
                        onCompactThreadHeaderChanged(it)
                    }
                )
        )
        },
        {
        if (sharedFeatures == null) {
        ListItem(
            headlineContent = { Text("レス画像サイズ") },
            supportingContent = {
                Text(
                    text = "スレ本文内に表示する添付画像の最大高さを変更します。タップ後の画像プレビューは影響しません。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        ThreadPostImageSize.entries.forEach { size ->
            GlobalSettingsRadioOptionRow(
                label = size.label,
                description = when (size) {
                    ThreadPostImageSize.ExtraSmall -> "最大 120px 相当で表示します。"
                    ThreadPostImageSize.Small -> "最大 200px 相当で表示します。"
                    ThreadPostImageSize.Medium -> "最大 320px 相当で表示します。"
                    ThreadPostImageSize.Large -> "最大 480px 相当で表示します。"
                },
                selected = threadPostImageSize == size,
                onClick = { onThreadPostImageSizeChanged(size) }
            )
        }
        } else {
            // The image size itself is the shared thread setting linked above;
            // the quality mode is shared with the compatibility network page.
            HighQualityThumbnailSetting(sharedFeatures)
        }
        },
        {
        ListItem(
            headlineContent = { Text("アプリアイコン") },
            supportingContent = {
                Text(
                    text = resolveAppIconSectionDescription(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        listOf(AppIconVariant.Current, AppIconVariant.Classic).forEach { variant ->
            AppIconVariantOptionCard(
                variant = variant,
                selected = appIconVariant == variant,
                onClick = { onAppIconVariantChanged(variant) }
            )
        }
        }
    )
}

@Composable
private fun HighQualityThumbnailSetting(features: FutachaSharedFeatures) {
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val current = HighQualityThumbnailMode.fromStored(
        features.value(HIGH_QUALITY_THUMBNAIL_PREFERENCE_PATH, HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY)
    )
    ListItem(
        headlineContent = { Text("サムネイルの高画質表示") },
        supportingContent = {
            Text(
                text = "ふたばのサムネイルは最大250pxのため、大きく表示すると粗く見えます。" +
                    "大きく引き伸ばす場合に、元画像を表示サイズへ縮小して表示します。" +
                    "カタログは取得済みの元画像だけを使います。としあき(仮)モードと共通の設定です。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        modifier = Modifier.fillMaxWidth()
    )
    HighQualityThumbnailMode.entries.forEach { mode ->
        GlobalSettingsRadioOptionRow(
            label = mode.label,
            description = when (mode) {
                HighQualityThumbnailMode.OFF -> "サムネイルをそのまま拡大して表示します。"
                HighQualityThumbnailMode.CACHED ->
                    "画像ビューア・保存・自動保存で取得済みの元画像だけを使います。通信量は増えません。"
                HighQualityThumbnailMode.UNMETERED ->
                    "Wi-Fiなど従量制でない回線では、表示したレス画像の元画像（4MBまで）も取得します。"
                HighQualityThumbnailMode.ALWAYS ->
                    "モバイル回線でも、表示したレス画像の元画像（4MBまで）を取得します。通信量が増えます。あいもげはWi-Fiなどの時だけ取得します。"
            },
            selected = current == mode,
            onClick = {
                if (mode != current) {
                    lastingWork.launch {
                        com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                            features.store.savePreference(
                                classicPreferenceStorageKey(
                                    HIGH_QUALITY_THUMBNAIL_PREFERENCE_PATH,
                                    HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY
                                ),
                                mode.storedValue
                            )
                        }.onFailure {
                            Logger.e("GlobalSettings", "Failed to save thumbnail quality", it)
                            features.notify(com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE)
                        }
                    }
                }
            }
        )
    }
    val animateGif = com.valoser.futacha.shared.ui.image.thumbnailGifAnimationEnabled(
        features.value(HIGH_QUALITY_THUMBNAIL_PREFERENCE_PATH, com.valoser.futacha.shared.ui.image.THUMBNAIL_GIF_ANIMATION_PREFERENCE_KEY)
    )
    ListItem(
        headlineContent = { Text("サムネイルのGIFを動かす") },
        supportingContent = {
            Text(
                text = "高画質表示で元画像を使うサムネイルのうち、動くGIFをスレッドとカタログで動かします。" +
                    "画面に出ている分だけ動かし、画面外とアプリが裏にある間は止めます。全モード共通の設定です。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = { Switch(checked = animateGif, onCheckedChange = null) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("thumbnail-gif-animation-switch")
            .toggleable(value = animateGif, role = androidx.compose.ui.semantics.Role.Switch) { next ->
                lastingWork.launch {
                    com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation {
                        features.store.savePreference(
                            classicPreferenceStorageKey(
                                HIGH_QUALITY_THUMBNAIL_PREFERENCE_PATH,
                                com.valoser.futacha.shared.ui.image.THUMBNAIL_GIF_ANIMATION_PREFERENCE_KEY
                            ),
                            if (next) "ON" else "OFF"
                        )
                    }.onFailure {
                        Logger.e("GlobalSettings", "Failed to save GIF animation", it)
                        features.notify(com.valoser.futacha.shared.state.SETTING_NOT_SAVED_NOTICE)
                    }
                }
            }
    )
}
