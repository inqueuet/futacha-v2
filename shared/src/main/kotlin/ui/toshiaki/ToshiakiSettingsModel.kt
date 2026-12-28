@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.CatalogListPictureScale
import com.valoser.futacha.shared.ui.TabStripScale
import com.valoser.futacha.shared.util.getFileSizeOrUnknown
import com.valoser.futacha.shared.util.listFilesOrNothing
import com.valoser.futacha.shared.ui.board.PHOTO_SAVE_PLACE_PREFERENCE_KEY
import com.valoser.futacha.shared.ui.board.PhotoSavePlace
import com.valoser.futacha.shared.ui.image.HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY
import com.valoser.futacha.shared.ui.image.HighQualityThumbnailMode
import com.valoser.futacha.shared.ui.image.rememberGenerationMetadata
import com.valoser.futacha.shared.ui.image.PromptAiBadge
import com.valoser.futacha.shared.ui.image.PromptInfoAction

import com.valoser.futacha.shared.ui.image.clearFutachaImageCaches
import com.valoser.futacha.shared.ui.image.originalMediaCacheSizeBytes

import com.valoser.futacha.shared.ui.image.rememberViewerImagePainter

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BusinessCenter
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.RadioButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Size
import coil3.request.crossfade
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicBuildDraft
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicSettingsBackupImportReport
import com.valoser.futacha.shared.classic.appliesToThreadImage
import com.valoser.futacha.shared.classic.classicThreadImageNgScopeKey
import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.CLASSIC_REFERENCE_HELP_TITLE
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicLegacyScopedWord
import com.valoser.futacha.shared.classic.ClassicLegacyBackupData
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_ENABLED_PREFERENCE_KEY
import com.valoser.futacha.shared.classic.ArchiveReportOutboxStats
import com.valoser.futacha.shared.classic.CLASSIC_SETTINGS_BACKUP_FILE_NAME
import com.valoser.futacha.shared.classic.CLASSIC_WATCH_NG_BACKUP_FILE_NAME
import com.valoser.futacha.shared.classic.MAX_COMPAT_SETTINGS_BACKUP_BYTES
import com.valoser.futacha.shared.classic.MAX_COMPAT_LEGACY_BACKUP_BYTES
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.CURRENT_COMPAT_SETTINGS_BACKUP_VERSION
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.LocalExperienceProfileUiController
import com.valoser.futacha.shared.classic.classicToolbarMaster
import com.valoser.futacha.shared.classic.classicToolbarShowsOverflow
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.classic.decodeCompatLegacyBackup
import com.valoser.futacha.shared.classic.decodeCompatSettingsBackup
import com.valoser.futacha.shared.classic.decodeCompatWatchNgBackup
import com.valoser.futacha.shared.classic.encodeCompatSettingsBackup
import com.valoser.futacha.shared.classic.encodeCompatWatchNgBackup
import com.valoser.futacha.shared.classic.settingsOnly
import com.valoser.futacha.shared.classic.watchAndNgOnly
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.classic.formatCompatCacheUsage
import com.valoser.futacha.shared.classic.ClassicImageCacheUsage
import com.valoser.futacha.shared.classic.formatCompatImageCacheUsage
import com.valoser.futacha.shared.classic.reconcileCompatToolbar
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.network.defaultBoardPostingCapabilities
import com.valoser.futacha.shared.model.SaveLocation.Companion.toRawString
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SavePhase
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.service.ImageZipSaveService
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.repository.buildCompatManualImageFolderName
import com.valoser.futacha.shared.ui.board.PlatformVideoPlayer
import com.valoser.futacha.shared.ui.board.VideoMediaInfo
import com.valoser.futacha.shared.ui.board.VideoPlaybackError
import com.valoser.futacha.shared.ui.board.VideoPlayerState
import com.valoser.futacha.shared.ui.board.formatVideoMediaInfoLines
import com.valoser.futacha.shared.ui.board.formatVideoPlaybackError
import com.valoser.futacha.shared.ui.board.formatMediaLoadFailure
import com.valoser.futacha.shared.ui.board.rememberAttachmentPickerLauncher
import com.valoser.futacha.shared.ui.board.rememberDirectoryPickerLauncher
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.CompatibilityCacheLocation
import com.valoser.futacha.shared.ui.image.getPlatformCacheAvailableBytes
import com.valoser.futacha.shared.ui.image.isPlatformRemovableCacheAvailable
import com.valoser.futacha.shared.util.AttachmentPickerPreference
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey

private const val TOSHIAKI_REFERENCE_DATABASE_VERSION = 26

internal val TOSHIAKI_REFERENCE_VERSION_MESSAGES = listOf(
    "エンジョイ＆エキサイティング",
    "ペイパーキャノーーーン！",
    "肩が赤い",
    "完成してるの初めて見た",
    "こいつ、動くぞ・・・",
    "ツァ",
    "なんか寒くね！？",
    "念レス成功",
    "よしなに",
    "やよエな",
    "ねないこだれだ",
    "タキシードクイズ",
    "しもんきん",
    "ワグナス！",
    "教授！！これはいったい？"
)
internal const val TOSHIAKI_REFERENCE_VERSION_RANDOM_BOUND = 14

internal fun toshiakiReferenceVersionMessage(index: Int = Random.nextInt(TOSHIAKI_REFERENCE_VERSION_RANDOM_BOUND)): String =
    TOSHIAKI_REFERENCE_VERSION_MESSAGES[index.coerceIn(TOSHIAKI_REFERENCE_VERSION_MESSAGES.indices)]

internal const val TOSHIAKI_IMAGE_SEARCH_DESCRIPTION =
    "File方式は画像そのものを送り、結果をアプリ内蔵ブラウザで表示します。" +
        "サーバから画像が消えた落ちスレでも検索できます。\n" +
        "URL方式は画像のURLを外部ブラウザへ渡します。" +
        "落ちスレやZIPスレでは検索できません。"

internal fun toshiakiImageSearchRootEntry(): ToshiakiSettingEntry = ToshiakiSettingEntry(
    title = "画像検索",
    summary = "長押しメニューの整理",
    route = "image_search",
    preferenceKey = "customSearchUriMulti"
)

internal fun toshiakiRootSettingsGroups(appVersion: String): List<Pair<String, List<ToshiakiSettingEntry>>> = listOf(
    "基本設定" to listOf(
        ToshiakiSettingEntry("デザイン", "カラーテーマ・フォント", "design"),
        ToshiakiSettingEntry("コントロール", "メニュー・操作・送信確認", "control"),
        ToshiakiSettingEntry("ストレージ", "保存先・キャッシュ", "storage"),
        ToshiakiSettingEntry("バックグラウンド", "スレッドの更新確認", "background"),
        ToshiakiSettingEntry("巡回管理", "キーワード・自動巡回・通知", "watcher"),
        ToshiakiSettingEntry("ネットワーク", "サーバー機能", "network"),
        toshiakiImageSearchRootEntry()
    ),
    "表示オプション" to listOf(
        ToshiakiSettingEntry("カタログ画面", "エコモード・表示数", "catalog"),
        ToshiakiSettingEntry("スレッド画面", "削除レス・抽出の閾値", "thread"),
        ToshiakiSettingEntry("画像ビューア", "一覧の列数・先読み・動画", "viewer")
    ),
    "バックアップ" to listOf(
        ToshiakiSettingEntry("基本的な設定の復元", "", preferenceKey = "dummyBackupSettingImport"),
        ToshiakiSettingEntry("基本的な設定の保存", "", preferenceKey = "dummyBackupSettingExport"),
        ToshiakiSettingEntry("監視･ＮＧワードの復元", "", preferenceKey = "dummyBackupKeywordImport"),
        ToshiakiSettingEntry("監視･ＮＧワードの保存", "", preferenceKey = "dummyBackupKeywordExport"),
        ToshiakiSettingEntry("ptmtクッキーの編集", "", preferenceKey = "ptmtEditor")
    ),
    "その他" to listOf(
        ToshiakiSettingEntry("更新情報", ""),
        ToshiakiSettingEntry("ライセンス", ""),
        ToshiakiSettingEntry("Twitter", "@AndosanDev"),
        ToshiakiSettingEntry(
            "バージョン",
            "$appVersion Database v$TOSHIAKI_REFERENCE_DATABASE_VERSION",
            preferenceKey = "commonAppVersion"
        )
    ),
    "ふたちゃ拡張" to listOfNotNull(
        ToshiakiSettingEntry("読み上げ", "音声・速さ・試聴", "speech"),
        // AM-B8: only while あいもげ is on and the approval store exists.
        ToshiakiSettingEntry("あいもげ", "承認・削除キー・支援バナー", "aimoge")
            .takeIf { com.valoser.futacha.shared.ui.aimoge.aimogeSettingsVisible() },
        ToshiakiSettingEntry("プライバシー表示", "文字・画像の画面フィルター、タイトル表示", "privacy"),
        ToshiakiSettingEntry("クッキーの再取得", "書き込めない時に（ptmtは残す）", preferenceKey = TOSHIAKI_COOKIE_REACQUIRE_KEY),
        ToshiakiSettingEntry("あいもげのイベントカレンダー", "全板の予定・開催スレ", preferenceKey = TOSHIAKI_AIMOGE_CALENDAR_KEY)
            .takeIf { com.valoser.futacha.shared.ui.aimoge.aimogeEventCalendarAvailable() },
        ToshiakiSettingEntry(com.valoser.futacha.shared.ui.aimoge.AIMOGE_ANNOUNCEMENTS_TITLE, "運営からのお知らせ", preferenceKey = TOSHIAKI_AIMOGE_ANNOUNCEMENTS_KEY)
            .takeIf { com.valoser.futacha.shared.ui.aimoge.aimogeEventCalendarAvailable() },
        ToshiakiSettingEntry("AI・補助機能", "スレ要約・荒らし非表示", "ai"),
        ToshiakiSettingEntry("モードの切り替え", "現在の表示モード", preferenceKey = "mode"),
        ToshiakiSettingEntry(
            "アップデート確認",
            "起動時に最新リリースを確認します",
            preferenceKey = "updateCheckEnabled"
        ),
        ToshiakiSettingEntry("保存済みスレッド", "保存したスレッドを一覧表示"),
        ToshiakiSettingEntry("メディア機能", "プロンプト・AIラベル、画像編集、動画編集", "media"),
        ToshiakiSettingEntry("旧版設定・NGの復元", "旧としあき(仮)の keyword.cfg / setting.cfg を読み込む"),
        ToshiakiSettingEntry("@create_app_null", "Futacha作者の情報"),
        ToshiakiSettingEntry("開発情報", "Futachaの正規情報へ移動"),
        ToshiakiSettingEntry(
            "閲覧スレ通知",
            "取得に成功して表示した対応板のスレURLだけを通知します",
            preferenceKey = "archiveReportEnabled"
        ),
        ToshiakiSettingEntry(
            "通知データを削除",
            "端末内の未送信・送信済み記録を削除します",
            preferenceKey = "archiveReportClear"
        ),
        ToshiakiSettingEntry(
            "送信内容について",
            "本文・画像・利用者ID・端末IDは送信しません",
            preferenceKey = "archiveReportInfo"
        )
    )
)

