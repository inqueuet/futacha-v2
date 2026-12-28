package com.valoser.futacha.shared.ui.board.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.billing.rememberSupportPurchaseClient
import com.valoser.futacha.shared.model.AppIconVariant
import com.valoser.futacha.shared.model.ThemePalette
import com.valoser.futacha.shared.model.ThreadGalleryTapAction
import com.valoser.futacha.shared.model.ThreadGalleryThumbnailMode
import com.valoser.futacha.shared.ui.ChoiceKind
import com.valoser.futacha.shared.ui.choice
import com.valoser.futacha.shared.ui.theme.LocalFutachaChromeColors
import com.valoser.futacha.shared.ui.theme.LocalFutachaThemePalette
import com.valoser.futacha.shared.ui.board.AppIconVariantPreview
import com.valoser.futacha.shared.ui.board.DATA_MIGRATION_RETRY_LABEL
import com.valoser.futacha.shared.ui.board.DATA_MIGRATION_ROW_TAG
import com.valoser.futacha.shared.ui.board.FutachaScreenSnackbarHost
import com.valoser.futacha.shared.ui.board.FutachaTabLimitSetting
import com.valoser.futacha.shared.ui.board.GlobalSettingsModeSection
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.rememberDataMigrationNotice
import com.valoser.futacha.shared.ui.board.SettingsSection
internal data class GlobalSettingsEntry(
    val label: String,
    val description: String,
    val icon: ImageVector,
    val action: GlobalSettingsAction
)

internal val cookieSettingsEntry = GlobalSettingsEntry(
    label = "Cookie",
    description = "送信する Cookie を確認・削除",
    icon = Icons.Rounded.History,
    action = GlobalSettingsAction.Cookies
)

internal val globalSettingsEntries = listOf(
    GlobalSettingsEntry(
        label = "作者",
        description = "X (旧Twitter) で最新の動作報告を確認",
        icon = Icons.Rounded.Person,
        action = GlobalSettingsAction.X
    ),
    GlobalSettingsEntry(
        label = "お問い合わせ",
        description = "admin@valoser.com 宛にメールを送信します",
        icon = Icons.Rounded.Email,
        action = GlobalSettingsAction.Email
    ),
    GlobalSettingsEntry(
        label = "開発元",
        description = "GitHub でソースコードと issue を確認",
        icon = Icons.Rounded.Link,
        action = GlobalSettingsAction.Developer
    ),
    GlobalSettingsEntry(
        label = "プライバシーポリシー",
        description = "外部サイトでプライバシーポリシーを表示",
        icon = Icons.Rounded.PrivacyTip,
        action = GlobalSettingsAction.PrivacyPolicy
    )
)

