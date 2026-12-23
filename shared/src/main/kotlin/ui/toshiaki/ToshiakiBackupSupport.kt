@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.readBytesWithin
import kotlinx.datetime.format
import com.valoser.futacha.shared.util.DateText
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
import com.valoser.futacha.shared.classic.ClassicSettingsBackup
import com.valoser.futacha.shared.classic.ClassicToolbarBackup
import com.valoser.futacha.shared.classic.ClassicToolbarBackupItem
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_RULES
import com.valoser.futacha.shared.classic.isCompatNgScopeValid
import com.valoser.futacha.shared.classic.isValidCompatNgRule
import com.valoser.futacha.shared.classic.requireValidCompatPreference
import com.valoser.futacha.shared.classic.validateCompatSettingsBackup
import com.valoser.futacha.shared.classic.validateCompatToolbar
import kotlinx.coroutines.flow.first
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
import com.valoser.futacha.shared.classic.ClassicLegacyBoardScope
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
import com.valoser.futacha.shared.classic.classicNgRegexInputError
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
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Instant

internal const val TOSHIAKI_BACKUP_SETTING_IMPORT_DATE_KEY = "compat.root.backupSettingImportDate"
internal const val TOSHIAKI_BACKUP_SETTING_EXPORT_DATE_KEY = "compat.root.backupSettingExportDate"
internal const val TOSHIAKI_BACKUP_KEYWORD_IMPORT_DATE_KEY = "compat.root.backupKeywordImportDate"
internal const val TOSHIAKI_BACKUP_KEYWORD_EXPORT_DATE_KEY = "compat.root.backupKeywordExportDate"

internal fun formatCompatBackupTimestamp(
    epochMillis: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    val local = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(timeZone)
    return local.format(DateText.SLASH_DATE_SECOND)
}

internal fun toshiakiBackupDatePreferenceKey(kind: String): String? = when (kind) {
    "settings" -> TOSHIAKI_BACKUP_SETTING_IMPORT_DATE_KEY
    "save_settings" -> TOSHIAKI_BACKUP_SETTING_EXPORT_DATE_KEY
    "ng" -> TOSHIAKI_BACKUP_KEYWORD_IMPORT_DATE_KEY
    "save_ng" -> TOSHIAKI_BACKUP_KEYWORD_EXPORT_DATE_KEY
    else -> null
}

/**
 * Keep the compatibility profile's backup result copy identical to both
 * reference app. The NG restore still exposes the imported totals on the
 * following line because those reference app also appended their per-category totals.
 */
internal fun toshiakiBackupSuccessMessage(
    kind: String,
    report: ClassicSettingsBackupImportReport? = null
): String = toshiakiBackupDone(kind, report) + report?.leftOut?.told()?.let { "\n$it" }.orEmpty()

private fun toshiakiBackupDone(kind: String, report: ClassicSettingsBackupImportReport?): String = when (kind) {
    "settings" -> "基本的な設定を復元しました"
    "save_settings" -> "基本的な設定を保存しました"
    "ng" -> buildString {
        append("監視･ＮＧワードを復元しました")
        if (report != null) {
            append('\n')
            append("設定項目 ")
            append(report.preferencesImported)
            append("件、ＮＧ項目 ")
            append(report.ngRulesImported)
            append('件')
        }
    }
    "save_ng" -> "監視･ＮＧワードを保存しました"
    else -> report?.let {
        "復元しました（板${it.boardsImported}件、設定${it.preferencesImported}件、NG${it.ngRulesImported}件）"
    } ?: "完了しました"
}

internal fun toshiakiBackupFailureMessage(kind: String, error: Throwable): String = when {
    // The file could not be made at all (too much in it, watch words that cannot be read): the place was not at fault.
    error is com.valoser.futacha.shared.classic.ClassicBackupNotMadeException && (kind == "save_settings" || kind == "save_ng") ->
        error.message.orEmpty()
    kind == "save_settings" || kind == "save_ng" -> "書き込みエラーです"
    error is com.valoser.futacha.shared.classic.ClassicRestoreRefusedException -> error.message.orEmpty()
    error is IllegalArgumentException || error is SerializationException -> "ファイルの形式が不明です"
    error.message.orEmpty().contains("ファイルシステム") ||
        error.message.orEmpty().contains("read", ignoreCase = true) ->
        "ファイルの読み込みができません"
    else -> "復元に失敗しました"
}