internal fun toshiakiPreferenceOptions(path: String, entry: ToshiakiSettingEntry): List<String> {
    if (entry.preferenceKey == "threadAdminDeleteShow") return listOf("通知のみ", "本文表示", "レス非表示")
    val key = entry.preferenceKey
    if (!entry.enabled) return emptyList()
    if (entry.summary in setOf("ON", "OFF")) return listOf("ON", "OFF")
    return when {
        key == "controlPostTapBehavior" -> listOf("従来の操作", "タップで関連レス・長押しでメニュー")
        key == TOSHIAKI_THREAD_DISPLAY_MODE_KEY -> listOf("通常表示", "ツリー表示")
        key == "designTheme" -> listOf("デフォルト", "モノクロ", "ふたば", "ブルー", "ピンク", "ブラック")
        key == "designTextColor" -> listOf("自動", "白", "薄い灰", "濃い灰", "黒")
        key == "designLoading" -> listOf("デフォルト", "アイコン")
    key == "designTabSelectorLocation" -> listOf("ツールバーと二段で表示", "ツールバーの上に重ねる")
        key == "controlCatalogVolumeKey" -> listOf("何もしない", "スクロール")
        key == "controlThreadVolumeKey" ->
            listOf("何もしない", "1レス分スクロール", "1画面分スクロール", "スレッドの切り替え")
        key == "controlCatalogLongTap" ->
            listOf("何もしない", "選択メニュー", "NGスレッドに登録", "delを送信する", "タブに追加する")
        key == "controlTabSelectorLongTap" ->
            listOf("何もしない", "選択メニュー", "更新の確認", "再読み込み", "レスを書き込む", "スレを閉じる")
        key == "controlCloseToastDuration" ->
            listOf("0", "500", "1000", "1500", "2000", "7000")
        key in setOf("backgroundThreadExistCheck", "backgroundThreadUpdateCheck") ->
            listOf("常に確認する", "Wi-Fi回線のみ", "利用しない")
        path == "image_search" -> listOf("未選択", "選択")
        key in setOf("commonImageCache", "commonCatalogImageCache", "commonThreadCache") ->
            listOf("32MB", "64MB", "128MB", "256MB", "512MB", "1GB", "2GB", "無制限")
        key in setOf("dummyImageCacheLocation", "dummyCatalogImageCacheLocation") ->
            listOf("端末ストレージ", "外部SDカード")
        key == "networkImageParallel" ->
            listOf("1本(1枚ずつ)", "2本", "3本", "4本", "5本", "6本(既定)", "8本")
        key == "delayFewReplies" -> listOf("0（ソートしない）") + (1..30).map(Int::toString)
        key == "commonPrivacyAlpha" -> (90 downTo 10 step 10).map { "$it%" }
        key == TOSHIAKI_PRIVACY_BLUR_KEY -> ToshiakiPrivacyBlur.entries.map(ToshiakiPrivacyBlur::label)
        key in setOf("catalogGridViewTitleLength", "catalogListViewTitleLength") ->
            (0..30).map(Int::toString)
        key in setOf("catalogGridViewTitleFontSize", "catalogListViewTitleFontSize") ->
            (6..16).map(Int::toString)
        key in setOf(
            "catalogGridViewPortraitClmNum", "catalogGridViewLandscapeClmNum",
            "galleryGridViewPortraitClmNum", "galleryGridViewLandscapeClmNum"
        ) -> (2..16).map(Int::toString)
        key == "catalogListViewLineNum" -> (6..20).map(Int::toString)
        key == "catalogThreadSize" ->
            listOf("50スレ", "100スレ", "200スレ", "300スレ", "500スレ", "800スレ", "1000スレ", "2000スレ", "3000スレ")
        key == "catalogTitleLength" -> listOf("10文字", "20文字", "30文字")
        key == "autoScrollPixel" -> (1..30).map(Int::toString)
        key == "autoScrollSpeed" -> ((10..100 step 5) + listOf(150, 200)).map(Int::toString)
        key == "threadHeaderSoudaneDisplay" ->
            listOf("通常", "通常(右寄せ)", "シンプル", "シンプル(右寄せ)", TOSHIAKI_SAIDANE_NONZERO_LABEL, TOSHIAKI_SAIDANE_NONZERO_RIGHT_LABEL, "非表示")
        key == "threadFontSize" -> (10..30).map(Int::toString)
        key == "threadHeaderFontSize" -> listOf("標準") + (8..16).map(Int::toString)
        key == "threadTitleFontSize" -> listOf("標準") + (12..20).map(Int::toString)
        key == "threadPostSpacing" -> listOf("標準") + listOf(0, 2, 4, 6, 8, 12, 16, 20).map(Int::toString)
        key in setOf("threadThumbSize", "threadUpsThumbSize") ->
            listOf("150", "200", "250", "300", "360", "410", "480", "640", "720", "800", "1000", "1200")
        key == "threadUpsThumbMethod" ->
            listOf("表示しない", "表示する", "表示する(先読み)", "Wi-Fi回線のみ先読み")
        key == "threadExtractSoudaneNum" -> (1..10).map(Int::toString)
        key == "threadExtractQuoteNum" -> (2..10).map(Int::toString)
        key == "threadImageNgPhashThreshold" -> (0..16).map(Int::toString)
        key == "viewerPreloadMode" -> listOf("常に利用する", "Wi-Fi回線のみ", "利用しない")
        key == TOSHIAKI_VIEWER_VIDEO_END_KEY -> TOSHIAKI_VIEWER_VIDEO_END_OPTIONS
        key == TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY -> TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_OPTIONS
        key == TOSHIAKI_TAB_SELECTOR_SCALE_KEY -> TabStripScale.LABELS
        key == CatalogListPictureScale.KEY -> CatalogListPictureScale.LABELS
        key == HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY -> HighQualityThumbnailMode.entries.map { it.label }
        key == PHOTO_SAVE_PLACE_PREFERENCE_KEY -> PhotoSavePlace.entries.map { it.label }
        key == TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY -> QuickReplyUnsent.entries.map { it.label }
        else -> emptyList()
    }
}

/** としあき(仮) catalog: the 「NG画像判定中...」 label while new pictures are judged (default ON, the current look). */
internal const val TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY = "catalogImageNgProgress"
/** ふたちゃ catalog: show the "+N" new-replies mark (default ON, the current look). */
internal const val FUTACHA_CATALOG_NEW_REPLIES_BADGE_KEY = "futachaCatalogNewRepliesBadge"
/** ふたちゃ catalog: tint the threads already read (default OFF). */
internal const val FUTACHA_CATALOG_READ_COLOR_KEY = "futachaCatalogReadColor"
private val FUTACHA_ONLY_CATALOG_KEYS = setOf(FUTACHA_CATALOG_NEW_REPLIES_BADGE_KEY, FUTACHA_CATALOG_READ_COLOR_KEY)

/** そうだね display that hides only 0件 and keeps the rest as 通常 (may 1449174385). */
internal const val TOSHIAKI_SAIDANE_NONZERO_LABEL = "0件だけ隠す（他は通常）"

/** The right-aligned 0件だけ隠す for ふたちゃ; としあき(仮) reads it as 通常 (its label does not end with "(右寄せ)"). */
internal const val TOSHIAKI_SAIDANE_NONZERO_RIGHT_LABEL = "0件だけ隠す（他は通常・右寄せ）"