private fun isPrivacyOrSecuritySettingsEntry(entry: GlobalSettingsEntry): Boolean {
    return entry.action == GlobalSettingsAction.Cookies ||
        entry.action == GlobalSettingsAction.PrivacyPolicy
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlobalSettingsScaffold(
    bindings: GlobalSettingsScaffoldBindings,
    modifier: Modifier = Modifier
) {
    val chromeColors = LocalFutachaChromeColors.current
    Scaffold(
        modifier = modifier,
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("設定") },
                navigationIcon = {
                    IconButton(onClick = {
                        bindings.onBack()
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "戻る"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = chromeColors.topBar,
                    titleContentColor = chromeColors.onBar,
                    navigationIconContentColor = chromeColors.onBar,
                    actionIconContentColor = chromeColors.onBar
                )
            )
        },
        snackbarHost = { FutachaScreenSnackbarHost(bindings.snackbarHostState) }
    ) { innerPadding ->
        var displayExpanded by rememberSaveable { mutableStateOf(false) }
        val displayItems = globalSettingsDisplaySectionItems(
                    themeMode = bindings.behavior.themeMode,
                    onThemeModeChanged = bindings.behavior.onThemeModeChanged,
                    themePalette = bindings.behavior.themePalette,
                    onThemePaletteChanged = bindings.behavior.onThemePaletteChanged,
                    threadBodyTextSize = bindings.behavior.threadBodyTextSize,
                    onThreadBodyTextSizeChanged = bindings.behavior.onThreadBodyTextSizeChanged,
                    threadPostImageSize = bindings.behavior.threadPostImageSize,
                    onThreadPostImageSizeChanged = bindings.behavior.onThreadPostImageSizeChanged,
                    isCompactThreadHeaderEnabled = bindings.behavior.isCompactThreadHeaderEnabled,
                    onCompactThreadHeaderChanged = bindings.behavior.onCompactThreadHeaderChanged,
                    threadDisplayMode = bindings.behavior.threadDisplayMode,
                    onThreadDisplayModeChanged = bindings.behavior.onThreadDisplayModeChanged,
                    appIconVariant = bindings.behavior.appIconVariant,
                    onAppIconVariantChanged = bindings.behavior.onAppIconVariantChanged
                )
        val migrationNotice = rememberDataMigrationNotice()
        // Made here, outside the list: a client made in the list's item was closed when the item scrolled away, and a
        // purchase open then was answered as cancelled although Play may have taken the payment.
        val purchaseClient = rememberSupportPurchaseClient()
        val purchasing = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
        LazyColumn(
            modifier = Modifier
                .testTag("global-settings-list")
                .fillMaxSize()
                .padding(innerPadding),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // 12-S1 (design part 2, 1-3): only while the data has not been moved (no space, or the change failed).
            if (migrationNotice != null) item(key = "data-migration") {
                Surface(shape = MaterialTheme.shapes.large, tonalElevation = 2.dp, modifier = Modifier.testTag(DATA_MIGRATION_ROW_TAG)) {
                    androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(migrationNotice.notice.title, style = MaterialTheme.typography.titleMedium)
                            Text(migrationNotice.notice.summary, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (migrationNotice.notice.canRetry) {
                            androidx.compose.material3.TextButton(onClick = migrationNotice.retry) { Text(DATA_MIGRATION_RETRY_LABEL) }
                        }
                    }
                }
            }
            item {
                GlobalSettingsModeSection()
            }
            item(key = "display-header") {
                SettingsSection(title = "表示", icon = Icons.Rounded.Palette,
                    description = "テーマ、文字、画像、スレッドの見え方をまとめています。",
                    expanded = displayExpanded, onExpandedChange = { displayExpanded = it }) {}
            }
            if (displayExpanded) {
                displayItems.forEachIndexed { index, displayContent ->
                    item(key = "display-$index") {
                        Surface(shape = MaterialTheme.shapes.large, tonalElevation = 2.dp) {
                            Column(Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) { displayContent() }
                        }
                    }
                }
            }
            item {
                if (LocalFutachaSharedFeatures.current != null) SettingsSection(
                    title = "操作", icon = Icons.Rounded.History,
                    description = "スクロール・長押し・音量キー・投稿時の確認。両モードで共通です。"
                ) {
                    SharedSettingsLink("control", "コントロール", "画面操作と投稿時の確認")
                }
            }
            item {
                SettingsSection(
                    title = "メディア機能",
                    icon = Icons.Rounded.Image,
                    description = "プロンプト・AIラベル、画像編集、動画編集の設定。"
                ) {
                    com.valoser.futacha.shared.ui.image.PromptSettingsSection()
                    HorizontalDivider()
                    com.valoser.futacha.shared.ui.media.DeviceImageEditorSettings()
                    HorizontalDivider()
                    com.valoser.futacha.shared.ui.media.DeviceVideoEditorSettings()
                    HorizontalDivider()
                    com.valoser.futacha.shared.ui.media.MediaHelpButton()
                    SharedSettingsLink("viewer", "画像ビューア", "列数・画像の先読み")
                    SharedSettingsLink("image_search", "画像検索", "メニューに表示する検索先")
                }
            }
            // AM-B8: the あいもげ page (approval, delete key), only while あいもげ is on.
            if (com.valoser.futacha.shared.ui.aimoge.aimogeSettingsVisible()) {
                // 他の項目と同じく見出しのある節にまとめる（スレの指摘：あいもげの行だけ節の外に浮いていた）。
                item(key = "aimoge") {
                    SettingsSection(
                        title = "あいもげ", icon = Icons.Rounded.History,
                        description = "あいもげの承認・削除キー。ふたばの設定とは別に保存します。"
                    ) {
                        SharedSettingsLink("aimoge", "あいもげ", "承認・削除キー・支援バナー")
                    }
                }
            }
            item {
                GlobalSettingsThreadInteractionSection(
                    threadGalleryTapAction = bindings.behavior.threadGalleryTapAction,
                    onThreadGalleryTapActionChanged = bindings.behavior.onThreadGalleryTapActionChanged,
                    threadGalleryThumbnailMode = bindings.behavior.threadGalleryThumbnailMode,
                    onThreadGalleryThumbnailModeChanged = bindings.behavior.onThreadGalleryThumbnailModeChanged
                )
            }
            item {
                GlobalSettingsThreadMenuSection(
                    localThreadMenuEntries = bindings.threadMenu.localThreadMenuEntries,
                    threadMenuCallbacks = bindings.threadMenu.threadMenuCallbacks
                )
            }
            item {
                if (LocalFutachaSharedFeatures.current != null) SettingsSection(
                    title = "カタログ", icon = Icons.Rounded.History,
                    description = "表示・取得件数・更新を両モードで共有します。"
                ) {
                    SharedSettingsLink("catalog", "カタログの表示・取得", "列数・文字・画像・スレッド数・消えたスレ")
                } else GlobalSettingsCatalogFetchSection(
                    catalogFetchRows = bindings.behavior.catalogFetchRows,
                    onCatalogFetchRowsChanged = bindings.behavior.onCatalogFetchRowsChanged
                )
            }
            item(key = "tabs") {
                LocalFutachaSharedFeatures.current?.let { features ->
                    SettingsSection(
                        title = "タブ", icon = Icons.Rounded.History,
                        description = "4つのモードで共通のタブの上限。"
                    ) { FutachaTabLimitSetting(features) }
                }
            }
            item {
                GlobalSettingsCatalogMenuSection(
                    localCatalogNavEntries = bindings.catalogMenu.localCatalogNavEntries,
                    catalogMenuCallbacks = bindings.catalogMenu.catalogMenuCallbacks
                )
            }
            item {
                GlobalSettingsSaveSection(
                    bindings = bindings.save
                )
            }
            item {
                GlobalSettingsStorageSection(
                    storageSummaryState = bindings.storage.storageSummaryState,
                    onRefreshStorageStats = bindings.storage.onRefreshStorageStats
                )
            }
            item {
                GlobalSettingsCacheSection(cacheCallbacks = bindings.cacheCallbacks)
            }
            item {
                GlobalSettingsBackgroundSection(
                    text = bindings.behavior.text,
                    isUpdateCheckEnabled = bindings.behavior.isUpdateCheckEnabled,
                    onUpdateCheckChanged = bindings.behavior.onUpdateCheckChanged,
                    isBackgroundRefreshEnabled = bindings.behavior.isBackgroundRefreshEnabled,
                    onBackgroundRefreshChanged = bindings.behavior.onBackgroundRefreshChanged,
                    isWatchAlertEnabled = bindings.behavior.isWatchAlertEnabled,
                    onWatchAlertChanged = bindings.behavior.onWatchAlertChanged,
                    isLightweightModeEnabled = bindings.behavior.isLightweightModeEnabled,
                    onLightweightModeChanged = bindings.behavior.onLightweightModeChanged
                )
            }
            item {
                if (LocalFutachaSharedFeatures.current != null) SettingsSection(
                    title = "バックアップ・復元", icon = Icons.Rounded.History,
                    description = "共有の設定・巡回キーワード・詳細NG・タブの保存と復元。ふたちゃのNGワード・監視ワード・テーマ・閲覧履歴は含まれません。"
                ) {
                    SharedSettingsLink("backup", "バックアップを開く", "設定の保存・復元、旧版データの取り込み")
                }
            }
            item {
                GlobalSettingsAiSection(
                    aiAvailability = bindings.behavior.aiAvailability,
                    isThreadSummaryModeEnabled = bindings.behavior.isThreadSummaryModeEnabled,
                    onThreadSummaryModeChanged = bindings.behavior.onThreadSummaryModeChanged,
                    isAiPostFilterEnabled = bindings.behavior.isAiPostFilterEnabled,
                    onAiPostFilterChanged = bindings.behavior.onAiPostFilterChanged,
                    isAiCommandEnabled = bindings.behavior.isAiCommandEnabled,
                    onAiCommandChanged = bindings.behavior.onAiCommandChanged
                )
            }
            item {
                GlobalSettingsSecuritySection(
                    isAppLockEnabled = bindings.behavior.isAppLockEnabled,
                    onAppLockPasswordChanged = bindings.behavior.onAppLockPasswordChanged,
                    onAppLockCleared = bindings.behavior.onAppLockCleared,
                    settingsEntries = bindings.links.settingsEntries.filter(::isPrivacyOrSecuritySettingsEntry),
                    linkCallbacks = bindings.links.linkCallbacks
                )
            }
            item {
                GlobalSettingsLinksSection(
                    title = "情報・サポート",
                    settingsEntries = bindings.links.settingsEntries.filterNot(::isPrivacyOrSecuritySettingsEntry),
                    linkCallbacks = bindings.links.linkCallbacks
                )
            }
            item {
                GlobalSettingsSupportPurchaseSection(
                    purchaseClient = purchaseClient,
                    purchasing = purchasing,
                    snackbarHostState = bindings.snackbarHostState
                )
            }
            item {
                GlobalSettingsAppInfoSection(appVersion = bindings.appVersion)
            }
        }
    }
}