/**
 * Imports the Base64(JSON) files written by the original toshiaki(仮) 参考アプリ.
 * The selected location is a directory because the reference app exported two files
 * with fixed names: keyword.cfg and setting.cfg. Missing one is fine; this
 * lets users restore just their NG/watch data.
 */
internal suspend fun importCompatLegacyBackup(
    store: ClassicStore,
    fileSystem: FileSystem?,
    location: SaveLocation,
    boards: List<ClassicBoard>
): String {
    val fs = fileSystem ?: error("ファイルシステムを利用できません")
    // A file that is not there is skipped; one that is there but could not be read (too large, a read error) is told
    // as such, beside the one restored (it used to be skipped as if it were missing).
    val present = listOf("keyword.cfg", "setting.cfg").filter { fs.exists(location, it) }
    require(present.isNotEmpty()) { "keyword.cfg / setting.cfg が見つかりません" }
    val read = present.map { fileName ->
        fileName to runSuspendCatchingPreservingCancellation {
            fs.readCompatBackupTextWithLimit(location, fileName, MAX_COMPAT_LEGACY_BACKUP_BYTES.toLong())
        }
    }
    val unreadable = read.filter { it.second.isFailure }.map { it.first }
    // Each file on its own: a damaged one used to stop the restore of the other, which was fine.
    val decoded = read.mapNotNull { (fileName, text) -> text.getOrNull()?.let { fileName to runCatching { decodeCompatLegacyBackup(it) } } }
    val backups = decoded.mapNotNull { it.second.getOrNull() }
    if (backups.isEmpty()) {
        throw (decoded.firstNotNullOfOrNull { it.second.exceptionOrNull() } ?: read.first().second.exceptionOrNull())!!
    }
    val damaged = decoded.filter { it.second.isFailure }.map { it.first }
    val summary = importCompatLegacyBackupData(store, backups, boards)
    val notes = buildList {
        if (damaged.isNotEmpty()) add("${damaged.joinToString("・")} は壊れていて読めませんでした")
        if (unreadable.isNotEmpty()) add("${unreadable.joinToString("・")} は大きすぎるか読み込みに失敗したため読めませんでした")
    }
    return if (notes.isEmpty()) summary else "$summary（${notes.joinToString("。")}）"
}

internal suspend fun importCompatLegacyBackupData(
    store: ClassicStore,
    backups: List<ClassicLegacyBackupData>,
    boards: List<ClassicBoard>
): String {
    require(backups.isNotEmpty()) { "旧版バックアップが空です" }
    val now = Clock.System.now().toEpochMilliseconds()
    val legacyBoards = backups.flatMap { it.boards }.distinctBy { it.canonicalUrl }.map { legacyBoard ->
        ClassicBoard(
            key = compatBoardKey(legacyBoard.canonicalUrl),
            name = legacyBoard.name.cutText(200),
            canonicalUrl = legacyBoard.canonicalUrl,
            originalUrl = legacyBoard.originalUrl,
            sortOrder = legacyBoard.sortOrder
        )
    }.filter { it.canonicalUrl.length <= 500 && it.originalUrl.length <= 500 }
    val availableBoards = (boards + legacyBoards).distinctBy(ClassicBoard::key)
    val catalogSort = backups.asSequence().mapNotNull { it.catalogSort }.firstOrNull()
    val catalogPreferences = if (catalogSort == null) {
        emptyList()
    } else {
        availableBoards.map { board -> store.loadCatalogPreference(board.key).copy(sort = catalogSort) }
    }
    val existingRuleIds = store.ngRules.first().mapTo(mutableSetOf(), ClassicNgRule::id)
    val plan = buildCompatLegacyRestorePlan(
        backups = backups,
        availableBoards = availableBoards,
        catalogPreferences = catalogPreferences,
        existingNgRuleIds = existingRuleIds,
        nowEpochMillis = now
    )
    val payload = encodeCompatSettingsBackup(plan.backup.copy(boards = legacyBoards))
    // A failure throws (one transaction); the counts told below are the plan's, and what the store left out is told too.
    val report = store.importSettingsBackup(
        payload,
        restoreUserSettings = true,
        restoreNgRules = true
    )

    val settingCount = backups.filter { it.fileType == "setting" }.sumOf { it.preferences.size }
    val watchCount = backups.sumOf { it.catalogWatchWords.size }
    return "旧版バックアップを復元しました（設定${settingCount}件、監視${watchCount}件、" +
        "抽出${plan.catalogExtractCount}件、カタログNG${plan.catalogNgCount}件、スレNG${plan.threadNgCount}件${plan.notTaken.told()}）" + report.leftOut.told()?.let { "\n$it" }.orEmpty()
}