internal fun toshiakiPreferenceDialogTitle(entry: ToshiakiSettingEntry): String =
    when (entry.preferenceKey) {
        "backgroundThreadExistCheck", "backgroundThreadUpdateCheck", "viewerPreloadMode" -> "選択"
        "catalogTitleLength" -> "スレッド文の長さ"
        // may 1449174385: シンプル is the count alone and hides 0件 (the bare "+").
        "threadHeaderSoudaneDisplay" -> "${entry.title}（シンプル＝数字だけ・0件は隠す）"
        else -> entry.title
    }

internal fun toshiakiCacheLocationOptions(
    removableAvailable: Boolean,
    includeInternal: Boolean = false
): List<String> = buildList {
    if (includeInternal) add("内部ストレージ")
    add("端末ストレージ")
    add(if (removableAvailable) "外部SDカード" else "外部SDカード(利用不可)")
}

internal fun toshiakiCacheLocation(option: String): CompatibilityCacheLocation = when {
    option.startsWith("内部ストレージ") -> CompatibilityCacheLocation.INTERNAL
    option.startsWith("外部SDカード") -> CompatibilityCacheLocation.EXTERNAL_SD
    else -> CompatibilityCacheLocation.DEVICE
}

/** reference app clears only the ordinary image cache before moving its location. */
internal suspend fun applyCompatCacheLocationChange(
    preferenceKey: String,
    storedValue: String,
    clearOrdinaryImageCache: suspend () -> Unit,
    savePreference: suspend (String) -> Unit
) {
    if (preferenceKey == "dummyImageCacheLocation") clearOrdinaryImageCache()
    savePreference(storedValue)
}

internal fun toshiakiStorageDirectorySummary(preferenceKey: String, rawValue: String?): String {
    val defaultSummary = if (preferenceKey == "dummyDrawingDir") {
        "未設定時: 一時保存。残す場合は保存先を設定"
    } else {
        "未設定時：保存時にフォルダを選択"
    }
    val raw = rawValue?.trim().orEmpty()
    if (raw.isBlank()) return defaultSummary
    val location = SaveLocation.fromString(raw)
    val name = when (location) {
        is SaveLocation.Path -> location.path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
        is SaveLocation.TreeUri -> percentDecodeCompatUriSegment(
            location.uri.substringAfterLast('/')
        ).substringAfterLast(':')
        is SaveLocation.Bookmark -> "選択済み"
    }.ifBlank { "選択済み" }
    return "任意フォルダ：$name"
}

/** The person's clear of the post screen's kept attachments. A removal that failed is thrown. */
@com.valoser.futacha.shared.util.OutcomeOfARequest
internal suspend fun clearToshiakiPostAttachments(fileSystem: FileSystem?) {
    if (fileSystem == null) return
    // Both are tried; a failure of either is told.
    val extras = com.valoser.futacha.shared.repo.aimoge.AimogeKeptExtras.of(fileSystem).clearAll()
    fileSystem.deleteRecursively(TOSHIAKI_POST_ATTACHMENTS_DIRECTORY).getOrThrow()
    extras.getOrThrow()
}

private const val TOSHIAKI_POST_ATTACHMENTS_DIRECTORY = "private/compat_post_attachments"

internal suspend fun toshiakiAttachmentCacheUsageBytes(fileSystem: FileSystem?): Long {
    if (fileSystem == null) return 0L
    var total = 0L
    // Attachments are kept in a folder per post (L53: only the top level was counted, so the folders added nothing).
    suspend fun add(path: String, depth: Int) {
        val children = if (depth < TOSHIAKI_ATTACHMENT_USAGE_MAX_DEPTH) {
            // A count shown to the person: a folder that cannot be listed counts as nothing.
            fileSystem.listFilesOrNothing(path)
        } else emptyList()
        if (children.isNotEmpty()) {
            children.forEach { add("$path/$it", depth + 1) }
            return
        }
        val size = fileSystem.getFileSizeOrUnknown(path)
        if (size > 0L && total <= Long.MAX_VALUE - size) total += size
    }
    listOf(TOSHIAKI_POST_ATTACHMENTS_DIRECTORY, com.valoser.futacha.shared.repo.aimoge.AIMOGE_KEPT_EXTRAS_DIRECTORY).forEach { directory ->
        if (fileSystem.exists(directory)) fileSystem.listFilesOrNothing(directory).forEach { add("$directory/$it", 1) }
    }
    return total
}

private const val TOSHIAKI_ATTACHMENT_USAGE_MAX_DEPTH = 4

private fun percentDecodeCompatUriSegment(value: String): String {
    val bytes = mutableListOf<Byte>()
    var index = 0
    while (index < value.length) {
        if (value[index] == '%' && index + 2 < value.length) {
            val hex = value.substring(index + 1, index + 3).toIntOrNull(16)
            if (hex != null) {
                bytes += hex.toByte()
                index += 3
                continue
            }
        }
        bytes += value[index].toString().encodeToByteArray().toList()
        index++
    }
    return bytes.toByteArray().decodeToString()
}

internal fun toshiakiCacheLocationNote(option: String, availableBytes: Long? = null): String {
    val characteristic = when {
    option.startsWith("内部ストレージ") -> "最速・小容量"
    option.startsWith("外部SDカード") -> "低速・大容量"
    else -> "高速"
    }
    return availableBytes?.let { "$characteristic・空き ${formatCompatAvailableSpace(it)}" }
        ?: characteristic
}

internal fun formatCompatAvailableSpace(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    val gibibyte = 1024L * 1024L * 1024L
    return if (safeBytes >= gibibyte) {
        val tenths = (safeBytes * 10L / gibibyte)
        "${tenths / 10}.${tenths % 10}GB"
    } else {
        "${safeBytes / (1024L * 1024L)}MB"
    }
}

private val storedNumberRegex = Regex("""[0-9]+""")

internal fun toshiakiPreferenceStoredValue(preferenceKey: String, displayedValue: String): String =
    when (preferenceKey) {
        "threadAdminDeleteShow" -> when (displayedValue) { "本文表示" -> "ON"; "レス非表示" -> "HIDE"; else -> "OFF" }
        "controlPostTapBehavior" -> if (displayedValue == "タップで関連レス・長押しでメニュー") "related" else "legacy"
        TOSHIAKI_THREAD_DISPLAY_MODE_KEY -> if (displayedValue == "ツリー表示") "tree" else "flat"
        "designTheme" -> when (displayedValue.lowercase()) {
            "デフォルト", "default" -> "default"
            "モノクロ", "mono" -> "mono"
            "ふたば", "futaba" -> "futaba"
            "ブルー", "blue" -> "blue"
            "ピンク", "pink" -> "pink"
            "ブラック", "black" -> "black"
            else -> displayedValue
        }
        "designLoading" -> when (displayedValue.lowercase()) {
            "デフォルト", "default" -> "default"
            "アイコン", "icon" -> "icon"
            else -> displayedValue
        }
        "designTabSelectorLocation" -> when (displayedValue.lowercase()) {
            "ツールバーと二段で表示", "above" -> "above"
            "ツールバーの上に重ねる", "over" -> "over"
            else -> displayedValue
        }
        "networkImageParallel", "delayFewReplies", "commonPrivacyAlpha",
        "catalogThreadSize", "catalogTitleLength" ->
            // The first number of the words: 「1本(1枚ずつ)」 joined to "11", which nothing reads, and the default was used.
            storedNumberRegex.find(displayedValue)?.value ?: displayedValue
        "controlCatalogVolumeKey" -> when (displayedValue) {
            "何もしない" -> "none"
            "スクロール" -> "screen"
            else -> displayedValue
        }
        "controlCatalogLongTap" -> when (displayedValue) {
            "何もしない" -> "none"
            "選択メニュー" -> "menu"
            "NGスレッドに登録" -> "ng"
            "delを送信する" -> "del"
            "タブに追加する" -> "add"
            else -> displayedValue
        }
        "controlThreadVolumeKey" -> when (displayedValue) {
            "何もしない" -> "none"
            "1レス分スクロール" -> "response"
            "1画面分スクロール" -> "screen"
            "スレッドの切り替え" -> "thread"
            else -> displayedValue
        }
        "controlTabSelectorLongTap" -> when (displayedValue) {
            "何もしない" -> "none"
            "選択メニュー" -> "menu"
            "更新の確認" -> "check"
            "再読み込み" -> "reload"
            "レスを書き込む" -> "post"
            "スレを閉じる" -> "close"
            else -> displayedValue
        }
        TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY -> toshiakiPostMenuScalePercent(displayedValue).toString()
        TOSHIAKI_TAB_SELECTOR_SCALE_KEY -> TabStripScale.of(displayedValue).stored
        CatalogListPictureScale.KEY -> CatalogListPictureScale.of(displayedValue).stored
        "backgroundThreadExistCheck", "backgroundThreadUpdateCheck" -> when (displayedValue) {
            "常に確認する" -> "usually"
            "Wi-Fi回線のみ" -> "wifi"
            "利用しない" -> "none"
            else -> displayedValue
        }
        "commonImageCache", "commonCatalogImageCache", "commonThreadCache" -> when (displayedValue) {
            "32MB" -> "32"
            "64MB" -> "64"
            "128MB" -> "128"
            "256MB" -> "256"
            "512MB" -> "512"
            "1GB" -> "1024"
            "2GB" -> "2048"
            "無制限" -> "131072"
            else -> displayedValue
        }
        "dummyImageCacheLocation", "dummyCatalogImageCacheLocation" -> when {
            displayedValue.startsWith("内部ストレージ") -> "internal"
            displayedValue.startsWith("外部SDカード") -> "sdcard"
            displayedValue.startsWith("端末ストレージ") -> "device"
            else -> displayedValue
        }
        "threadHeaderSoudaneDisplay" -> when (displayedValue) {
            "通常" -> "show"
            "通常(右寄せ)" -> "show|right"
            "シンプル" -> "simple"
            "シンプル(右寄せ)" -> "simple|right"
            TOSHIAKI_SAIDANE_NONZERO_LABEL -> "nonzero"
            TOSHIAKI_SAIDANE_NONZERO_RIGHT_LABEL -> "nonzero|right"
            "非表示" -> "hide"
            else -> displayedValue
        }
        "threadUpsThumbMethod" -> when (displayedValue) {
            "表示しない" -> "none"
            "表示する" -> "load"
            "表示する(先読み)" -> "preload"
            "Wi-Fi回線のみ先読み" -> "wifi"
            else -> displayedValue
        }
        TOSHIAKI_VIEWER_VIDEO_END_KEY -> toshiakiViewerVideoEndStored(displayedValue)
        "viewerPreloadMode" -> when (displayedValue.lowercase()) {
            "常に利用する", "usually" -> "usually"
            "wi-fi回線のみ", "wifi" -> "wifi"
            "利用しない", "none", "off" -> "none"
            else -> displayedValue
        }
        HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY -> HighQualityThumbnailMode.fromStored(displayedValue).storedValue
        PHOTO_SAVE_PLACE_PREFERENCE_KEY -> PhotoSavePlace.of(displayedValue).stored
        TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY -> QuickReplyUnsent.of(displayedValue).stored
        else -> displayedValue
    }