@Composable
internal fun SharedSettingsLink(path: String, title: String, description: String) {
    val features = LocalFutachaSharedFeatures.current ?: return
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        leadingContent = when (path) {
            "watcher" -> ({ Icon(Icons.Rounded.Settings, contentDescription = null) })
            "help" -> ({ Icon(Icons.AutoMirrored.Rounded.HelpOutline, contentDescription = null) })
            "changelog" -> ({ Icon(Icons.Rounded.History, contentDescription = null) })
            else -> null
        },
        modifier = Modifier.fillMaxWidth().clickable { features.openSettings(path) }
    )
}

@Composable
internal fun GlobalSettingsThreadInteractionSection(
    threadGalleryTapAction: ThreadGalleryTapAction,
    onThreadGalleryTapActionChanged: (ThreadGalleryTapAction) -> Unit,
    threadGalleryThumbnailMode: ThreadGalleryThumbnailMode,
    onThreadGalleryThumbnailModeChanged: (ThreadGalleryThumbnailMode) -> Unit
) {
    SettingsSection(
        title = "スレ操作",
        icon = Icons.Rounded.History,
        description = "スレッド閲覧中の操作方法をまとめています。"
    ) {
        ListItem(
            headlineContent = { Text("添付一覧のタップ動作") },
            supportingContent = {
                Text(
                    text = "添付一覧でカードをタップしたときの既定動作です。長押しすると添付メニューを開き、No.表示からはいつでもレスへ移動できます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        GalleryTapActionOptionRow(
            label = "添付を開く",
            description = "画像や動画のプレビューを優先して開きます。",
            selected = threadGalleryTapAction == ThreadGalleryTapAction.OpenMedia,
            onClick = { onThreadGalleryTapActionChanged(ThreadGalleryTapAction.OpenMedia) }
        )
        GalleryTapActionOptionRow(
            label = "レスに移動",
            description = "対象レスまでスクロールします。",
            selected = threadGalleryTapAction == ThreadGalleryTapAction.JumpToPost,
            onClick = { onThreadGalleryTapActionChanged(ThreadGalleryTapAction.JumpToPost) }
        )
        ListItem(
            headlineContent = { Text("画像のトリミング表示") },
            supportingContent = { Text("画像を切り抜くか、全体を収めるかを選択します。") }
        )
        GalleryTapActionOptionRow(
            label = "全体を表示",
            description = "余白を許容して画像全体を表示します。",
            selected = threadGalleryThumbnailMode == ThreadGalleryThumbnailMode.Fit,
            onClick = { onThreadGalleryThumbnailModeChanged(ThreadGalleryThumbnailMode.Fit) }
        )
        GalleryTapActionOptionRow(
            label = "正方形に切り抜く",
            description = "従来どおり正方形いっぱいに表示します。",
            selected = threadGalleryThumbnailMode == ThreadGalleryThumbnailMode.CropSquare,
            onClick = { onThreadGalleryThumbnailModeChanged(ThreadGalleryThumbnailMode.CropSquare) }
        )
    }
}

@Composable
internal fun GlobalSettingsEntryRows(
    settingsEntries: List<GlobalSettingsEntry>,
    linkCallbacks: GlobalSettingsLinkCallbacks
) {
    settingsEntries.forEachIndexed { index, entry ->
        ListItem(
            leadingContent = { Icon(imageVector = entry.icon, contentDescription = null) },
            headlineContent = { Text(entry.label) },
            supportingContent = {
                Text(
                    text = entry.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    linkCallbacks.onEntrySelected(entry.action)
                }
        )
        if (index != settingsEntries.lastIndex) {
            HorizontalDivider()
        }
    }
}

@Composable
internal fun GlobalSettingsRadioOptionRow(
    label: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = {
            RadioButton(
                selected = selected,
                onClick = null,
                colors = globalSettingsRadioButtonColors()
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .choice(selected = selected, enabled = true, kind = ChoiceKind.ONE_OF, onChoose = onClick)
    )
}

@Composable
internal fun AppIconVariantOptionCard(
    variant: AppIconVariant,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        tonalElevation = if (selected) 4.dp else 0.dp,
        shadowElevation = if (selected) 2.dp else 0.dp,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        },
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .selectable(
                selected = selected,
                onClick = {
                    onClick()
                },
                role = Role.RadioButton
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(0.32f)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(18.dp))
            ) {
                AppIconVariantPreview(
                    variant = variant,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Column(
                modifier = Modifier.weight(0.68f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = variant.label,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = resolveAppIconVariantDescription(variant),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            RadioButton(
                selected = selected,
                onClick = null,
                colors = globalSettingsRadioButtonColors()
            )
        }
    }
}

@Composable
private fun globalSettingsRadioButtonColors(): RadioButtonColors {
    val selectedColor = if (LocalFutachaThemePalette.current == ThemePalette.FutabaClassic) {
        if (MaterialTheme.colorScheme.background.luminance() > 0.5f) {
            Color(0xFF4A0000)
        } else {
            Color(0xFFFFD8C8)
        }
    } else {
        MaterialTheme.colorScheme.primary
    }
    return RadioButtonDefaults.colors(
        selectedColor = selectedColor,
        unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun GalleryTapActionOptionRow(
    label: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    GlobalSettingsRadioOptionRow(
        label = label,
        description = description,
        selected = selected,
        onClick = onClick
    )
}