internal data class ToshiakiLegacyRestorePlan(
    val backup: ClassicSettingsBackup,
    val catalogExtractCount: Int,
    val catalogNgCount: Int,
    val threadNgCount: Int,
    /** The words not taken because of their board, by reason; told to the person with the counts. */
    val notTaken: ToshiakiLegacyNotTaken,
)

/**
 * Legacy words left out because taking them would put them where the old app did not: a board that cannot be read
 * (never all boards), a board not in the list, and a thread NG word kept for one board (thread NG words apply to every
 * board here, so taking it would widen it).
 */
internal data class ToshiakiLegacyNotTaken(
    val unreadableBoard: Int,
    val boardNotListed: Int,
    val threadNgForOneBoard: Int,
    /**
     * Settings and list entries whose value is not one this app allows (a fraction, a negative, an unknown choice, a
     * list that is not a list): not taken, and the current stays.
     */
    val unreadableSettings: Int,
    /** Words this app cannot use: a regular expression that cannot be read or takes too long, or a word too long. */
    val unusableWords: Int,
    /** Rules past the most that can be stored; the rules of this device stay. */
    val pastLimit: Int,
    /** Toolbars whose items do not make one of this app's. */
    val toolbars: Int,
) {
    val total: Int get() = unreadableBoard + boardNotListed + threadNgForOneBoard + unreadableSettings + unusableWords + pastLimit + toolbars

    /** The words for the person, or "" when nothing was left out. */
    fun told(): String = if (total == 0) "" else buildList {
        if (unreadableBoard > 0) add("板が読めない物${unreadableBoard}件")
        if (boardNotListed > 0) add("今の板一覧に無い板の物${boardNotListed}件")
        if (threadNgForOneBoard > 0) add("1 つの板だけのスレNG${threadNgForOneBoard}件（この版では全板になるため）")
        if (unreadableSettings > 0) add("読めない設定や項目${unreadableSettings}件（今の設定のまま）")
        if (unusableWords > 0) add("使えないワード${unusableWords}件")
        if (pastLimit > 0) add("NGの上限を超えた物${pastLimit}件")
        if (toolbars > 0) add("形の合わないツールバー${toolbars}件（今の並びのまま）")
    }.joinToString("、", prefix = "。入れなかった物：")
}

/**
 * Pure conversion of legacy backups into one validated settings payload.
 * Throws before anything is written when a value cannot be stored.
 */