internal fun toshiakiPreferenceDisplayValue(preferenceKey: String, storedValue: String): String =
    when (preferenceKey) {
        "threadAdminDeleteShow" -> when (storedValue) { "ON" -> "本文表示"; "HIDE" -> "レス非表示"; else -> "通知のみ" }
        "controlPostTapBehavior" -> if (storedValue == "related") "タップで関連レス・長押しでメニュー" else "従来の操作"
        TOSHIAKI_THREAD_DISPLAY_MODE_KEY -> if (storedValue == "tree") "ツリー表示" else "通常表示"
        TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY -> toshiakiPostMenuScalePercent(storedValue).let { if (it == 100) "標準" else "$it%" }
        TOSHIAKI_TAB_SELECTOR_SCALE_KEY -> TabStripScale.of(storedValue).label
        CatalogListPictureScale.KEY -> CatalogListPictureScale.of(storedValue).label
        "designTheme" -> when (storedValue.lowercase()) {
            "default", "デフォルト" -> "デフォルト"
            "mono", "モノクロ" -> "モノクロ"
            "futaba", "ふたば" -> "ふたば"
            "blue", "ブルー" -> "ブルー"
            "pink", "ピンク" -> "ピンク"
            "black", "ブラック" -> "ブラック"
            else -> storedValue
        }
        "designLoading" -> when (storedValue.lowercase()) {
            "default", "デフォルト" -> "デフォルト"
            "icon", "アイコン" -> "アイコン"
            else -> storedValue
        }
        "designTabSelectorLocation" -> when (storedValue.lowercase()) {
            "above", "ツールバーと二段で表示" -> "ツールバーと二段で表示"
            "over", "ツールバーの上に重ねる" -> "ツールバーの上に重ねる"
            else -> storedValue
        }
        "networkImageParallel" -> when (storedValue.filter(Char::isDigit).toIntOrNull()) {
            // 11: what 「1本(1枚ずつ)」 was stored as before 2026-12-22.
            1, 11 -> "1本(1枚ずつ)"
            2, 3, 4, 5, 8 -> "${storedValue.filter(Char::isDigit)}本"
            6 -> "6本(既定)"
            else -> storedValue
        }
        "controlCatalogVolumeKey" -> when (storedValue.lowercase()) {
            "none" -> "何もしない"
            "screen" -> "スクロール"
            else -> storedValue
        }
        "controlCatalogLongTap" -> when (storedValue.lowercase()) {
            "none" -> "何もしない"
            "menu" -> "選択メニュー"
            "ng" -> "NGスレッドに登録"
            "del" -> "delを送信する"
            "add" -> "タブに追加する"
            else -> storedValue
        }
        "controlThreadVolumeKey" -> when (storedValue.lowercase()) {
            "none" -> "何もしない"
            "response" -> "1レス分スクロール"
            "screen" -> "1画面分スクロール"
            "thread" -> "スレッドの切り替え"
            else -> storedValue
        }
        "controlTabSelectorLongTap" -> when (storedValue.lowercase()) {
            "none" -> "何もしない"
            "menu" -> "選択メニュー"
            "check" -> "更新の確認"
            "reload" -> "再読み込み"
            "post" -> "レスを書き込む"
            "close" -> "スレを閉じる"
            else -> storedValue
        }
        "backgroundThreadExistCheck", "backgroundThreadUpdateCheck" -> when (storedValue.lowercase()) {
            "usually", "always", "常に確認する" -> "常に確認する"
            "wifi", "wi-fi回線のみ" -> "Wi-Fi回線のみ"
            "none", "利用しない" -> "利用しない"
            else -> "なし"
        }
        "commonImageCache", "commonCatalogImageCache", "commonThreadCache" -> when (storedValue) {
            "32" -> "32MB"
            "64" -> "64MB"
            "128" -> "128MB"
            "256" -> "256MB"
            "512" -> "512MB"
            "1024" -> "1GB"
            "2048" -> "2GB"
            "131072" -> "無制限"
            else -> storedValue
        }
        "dummyImageCacheLocation", "dummyCatalogImageCacheLocation" -> when (storedValue.lowercase()) {
            "internal" -> "内部ストレージ"
            "sdcard" -> "外部SDカード"
            "device" -> "端末ストレージ"
            else -> storedValue
        }
        "threadHeaderSoudaneDisplay" -> when (storedValue.lowercase()) {
            "show" -> "通常"
            "show|right" -> "通常(右寄せ)"
            "simple" -> "シンプル"
            "simple|right" -> "シンプル(右寄せ)"
            "nonzero" -> TOSHIAKI_SAIDANE_NONZERO_LABEL
            "nonzero|right" -> TOSHIAKI_SAIDANE_NONZERO_RIGHT_LABEL
            "hide", "none" -> "非表示"
            else -> storedValue
        }
        "threadUpsThumbMethod" -> when (storedValue.lowercase()) {
            "none" -> "表示しない"
            "load" -> "表示する"
            "preload" -> "表示する(先読み)"
            "wifi" -> "Wi-Fi回線のみ先読み"
            else -> storedValue
        }
        TOSHIAKI_VIEWER_VIDEO_END_KEY -> toshiakiViewerVideoEndLabel(storedValue)
        "viewerPreloadMode" -> when (storedValue.lowercase()) {
            "usually", "always", "常に利用する" -> "常に利用する"
            "wifi", "wi-fi回線のみ" -> "Wi-Fi回線のみ"
            "none", "off", "利用しない" -> "利用しない"
            else -> storedValue
        }
        HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY -> HighQualityThumbnailMode.fromStored(storedValue).label
        PHOTO_SAVE_PLACE_PREFERENCE_KEY -> PhotoSavePlace.of(storedValue).label
        TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY -> QuickReplyUnsent.of(storedValue).label
        "delayFewReplies" -> storedValue.filter(Char::isDigit).let {
            if (it == "0") "0（ソートしない）" else it.ifBlank { storedValue }
        }
        "commonPrivacyAlpha" -> storedValue.filter(Char::isDigit).takeIf(String::isNotEmpty)
            ?.let { "$it%" } ?: storedValue
        "catalogGridViewTitleLength", "catalogListViewTitleLength",
        "catalogGridViewTitleFontSize", "catalogListViewTitleFontSize",
        "catalogGridViewPortraitClmNum", "catalogGridViewLandscapeClmNum",
        "catalogListViewLineNum", "autoScrollPixel", "autoScrollSpeed",
        "threadFontSize", "threadThumbSize", "threadUpsThumbSize", "threadHeaderFontSize", "threadTitleFontSize", "threadPostSpacing",
        "threadExtractSoudaneNum", "threadExtractQuoteNum", "threadImageNgPhashThreshold",
        "galleryGridViewPortraitClmNum", "galleryGridViewLandscapeClmNum" ->
            storedValue.filter(Char::isDigit).ifBlank { storedValue }
        "catalogThreadSize" -> storedValue.filter(Char::isDigit).takeIf(String::isNotEmpty)
            ?.let { "${it}スレ" } ?: storedValue
        "catalogTitleLength" -> storedValue.filter(Char::isDigit).takeIf(String::isNotEmpty)
            ?.let { "${it}文字" } ?: storedValue
        else -> storedValue
    }

internal fun toshiakiPreferenceSummaryValue(preferenceKey: String, storedValue: String): String {
    val displayed = toshiakiPreferenceDisplayValue(preferenceKey, storedValue)
    val numeric = storedValue.filter(Char::isDigit).ifBlank {
        displayed.filter(Char::isDigit)
    }
    return when (preferenceKey) {
        TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY -> displayed
        TOSHIAKI_TAB_SELECTOR_SCALE_KEY -> displayed
        CatalogListPictureScale.KEY -> displayed
        "designTheme" -> when (displayed) {
            "モノクロ" -> "モノクローム"
            "ブルー" -> "アオいいよね"
            "ピンク" -> "ピンクは○○"
            else -> displayed
        }
        "designTabSelectorLocation" -> when (displayed) {
            "ツールバーと二段で表示" -> "ツールバーの上"
            "ツールバーの上に重ねる" -> "ツールバーに重ねる"
            else -> displayed
        }
        "commonImageCache", "commonCatalogImageCache", "commonThreadCache" -> when {
            storedValue == "無制限" || storedValue == "131072" -> "131072MB"
            storedValue == "1GB" -> "1024MB"
            storedValue == "2GB" -> "2048MB"
            numeric.isNotEmpty() -> "${numeric}MB"
            else -> displayed
        }
        "networkImageParallel" -> numeric.takeIf(String::isNotEmpty)?.let { if (it == "11") "1本" else "${it}本" } ?: displayed
        "delayFewReplies" -> numeric.takeIf(String::isNotEmpty)?.let { "${it}レス以上" } ?: displayed
        "commonPrivacyAlpha" -> numeric.takeIf(String::isNotEmpty)?.let { "$it%" } ?: displayed
        "catalogGridViewTitleLength", "catalogListViewTitleLength", "catalogTitleLength" ->
            numeric.takeIf(String::isNotEmpty)?.let { "${it}文字" } ?: displayed
        "catalogGridViewTitleFontSize", "catalogListViewTitleFontSize", "threadFontSize", "threadHeaderFontSize", "threadTitleFontSize" ->
            numeric.takeIf(String::isNotEmpty)?.let { "${it}sp" } ?: displayed
        "threadPostSpacing" -> numeric.takeIf(String::isNotEmpty)?.let { "${it}dp" } ?: displayed
        "catalogGridViewPortraitClmNum", "catalogGridViewLandscapeClmNum",
        "galleryGridViewPortraitClmNum", "galleryGridViewLandscapeClmNum" ->
            numeric.takeIf(String::isNotEmpty)?.let { "${it}列" } ?: displayed
        "catalogListViewLineNum" -> numeric.takeIf(String::isNotEmpty)?.let { "${it}行" } ?: displayed
        "catalogThreadSize" -> numeric.takeIf(String::isNotEmpty)?.let { "${it}スレ" } ?: displayed
        "autoScrollPixel" -> numeric.takeIf(String::isNotEmpty)?.let { "${it}px" } ?: displayed
        "autoScrollSpeed" -> numeric.takeIf(String::isNotEmpty)?.let { "${it}ミリ秒" } ?: displayed
        "threadThumbSize", "threadUpsThumbSize" ->
            numeric.takeIf(String::isNotEmpty)?.let { "${it}dp" } ?: displayed
        "threadExtractSoudaneNum", "threadExtractQuoteNum" ->
            numeric.takeIf(String::isNotEmpty)?.let { "${it}件" } ?: displayed
        else -> displayed
    }
}

internal fun toshiakiBooleanPreferenceSummary(preferenceKey: String): String = when (preferenceKey) {
    "catalogReloadScrollTop" ->
        "通信に成功した更新の後だけ先頭へ戻り、キャッシュ表示時は位置を保ちます"
    "catalogAppendDropped" ->
        "今回のリロードで消えたスレをカタログの末尾に継ぎ足します"
    else -> toshiakiParityControlSummary(preferenceKey).orEmpty()
}

internal fun validateCompatPtmtCheck(check: String): String? = when {
    check.isBlank() -> "決意が不足しています"
    check != "後悔しません" -> "決意に誤字があります"
    else -> null
}

internal fun validateCompatPtmtValue(value: String, check: String): String? {
    if (value.any { it.code <= 31 || it.code >= 127 }) {
        return "半角英数字記号以外の文字が使われています"
    }
    return validateCompatPtmtCheck(check)
}

internal fun toshiakiPtmtMutationNotice(existingValue: String?, requestedValue: String): String = when {
    existingValue != null && existingValue == requestedValue -> "変更はありません"
    requestedValue.isBlank() -> "削除しました"
    else -> "変更しました"
}

// (L59) The reference's 200,261,632ms (about 2.3 days) is its intended 400 days overflowed
// as an Int; a hand-entered ptmt lasts the 400 days meant.
internal const val TOSHIAKI_PTMT_COOKIE_LIFETIME_MILLIS = 400L * 24 * 60 * 60 * 1000

/** Every `ptmt` cookie of 2chan.net the jar holds: one for the whole site and one for a single host can both be there. */
internal suspend fun ptmtCookies(repository: CookieRepository?): List<com.valoser.futacha.shared.network.StoredCookie> =
    repository?.listCookies().orEmpty().filter { it.name == "ptmt" && it.domain.trimStart('.').endsWith("2chan.net") }

/**
 * Makes [value] the one ptmt every host of the site is sent (a blank one takes every one away), and says what was done.
 * One kept for a single host went on being sent beside the new one, and the board could read the old.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun changeCompatPtmt(repository: CookieRepository?, value: String, nowMillis: Long): String {
    fun ofTheSite(cookie: com.valoser.futacha.shared.network.StoredCookie) = cookie.domain.trimStart('.') == "2chan.net" && cookie.path == "/"
    val stored = ptmtCookies(repository)
    val asAsked = value.isNotBlank() && stored.isNotEmpty() && stored.all { it.value == value }
    if (asAsked) return toshiakiPtmtMutationNotice(value, value)
    // The new one first: a failure leaves one that is sent, and the rest go only after it reached the disk.
    if (value.isNotBlank() && repository != null) saveCompatPtmtCookie(repository, value, nowMillis)
    stored.filterNot { value.isNotBlank() && ofTheSite(it) }.forEach { repository?.deleteCookie(it.domain, it.path, it.name) }
    return toshiakiPtmtMutationNotice(null, value)
}

/** Stores the ptmt the person typed; fails when it does not reach the disk (the editor then says so and stays open). */
internal suspend fun saveCompatPtmtCookie(repository: CookieRepository, value: String, nowMillis: Long) {
    repository.setCookieAsAsked(
        requestUrl = "https://www.2chan.net/",
        name = "ptmt",
        value = value,
        domain = "2chan.net",
        expiresAtMillis = nowMillis + TOSHIAKI_PTMT_COOKIE_LIFETIME_MILLIS
    )
}

internal fun String.toshiakiSettingsTitle(): String = when (this) {
    "privacy" -> "プライバシー表示"
    "ai" -> "AI・補助機能"
    "design" -> "デザイン"
    "control" -> "コントロール"
    "storage" -> "ストレージ"
    "background" -> "バックグラウンド"
    "network" -> "ネットワーク"
    "image_search" -> "画像検索"
    "catalog" -> "カタログ設定"
    "thread" -> "スレッド設定"
    "viewer" -> "画像ビューア設定"
    "media" -> "メディア機能"
    "ptmt" -> "ptmtクッキーの編集"
    else -> "設定"
}