internal fun buildCompatLegacyRestorePlan(
    backups: List<ClassicLegacyBackupData>,
    availableBoards: List<ClassicBoard>,
    catalogPreferences: List<ClassicCatalogPreference>,
    existingNgRuleIds: Set<String>,
    nowEpochMillis: Long
): ToshiakiLegacyRestorePlan {
    val boardKeys = availableBoards.mapTo(mutableSetOf(), ClassicBoard::key)
    // CatalogExtract belongs to the board recorded by the legacy reference app. Never
    // copy it into the current app's global watch-word preference: doing so
    // silently widens a board-scoped rule to every board (#54).
    val catalogExtractRules = buildCompatLegacyCatalogExtractRules(backups, availableBoards, nowEpochMillis)
    val catalogNgRules = backups.flatMap { it.catalogNgWords }.flatMap { entry ->
        val value = entry.legacyRuleValue() ?: return@flatMap emptyList()
        legacyCatalogRuleScopes(entry.scope, availableBoards).map { boardKey ->
            ClassicNgRule(
                id = classicNgRuleId(ClassicNgKind.CATALOG_IGNORE, boardKey, value, entry.isRegex),
                kind = ClassicNgKind.CATALOG_IGNORE,
                scopeKey = boardKey,
                normalizedValue = value,
                createdAtEpochMillis = nowEpochMillis,
                isRegex = entry.isRegex
            )
        }
    }
    // The old database allowed a thread NG rule to be attached to a board, while the compatibility model attaches
    // thread rules to tabs or to every board. A word kept for one board would hide posts on every board here, so only
    // the words for every board are taken; the others are counted and told (never widened).
    fun threadRules(entries: List<ClassicLegacyScopedWord>, kind: ClassicNgKind) = entries.mapNotNull { entry ->
        if (entry.scope != ClassicLegacyBoardScope.AllBoards) return@mapNotNull null
        val value = entry.legacyRuleValue() ?: return@mapNotNull null
        ClassicNgRule(
            id = classicNgRuleId(kind, "*", value, entry.isRegex),
            kind = kind,
            scopeKey = "*",
            normalizedValue = value,
            createdAtEpochMillis = nowEpochMillis,
            isRegex = entry.isRegex
        )
    }
    val threadNgRules = threadRules(backups.flatMap { it.threadNgHeaders }, ClassicNgKind.THREAD_REFUSE) +
        threadRules(backups.flatMap { it.threadNgWords }, ClassicNgKind.THREAD_IGNORE)

    // Same acceptance as ClassicStore.upsertNgRule: valid size, a scope
    // that exists, and no new rule beyond the NG limit.
    var room = (MAX_COMPAT_NG_RULES - existingNgRuleIds.size).coerceAtLeast(0)
    val acceptedIds = mutableSetOf<String>()
    var pastLimit = 0
    var unusableRules = 0
    fun accept(rules: List<ClassicNgRule>): List<ClassicNgRule> = rules.filter { rule ->
        if (!isValidCompatNgRule(rule)) return@filter false.also { unusableRules++ }
        if (!isCompatNgScopeValid(rule.kind, rule.scopeKey, boardKeys, emptySet()) ||
            !acceptedIds.add(rule.id)
        ) return@filter false
        if (rule.id in existingNgRuleIds) return@filter true
        if (room == 0) {
            acceptedIds.remove(rule.id)
            pastLimit++
            return@filter false
        }
        room--
        true
    }
    val acceptedExtract = accept(catalogExtractRules)
    val acceptedCatalogNg = accept(catalogNgRules)
    val acceptedThreadNg = accept(threadNgRules)

    val preferences = backups.flatMap { it.preferences.entries }
        .distinctBy { it.key }
        .associate { (key, value) -> key to value }
    preferences.forEach { (key, value) ->
        require(key.startsWith("compat.")) { "バックアップの設定キーが不正です" }
        requireValidCompatPreference(key, value)
    }
    var toolbarsNotFitting = 0
    val toolbars = ClassicToolbarSurface.entries.mapNotNull { surface ->
        backups.asSequence()
            .mapNotNull { backup -> backup.toolbars[surface] }
            .firstOrNull()
            ?.takeIf { items -> (items.size <= 64 && validateCompatToolbar(surface, items)).also { if (!it) toolbarsNotFitting++ } }
            ?.let { items ->
                ClassicToolbarBackup(
                    surface = surface.name,
                    items = items.map { ClassicToolbarBackupItem(it.key, it.position, it.active, it.hidden) }
                )
            }
    }
    val backup = ClassicSettingsBackup(
        exportedAtEpochMillis = nowEpochMillis,
        catalogPreferences = catalogPreferences.filter { it.boardKey in boardKeys },
        preferences = preferences,
        ngRules = acceptedExtract + acceptedCatalogNg + acceptedThreadNg,
        // A legacy restore never carries navigation state.
        workspace = null,
        toolbars = toolbars
    )
    validateCompatSettingsBackup(backup)
    val catalogWords = backups.flatMap { it.catalogWatchWords + it.catalogNgWords }.filter { it.legacyRuleValue() != null }
    val threadWords = backups.flatMap { it.threadNgHeaders + it.threadNgWords }.filter { it.legacyRuleValue() != null }
    return ToshiakiLegacyRestorePlan(
        backup = backup,
        catalogExtractCount = acceptedExtract.size,
        catalogNgCount = acceptedCatalogNg.size,
        threadNgCount = acceptedThreadNg.size,
        notTaken = ToshiakiLegacyNotTaken(
            unreadableBoard = (catalogWords + threadWords).count { it.scope is ClassicLegacyBoardScope.Unreadable },
            boardNotListed = catalogWords.count { entry ->
                val scope = entry.scope
                scope is ClassicLegacyBoardScope.Board && legacyCatalogScopes(scope, availableBoards).isEmpty()
            },
            threadNgForOneBoard = threadWords.count { it.scope is ClassicLegacyBoardScope.Board },
            unreadableSettings = backups.sumOf { it.refusedSettings.size },
            unusableWords = unusableRules + backups.sumOf { backup ->
                (backup.catalogWatchWords + backup.catalogNgWords + backup.threadNgHeaders + backup.threadNgWords)
                    .count { it.word.isNotBlank() && it.legacyRuleValue() == null }
            },
            pastLimit = pastLimit,
            toolbars = toolbarsNotFitting,
        ),
    )
}