internal fun String.toshiakiSettingsEntries(): List<ToshiakiSettingEntry> = when (this) {
    "design" -> listOf(
        ToshiakiSettingEntry("カラーテーマ", "デフォルト", preferenceKey = "designTheme"),
        ToshiakiSettingEntry("文字色", "自動", preferenceKey = "designTextColor"),
        ToshiakiSettingEntry("ナビゲーションバー背景色", "OFF", preferenceKey = "designNavigationBar"),
        ToshiakiSettingEntry("ローディング", "デフォルト", preferenceKey = "designLoading"),
        ToshiakiSettingEntry("カスタムフォント", "未選択", preferenceKey = "dummyCustomFont"),
        ToshiakiSettingEntry("表示位置", "ツールバーと二段で表示", preferenceKey = "designTabSelectorLocation"),
        ToshiakiSettingEntry("最初から表示する", "OFF", preferenceKey = "designTabSelectorOpened"),
        ToshiakiSettingEntry("タブの大きさ", "標準", preferenceKey = TOSHIAKI_TAB_SELECTOR_SCALE_KEY)
    )
    "control" -> listOf(
        ToshiakiSettingEntry("ボリュームキー", "何もしない", preferenceKey = "controlCatalogVolumeKey"),
        ToshiakiSettingEntry("ロングタップ", "選択メニュー", preferenceKey = "controlCatalogLongTap"),
        ToshiakiSettingEntry("レスのタップ操作", "従来の操作", preferenceKey = "controlPostTapBehavior"),
        ToshiakiSettingEntry("ボリュームキー", "何もしない", preferenceKey = "controlThreadVolumeKey"),
        ToshiakiSettingEntry("タッチスクロール", "OFF", preferenceKey = "controlTouchScroll"),
        ToshiakiSettingEntry("レスをタッチしてドロワー", "OFF", preferenceKey = "controlTouchOpenDrawer"),
        ToshiakiSettingEntry("スレッドを閉じたら前画面に戻る", "OFF", preferenceKey = "controlThreadCloseBack"),
        ToshiakiSettingEntry("タブを閉じた時の通知", "7000", preferenceKey = "controlCloseToastDuration"),
        ToshiakiSettingEntry("タブ一覧のロングタップ", "選択メニュー", preferenceKey = "controlTabSelectorLongTap"),
        ToshiakiSettingEntry("送信時の確認", "ON", preferenceKey = "controlPostConfirm"),
        ToshiakiSettingEntry("板名の誤投稿確認", "OFF", preferenceKey = "controlPostDestinationConfirm"),
        ToshiakiSettingEntry("下にスワイプして閉じる", "ON", preferenceKey = "controlViewerSwipeClose"),
        ToshiakiSettingEntry("左端からのスワイプで戻る", "OFF", preferenceKey = TOSHIAKI_THREAD_EDGE_SWIPE_BACK_KEY),
        ToshiakiSettingEntry("画像ビューアのダブルタップで拡大", "OFF", preferenceKey = TOSHIAKI_VIEWER_DOUBLE_TAP_ZOOM_KEY)
    )
    "storage" -> listOf(
        ToshiakiSettingEntry("保存ファイル", "未設定時：保存時にフォルダを選択", preferenceKey = "dummyDownloadDir"),
        ToshiakiSettingEntry("手書きファイル", "未設定時: 一時保存。残す場合は保存先を設定", preferenceKey = "dummyDrawingDir"),
        ToshiakiSettingEntry("画像・動画の保存先", PhotoSavePlace.ASK.label, preferenceKey = PHOTO_SAVE_PLACE_PREFERENCE_KEY),
        ToshiakiSettingEntry("画像キャッシュ上限", "512MB", preferenceKey = "commonImageCache"),
        ToshiakiSettingEntry("画像キャッシュの保存先", "端末ストレージ", preferenceKey = "dummyImageCacheLocation"),
        ToshiakiSettingEntry("画像キャッシュのクリア", "使用量を計算中", preferenceKey = "dummyImageCacheClear"),
        ToshiakiSettingEntry("カタログ画像キャッシュ上限", "128MB", preferenceKey = "commonCatalogImageCache"),
        ToshiakiSettingEntry(
            "カタログ画像キャッシュの保存先",
            "端末ストレージ",
            preferenceKey = "dummyCatalogImageCacheLocation"
        ),
        ToshiakiSettingEntry("スレッドキャッシュ上限", "32MB", preferenceKey = "commonThreadCache"),
        ToshiakiSettingEntry("スレッドキャッシュのクリア", "使用量を計算中", preferenceKey = "dummyThreadCacheClear"),
        ToshiakiSettingEntry("その他のクリア", "添付・一時ファイル", preferenceKey = "dummyAttachFileClear")
    )
    "background" -> listOf(
        ToshiakiSettingEntry("スレッドの生存確認", "利用しない", preferenceKey = "backgroundThreadExistCheck"),
        ToshiakiSettingEntry("スレッドの更新確認", "利用しない", preferenceKey = "backgroundThreadUpdateCheck")
    )
    "network" -> listOf(
        ToshiakiSettingEntry("通信の軽量化", "OFF", preferenceKey = TOSHIAKI_CACHE_ENABLED_KEY),
        ToshiakiSettingEntry("キャッシュサーバー接続先", "板ごとのinqueuet.com endpoint", preferenceKey = TOSHIAKI_CACHE_BASE_URL_KEY),
        ToshiakiSettingEntry("ステータス", " - ", preferenceKey = TOSHIAKI_CACHE_STATUS_KEY),
        ToshiakiSettingEntry("画像の同時取得数", "6本(既定)", preferenceKey = "networkImageParallel"),
        ToshiakiSettingEntry(
            "画像取得数の説明",
            "減らすと1枚あたりの読み込みは速くなりますが、画面全体が出そろうまでは遅くなります。回線が細い場合は少なめが有利なことがあります。",
            preferenceKey = "dummyImageParallelNote",
            enabled = false
        ),
        ToshiakiSettingEntry(
            "サムネイルの高画質表示",
            HighQualityThumbnailMode.DEFAULT.label,
            preferenceKey = HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY
        ),
        ToshiakiSettingEntry(
            "高画質表示の説明",
            "サムネイル画像は最大250pxのため、サムネイルサイズやカタログの列数を大きくするほど粗く見えます。" +
                "高画質表示では、サムネイルを大きく引き伸ばす場合に元画像を表示サイズへ縮小して使います。" +
                "「取得済みの元画像のみ」は画像ビューアや保存で取得済みの元画像だけを使うため、通信量は増えません。" +
                "元画像を取得する設定では、スレッドでファイルサイズが4MB以下と分かる画像だけを、画面に表示した分だけ取得します" +
                "（カタログはサイズが分からないため、取得済みの元画像だけを使います）。" +
                "あいもげはファイルサイズを知らせないため、Wi-Fiなど従量制でない回線の時だけ、4MBまで取得します。動画はサムネイルのままです。",
            preferenceKey = "dummyThumbHighQualityNote",
            enabled = false
        ),
        ToshiakiSettingEntry(
            "サムネイルのGIFを動かす",
            "ON",
            preferenceKey = com.valoser.futacha.shared.ui.image.THUMBNAIL_GIF_ANIMATION_PREFERENCE_KEY
        ),
        ToshiakiSettingEntry(
            "GIFを動かす設定の説明",
            "高画質表示で元画像を使うサムネイルのうち、動くGIFをスレッドとカタログで動かします。" +
                "画面に出ている分だけ動かし、画面外とアプリが裏にある間は止めます。全モード共通の設定です。",
            preferenceKey = "dummyThumbAnimateGifNote",
            enabled = false
        )
    )
    "image_search" -> listOf(
        ToshiakiSettingEntry("", TOSHIAKI_IMAGE_SEARCH_DESCRIPTION, enabled = false, preferenceKey = "imageSearchDescription")
    ) + ToshiakiImageSearchTarget.entries.map {
        ToshiakiSettingEntry(it.label, "未選択", preferenceKey = "customSearchUriMulti.${it.id}")
    }
    "catalog" -> listOf(
        ToshiakiSettingEntry("スクロール更新", "ON", preferenceKey = "catalogPullToRefresh"),
        ToshiakiSettingEntry("高速スクロールバー", "OFF", preferenceKey = "catalogFastScroll"),
        ToshiakiSettingEntry("レス数で優先ソート", "0レス以上", preferenceKey = "delayFewReplies"),
        // reference app seeds catalogThumbCrop=false. The user can opt into
        // ImageView.ScaleType.CENTER_CROP with this switch.
        ToshiakiSettingEntry(
            "画像のトリミング表示",
            if (ToshiakiCatalogVisualContract.defaultThumbnailCrop) "ON" else "OFF",
            preferenceKey = "catalogThumbCrop"
        ),
        ToshiakiSettingEntry("低画質サムネイル", "OFF", preferenceKey = "catalogEco"),
        ToshiakiSettingEntry("携帯回線時に低画質", "OFF", preferenceKey = "catalogMobileEco"),
        ToshiakiSettingEntry("プライバシー透明度", "20%", preferenceKey = "commonPrivacyAlpha"),
        ToshiakiSettingEntry("画像NGの判定中を表示", "ON", preferenceKey = TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY),
        ToshiakiSettingEntry("画像の上にレス数を重ねる", "ON", preferenceKey = "catalogGridViewResCountOnThumb"),
        ToshiakiSettingEntry("タイトルの長さ", "4文字", preferenceKey = "catalogGridViewTitleLength"),
        ToshiakiSettingEntry("フォントサイズ", "14sp", preferenceKey = "catalogGridViewTitleFontSize"),
        ToshiakiSettingEntry("縦持ちの列数", "5列", preferenceKey = "catalogGridViewPortraitClmNum"),
        ToshiakiSettingEntry("横持ちの列数", "7列", preferenceKey = "catalogGridViewLandscapeClmNum"),
        ToshiakiSettingEntry("タイトルの長さ", "4文字", preferenceKey = "catalogListViewTitleLength"),
        ToshiakiSettingEntry("フォントサイズ", "14sp", preferenceKey = "catalogListViewTitleFontSize"),
        ToshiakiSettingEntry("長辺の列数", "7行", preferenceKey = "catalogListViewLineNum"),
        ToshiakiSettingEntry("画像の大きさ", "標準", preferenceKey = CatalogListPictureScale.KEY),
        ToshiakiSettingEntry("カタログを開いた時リロードを行う", "OFF", preferenceKey = "catalogOpenWithReload"),
        ToshiakiSettingEntry("板一覧から開いた時だけ更新して先頭へ", "OFF", preferenceKey = TOSHIAKI_CATALOG_ENTRY_REFRESH_KEY),
        ToshiakiSettingEntry("スレッドを開いた時に更新", "ON", preferenceKey = "catalogThreadOpenWithReload"),
        ToshiakiSettingEntry("新着レス数（+N）を表示", "ON", preferenceKey = FUTACHA_CATALOG_NEW_REPLIES_BADGE_KEY),
        ToshiakiSettingEntry("既読のスレに色を付ける", "OFF", preferenceKey = FUTACHA_CATALOG_READ_COLOR_KEY),
        ToshiakiSettingEntry(
            "リロード後に先頭へ戻る",
            "OFF",
            preferenceKey = "catalogReloadScrollTop"
        ),
        ToshiakiSettingEntry("スレッド数", "300スレ", preferenceKey = "catalogThreadSize"),
        ToshiakiSettingEntry("スレ落ち・隔離判定を行う", "OFF", preferenceKey = "catalogFindThreadDeleted"),
        ToshiakiSettingEntry(
            "消えたスレを末尾に表示",
            "OFF",
            preferenceKey = "catalogAppendDropped"
        ),
        ToshiakiSettingEntry("スレッド文", "20文字", preferenceKey = "catalogTitleLength")
    )
    "thread" -> listOf(
        ToshiakiSettingEntry("レスの表示形式", "通常表示", preferenceKey = TOSHIAKI_THREAD_DISPLAY_MODE_KEY),
        ToshiakiSettingEntry("スクロール更新", "ON", preferenceKey = "threadPullToRefresh"),
        ToshiakiSettingEntry("高速スクロールバー", "OFF", preferenceKey = "threadFastScroll"),
        ToshiakiSettingEntry("オートスクロール量", "5px", preferenceKey = "autoScrollPixel"),
        ToshiakiSettingEntry("オートスクロール速度", "50ミリ秒", preferenceKey = "autoScrollSpeed"),
        ToshiakiSettingEntry("NG機能", "ON", preferenceKey = "threadNg"),
        ToshiakiSettingEntry("デフォルトの名前と題名を非表示", "OFF", preferenceKey = "threadHideDefaultNameAndSubject"),
        ToshiakiSettingEntry("返信レス数の簡易表示", "OFF", preferenceKey = "threadHeaderQuoteSimple"),
        ToshiakiSettingEntry("そうだねの表示方法", "通常", preferenceKey = "threadHeaderSoudaneDisplay"),
        ToshiakiSettingEntry("削除されたレスを表示", "OFF", preferenceKey = "threadAdminDeleteShow"),
        ToshiakiSettingEntry("プライバシー透明度", "20%", preferenceKey = "commonPrivacyAlpha"),
        ToshiakiSettingEntry("プライバシーのぼかし", ToshiakiPrivacyBlur.FOLLOW.label, preferenceKey = TOSHIAKI_PRIVACY_BLUR_KEY),
        ToshiakiSettingEntry("フォントサイズ", "14sp", preferenceKey = "threadFontSize"),
        ToshiakiSettingEntry("レスの見出しの文字サイズ", "標準", preferenceKey = "threadHeaderFontSize"),
        ToshiakiSettingEntry("スレッドのタイトルの文字サイズ", "標準", preferenceKey = "threadTitleFontSize"),
        ToshiakiSettingEntry("レス間の余白", "標準", preferenceKey = "threadPostSpacing"),
        ToshiakiSettingEntry("レスを押した時に色を付ける", "ON", preferenceKey = TOSHIAKI_THREAD_PRESS_HIGHLIGHT_KEY),
        ToshiakiSettingEntry("自分の書き込みに左の線を引く", "OFF", preferenceKey = TOSHIAKI_THREAD_OWN_POST_LINE_KEY),
        ToshiakiSettingEntry("サムネイルサイズ", "250dp", preferenceKey = "threadThumbSize"),
        ToshiakiSettingEntry("あぷ小のサムネイルサイズ", "250dp", preferenceKey = "threadUpsThumbSize"),
        ToshiakiSettingEntry(
            "あぷ小のサムネイルの読み込み",
            TOSHIAKI_DEFAULT_APU_SMALL_THUMB_METHOD,
            preferenceKey = "threadUpsThumbMethod"
        ),
        ToshiakiSettingEntry("レスメニューの大きさ", "標準", preferenceKey = TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY),
        ToshiakiSettingEntry("そうだねが多いレス", "3件", preferenceKey = "threadExtractSoudaneNum"),
        ToshiakiSettingEntry("返信が多いレス", "3件", preferenceKey = "threadExtractQuoteNum")
    )
    "viewer" -> listOf(
        ToshiakiSettingEntry("縦持ちの列数", "5列", preferenceKey = "galleryGridViewPortraitClmNum"),
        ToshiakiSettingEntry("横持ちの列数", "7列", preferenceKey = "galleryGridViewLandscapeClmNum"),
        ToshiakiSettingEntry("前後の画像を先読みする", "常に利用する", preferenceKey = "viewerPreloadMode"),
        ToshiakiSettingEntry("タップでツールバーを表示／非表示", "ON", preferenceKey = TOSHIAKI_VIEWER_TAP_TOOLBAR_KEY),
        ToshiakiSettingEntry("動画の操作パネルを自動で隠す", "OFF", preferenceKey = TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_KEY),
        ToshiakiSettingEntry("動画の自動再生", "OFF", preferenceKey = TOSHIAKI_VIEWER_VIDEO_AUTO_PLAY_KEY),
        ToshiakiSettingEntry("動画を最後まで再生したら", TOSHIAKI_VIEWER_VIDEO_END_DEFAULT_LABEL, preferenceKey = TOSHIAKI_VIEWER_VIDEO_END_KEY)
    )
    "ptmt" -> listOf(ToshiakiSettingEntry("ptmt値", "値は表示・ログ送信しません"), ToshiakiSettingEntry("誤操作防止", "「後悔しません」の入力が必要"))
    else -> emptyList()
}

private fun List<ToshiakiSettingEntry>.toshiakiKeys(vararg keys: String): List<ToshiakiSettingEntry> =
    keys.mapNotNull { key -> firstOrNull { it.preferenceKey == key } }

/**
 * The original app uses PreferenceCategory headings inside each secondary
 * screen.  Keep those headings and their order even though the implementation
 * is Compose-based.  Extra Futacha-only switches are deliberately placed in a
 * separate section so the sample-compatible surface is not silently changed.
 */
internal fun toshiakiSettingsGroups(path: String, modernPresentation: Boolean = false): List<Pair<String, List<ToshiakiSettingEntry>>> {
    val entries = path.toshiakiSettingsEntries().filterNot {
        (!modernPresentation && it.preferenceKey in FUTACHA_ONLY_CATALOG_KEYS) || modernPresentation && (
            (path == "design" && it.preferenceKey in setOf("designTheme", "designTextColor", "designNavigationBar")) ||
                (path == "thread" && it.preferenceKey == TOSHIAKI_THREAD_DISPLAY_MODE_KEY) ||
                // ふたちゃ's catalog has no such label.
                (path == "catalog" && it.preferenceKey == TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY)
            )
    }.map {
        // ふたちゃ blurs only once asked to: its privacy mode darkened alone before the setting worked there.
        if (modernPresentation && it.preferenceKey == TOSHIAKI_PRIVACY_BLUR_KEY) it.copy(summary = ToshiakiPrivacyBlur.OFF.label) else it
    }
    return when (path) {
        "media", "ai", "privacy" -> emptyList()
        "design" -> listOf(
            "スタイル" to entries.toshiakiKeys(
                "designTheme", "designNavigationBar", "designLoading", "dummyCustomFont"
            ),
            "タブ一覧" to entries.toshiakiKeys(
                "designTabSelectorLocation", "designTabSelectorOpened", TOSHIAKI_TAB_SELECTOR_SCALE_KEY
            ),
            "ふたちゃ拡張" to entries.toshiakiKeys("designTextColor")
        ).filter { it.second.isNotEmpty() }
        "control" -> listOf(
            "カタログ画面" to entries.toshiakiKeys("controlCatalogVolumeKey", "controlCatalogLongTap"),
            "スレッド画面" to entries.toshiakiKeys(
                "controlPostTapBehavior", "controlThreadVolumeKey", "controlTouchScroll", "controlTouchOpenDrawer",
                "controlThreadCloseBack"
            ),
            "ツールバー" to entries.toshiakiKeys("controlTabSelectorLongTap"),
            "書き込み画面" to entries.toshiakiKeys("controlPostConfirm"),
            "画面ビューア" to entries.toshiakiKeys("controlViewerSwipeClose"),
            "ふたちゃ拡張" to entries.toshiakiKeys(
                "controlCloseToastDuration", "controlPostDestinationConfirm",
                TOSHIAKI_THREAD_EDGE_SWIPE_BACK_KEY, TOSHIAKI_VIEWER_DOUBLE_TAP_ZOOM_KEY
            )
        ).filter { it.second.isNotEmpty() }
        "storage" -> listOf(
            "保存先" to entries.toshiakiKeys("dummyDownloadDir", "dummyDrawingDir", PHOTO_SAVE_PLACE_PREFERENCE_KEY),
            "キャッシュ" to entries.toshiakiKeys(
                "commonImageCache", "dummyImageCacheLocation", "dummyImageCacheClear",
                "commonCatalogImageCache", "dummyCatalogImageCacheLocation",
                "commonThreadCache", "dummyThreadCacheClear", "dummyAttachFileClear"
            )
        )
        "background" -> listOf("スレッド関連" to entries)
        "network" -> listOf(
            "キャッシュサーバー機能" to entries.toshiakiKeys(TOSHIAKI_CACHE_ENABLED_KEY, TOSHIAKI_CACHE_STATUS_KEY),
            "画像の取得" to entries.toshiakiKeys(
                "networkImageParallel", "dummyImageParallelNote",
                HIGH_QUALITY_THUMBNAIL_PREFERENCE_KEY, "dummyThumbHighQualityNote",
                com.valoser.futacha.shared.ui.image.THUMBNAIL_GIF_ANIMATION_PREFERENCE_KEY, "dummyThumbAnimateGifNote"
            ),
            "ふたちゃ拡張" to entries.toshiakiKeys(TOSHIAKI_CACHE_BASE_URL_KEY)
        ).filter { it.second.isNotEmpty() }
        "image_search" -> listOf("長押しメニューに出す検索先" to entries)
        "catalog" -> listOf(
            "全般" to entries.toshiakiKeys("catalogPullToRefresh", "catalogFastScroll", "delayFewReplies"),
            "画面表示" to entries.toshiakiKeys(
                "catalogThumbCrop", "catalogEco", "catalogMobileEco", "commonPrivacyAlpha"
            ),
            "グリッドビュー" to entries.toshiakiKeys(
                "catalogGridViewResCountOnThumb", "catalogGridViewTitleLength",
                "catalogGridViewTitleFontSize", "catalogGridViewPortraitClmNum",
                "catalogGridViewLandscapeClmNum"
            ),
            "リストビュー" to entries.toshiakiKeys(
                "catalogListViewTitleLength", "catalogListViewTitleFontSize", "catalogListViewLineNum", CatalogListPictureScale.KEY
            ),
            "読み込み" to entries.toshiakiKeys(
                "catalogOpenWithReload", TOSHIAKI_CATALOG_ENTRY_REFRESH_KEY, "catalogThreadOpenWithReload", "catalogReloadScrollTop", "catalogThreadSize",
                "catalogFindThreadDeleted", "catalogAppendDropped", "catalogTitleLength"
            ),
            // Each mode's own additions: ふたちゃ's two (may 1449174385), としあき(仮)'s label.
            "ふたちゃ拡張" to entries.toshiakiKeys(TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY, FUTACHA_CATALOG_NEW_REPLIES_BADGE_KEY, FUTACHA_CATALOG_READ_COLOR_KEY)
        ).filter { it.second.isNotEmpty() }
        "thread" -> listOf(
            "全般" to entries.toshiakiKeys(
                "threadPullToRefresh", "threadFastScroll", "autoScrollPixel", "autoScrollSpeed", "threadNg"
            ),
            "画面表示" to entries.toshiakiKeys(
                TOSHIAKI_THREAD_DISPLAY_MODE_KEY, "threadHideDefaultNameAndSubject", "threadHeaderQuoteSimple", "threadHeaderSoudaneDisplay",
                "threadAdminDeleteShow", "commonPrivacyAlpha", TOSHIAKI_PRIVACY_BLUR_KEY, "threadFontSize", "threadHeaderFontSize", "threadTitleFontSize", "threadPostSpacing", TOSHIAKI_THREAD_PRESS_HIGHLIGHT_KEY, TOSHIAKI_THREAD_OWN_POST_LINE_KEY, "threadThumbSize",
                "threadUpsThumbSize", "threadUpsThumbMethod", TOSHIAKI_THREAD_CONTEXT_MENU_SCALE_KEY
            ),
            "抽出する閾値" to entries.toshiakiKeys("threadExtractSoudaneNum", "threadExtractQuoteNum")
        ).filter { it.second.isNotEmpty() }
        "viewer" -> listOf(
            "一覧" to entries.toshiakiKeys("galleryGridViewPortraitClmNum", "galleryGridViewLandscapeClmNum"),
            "閲覧" to entries.toshiakiKeys(
                "viewerPreloadMode", TOSHIAKI_VIEWER_TAP_TOOLBAR_KEY,
                TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_KEY, TOSHIAKI_VIEWER_VIDEO_AUTO_PLAY_KEY, TOSHIAKI_VIEWER_VIDEO_END_KEY
            )
        )
        "ptmt" -> listOf("ptmtクッキー" to entries)
        else -> listOf(path.toshiakiSettingsTitle() to entries)
    }
}