/**
 * Applies every portable setting decoded from setting.cfg. Keeping this separate from the
 * platform directory picker makes the actual persistence path directly regression-testable;
 * parsing a value without saving it was the source of the original restore gap.
 */
internal suspend fun applyCompatLegacyPortableSettings(
    backups: List<ClassicLegacyBackupData>,
    availableBoards: List<ClassicBoard>,
    savePreference: suspend (String, String) -> Unit,
    loadCatalogPreference: suspend (String) -> ClassicCatalogPreference,
    saveCatalogPreference: suspend (ClassicCatalogPreference) -> Unit,
    saveToolbar: suspend (ClassicToolbarSurface, List<ClassicToolbarItem>) -> Unit
) {
    backups.flatMap { it.preferences.entries }.distinctBy { it.key }
        .forEach { (key, value) -> savePreference(key, value) }
    backups.asSequence().mapNotNull { it.catalogSort }.firstOrNull()?.let { sort ->
        availableBoards.forEach { board ->
            val current = loadCatalogPreference(board.key)
            saveCatalogPreference(current.copy(sort = sort))
        }
    }
    ClassicToolbarSurface.entries.forEach { surface ->
        backups.asSequence()
            .mapNotNull { backup -> backup.toolbars[surface] }
            .firstOrNull()
            ?.let { items -> saveToolbar(surface, items) }
    }
}

internal suspend fun FileSystem.readCompatBackupTextWithLimit(
    location: SaveLocation,
    fileName: String,
    maxBytes: Long
): String {
    // A size the location does not tell (-1) is no longer a reason to read the file whole: it is read in pieces and
    // stopped one byte past the limit.
    val size = getFileSize(location, fileName)
    require(size <= maxBytes) { "バックアップファイルが大きすぎます" }
    // Through the shared bounded read (one array of the told size, or pieces with the memory left asked for each), not
    // a buffer of its own that grew and copied itself.
    val bytes = readBytesWithin(location, fileName, maxBytes).getOrElse { failure ->
        if (failure is com.valoser.futacha.shared.util.ReadLimitExceededException) {
            throw IllegalArgumentException("バックアップファイルが大きすぎます", failure)
        }
        throw failure
    }
    return bytes.decodeToString()
}

private fun legacyCatalogScopes(scope: ClassicLegacyBoardScope.Board, boards: List<ClassicBoard>): List<String> =
    boards.filter { canonicalizeBoardUrl(it.canonicalUrl) == scope.canonicalUrl }.map(ClassicBoard::key)

/** Where a legacy catalog word goes: every board only for `allboard`; nowhere for a board not read or not listed. */
private fun legacyCatalogRuleScopes(scope: ClassicLegacyBoardScope, boards: List<ClassicBoard>): List<String> = when (scope) {
    ClassicLegacyBoardScope.AllBoards -> listOf("*")
    is ClassicLegacyBoardScope.Board -> legacyCatalogScopes(scope, boards)
    is ClassicLegacyBoardScope.Unreadable -> emptyList()
}

/** Builds only scoped rules; legacy CatalogExtract data is never a global preference. */
internal fun buildCompatLegacyCatalogExtractRules(
    backups: List<ClassicLegacyBackupData>,
    boards: List<ClassicBoard>,
    nowEpochMillis: Long
): List<ClassicNgRule> = backups.flatMap { backup ->
    backup.catalogWatchWords.flatMap entryLoop@ { entry ->
        val value = entry.legacyRuleValue() ?: return@entryLoop emptyList()
        legacyCatalogRuleScopes(entry.scope, boards).map { scopeKey ->
            ClassicNgRule(
                id = classicNgRuleId(ClassicNgKind.CATALOG_EXTRACT, scopeKey, value, entry.isRegex),
                kind = ClassicNgKind.CATALOG_EXTRACT,
                scopeKey = scopeKey,
                normalizedValue = value,
                createdAtEpochMillis = nowEpochMillis,
                isRegex = entry.isRegex
            )
        }
    }
}

/**
 * The stored value of a legacy word: a plain word is lower-cased as before; a regular expression (18-20) is kept
 * as written, and one that cannot be read or is too long is left out rather than becoming a plain word.
 */
private fun ClassicLegacyScopedWord.legacyRuleValue(): String? {
    val trimmed = word.trim()
    if (trimmed.isBlank()) return null
    if (!isRegex) return trimmed.lowercase()
    return trimmed.takeIf { classicNgRegexInputError(it) == null }
}