internal fun toshiakiIsBooleanPreference(path: String, entry: ToshiakiSettingEntry): Boolean =
    entry.preferenceKey in setOf(
        "designNavigationBar", "designTabSelectorOpened",
        "controlTouchScroll", "controlTouchOpenDrawer", "controlThreadCloseBack",
        "controlPostConfirm", "controlViewerSwipeClose", "controlPostDestinationConfirm",
        TOSHIAKI_THREAD_EDGE_SWIPE_BACK_KEY, TOSHIAKI_VIEWER_DOUBLE_TAP_ZOOM_KEY,
        "catalogPullToRefresh", "catalogFastScroll", "catalogThumbCrop", "catalogEco",
        "catalogMobileEco", "catalogGridViewResCountOnThumb", "catalogOpenWithReload", TOSHIAKI_CATALOG_ENTRY_REFRESH_KEY, "catalogThreadOpenWithReload",
        "catalogReloadScrollTop", "catalogFindThreadDeleted", "catalogAppendDropped",
        TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY, FUTACHA_CATALOG_NEW_REPLIES_BADGE_KEY, FUTACHA_CATALOG_READ_COLOR_KEY,
        "threadPullToRefresh", "threadFastScroll", "threadNg",
        "threadHideDefaultNameAndSubject", "threadHeaderQuoteSimple",
        "viewerWebMSwitchMp4", TOSHIAKI_VIEWER_TAP_TOOLBAR_KEY,
        TOSHIAKI_VIEWER_VIDEO_AUTO_HIDE_KEY, TOSHIAKI_VIEWER_VIDEO_AUTO_PLAY_KEY
    ) || (path == "control" && entry.preferenceKey in TOSHIAKI_PARITY_CONTROL_BOOLEAN_KEYS) ||
        (path == "network" && entry.preferenceKey == TOSHIAKI_CACHE_ENABLED_KEY) ||
        (path == "root" && entry.preferenceKey == "archiveReportEnabled")

/**
 * Projects the already-loaded compatibility preference snapshot into one
 * settings page.  The compatibility root waits for this snapshot before it
 * exposes any destination, so using it synchronously avoids a late series of
 * per-row reads overwriting a switch the user has just changed on slower iOS
 * storage.  Legacy title keys remain readable for existing installations.
 */
internal fun toshiakiSettingsSavedValues(
    path: String,
    groups: List<Pair<String, List<ToshiakiSettingEntry>>>,
    preferences: Map<String, String>
): Map<String, String> = buildMap {
    groups.flatMap { it.second }.forEach { entry ->
        val value = preferences[classicPreferenceStorageKey(path, entry.preferenceKey)]
            ?: preferences["compat.$path.${entry.title}"]
            ?: if (entry.preferenceKey == "commonPrivacyAlpha") {
                preferences["compat.catalog.プライバシー透明度"]
                    ?: preferences["compat.thread.プライバシー透明度"]
            } else {
                null
            }
        value?.let { put(entry.preferenceKey, it) }
    }
}


internal const val TOSHIAKI_COOKIE_REACQUIRE_KEY = "cookieReacquire"
internal const val TOSHIAKI_COOKIE_REACQUIRE_TEXT =
    "ふたばのCookie（posttime・cxylなど）を消し、次の通信で取り直します。書き込めない時などに使います。\n\n" +
        "手入力したptmtは残します。\n※再取得すると、一定時間の書き込み制限がかかる場合があります"

/**
 * としあき(仮)の「クッキーの再取得」：ふたば（2chan.net とその下）のCookieを、手入力のptmtを除いて消す。
 * 次の板・スレ・フォームの取得でサーバーから取り直す。他のサイトのCookieは消さない。返り値は消した数。
 */
internal suspend fun toshiakiReacquireFutabaCookies(repository: CookieRepository): Int {
    val targets = repository.listCookies().filter { cookie ->
        val host = cookie.domain.trim().trimStart('.').lowercase()
        (host == "2chan.net" || host.endsWith(".2chan.net")) && cookie.name != "ptmt"
    }
    repository.commitEvenOnFailure {
        targets.forEach { repository.deleteCookie(it.domain, it.path, it.name) }
    }
    return targets.size
}

internal const val TOSHIAKI_AIMOGE_CALENDAR_KEY = "aimogeEventCalendar"

internal const val TOSHIAKI_AIMOGE_ANNOUNCEMENTS_KEY = "aimogeAnnouncements"

private val toshiakiAimogeBoardRows = setOf(TOSHIAKI_AIMOGE_CALENDAR_KEY, TOSHIAKI_AIMOGE_ANNOUNCEMENTS_KEY)

/** The settings without the rows of あいもげ's own pages: shown only once an あいもげ board is registered. */
internal fun toshiakiWithoutAimogeBoardRows(
    groups: List<Pair<String, List<ToshiakiSettingEntry>>>
): List<Pair<String, List<ToshiakiSettingEntry>>> =
    groups.map { (title, entries) -> title to entries.filterNot { it.preferenceKey in toshiakiAimogeBoardRows } }
