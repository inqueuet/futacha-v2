@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.rememberUpdatedState
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.image.rememberGenerationMetadata
import com.valoser.futacha.shared.ui.image.PromptAiBadge
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.classicThreadImageNgScopeKey
import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.classic.toCompatPlainTextCached
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.service.ImageZipSaveService
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.util.StateRef
import com.valoser.futacha.shared.util.fieldEdit

@Composable
internal fun ToshiakiGalleryScreen(
    tab: ClassicTab,
    initialIndex: Int = 0,
    initialPostNo: String? = null,
    readingPostNo: String? = null,
    centerOnOpen: Boolean = false,
    preparedSnapshot: com.valoser.futacha.shared.classic.ClassicThreadSnapshot? = null,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState = rememberLazyGridState(),
    restoreInitialPosition: Boolean = true,
    store: ClassicStore,
    preferences: Map<String, String>,
    ngRules: List<ClassicNgRule>,
    commonNgRules: List<ClassicNgRule> = emptyList(),
    httpClient: FutachaHttp?,
    apngMarkerCache: ToshiakiApngMarkerCache,
    fileSystem: FileSystem?,
    cookieRepository: CookieRepository? = null,
    onOpenViewer: (Int, String?) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCommonSettings: () -> Unit,
    onOpenHelp: () -> Unit = {},
    saveCoroutineScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    onSaveNotice: (String) -> Unit,
    onInitialPositionRestored: () -> Unit = {},
    onBack: () -> Unit
) {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val tabKey = tab.key
    val scope = rememberCoroutineScope()
    val screenPresent = remember(tabKey) { booleanArrayOf(true) }
    DisposableEffect(tabKey) { onDispose { screenPresent[0] = false } }
    val palette = LocalCompatibilityPalette.current
    val openUrl = rememberUrlLauncher()
    val share = rememberCompatShareLauncher()
    val clipboard = com.valoser.futacha.shared.ui.rememberPlainTextClipboard()
    val imageLoader = LocalFutachaImageLoader.current
    var posts by remember(tabKey) { mutableStateOf<List<ClassicPostSnapshot>>(emptyList()) }
    // Until the list is read, nothing is said to be missing (L55: "画像はありません" showed while it was loading).
    var postsLoaded by remember(tabKey) { mutableStateOf(false) }
    var snapshotRevision by remember(tabKey) { mutableLongStateOf(tab.snapshotRevision) }
    var saveMode by remember { mutableStateOf(false) }
    var selectedMediaKeys by remember(tabKey) { mutableStateOf<Set<String>>(emptySet()) }
    // The system back leaves the save mode first, as the top-left arrow does (L62: it closed the gallery and lost the
    // selection).
    BackHandler(enabled = saveMode) {
        saveMode = false
        selectedMediaKeys = emptySet()
    }
    var batchSaveFormatDialog by remember { mutableStateOf(false) }
    val batchProtectionProgress = remember { kotlinx.coroutines.flow.MutableStateFlow<SaveProgress?>(null) }
    val batchSaveProgress by batchProtectionProgress.collectAsStateWithLifecycle()
    var batchSaveCancelRequested by remember { mutableStateOf(false) }
    var batchSaveJob by remember { mutableStateOf<Job?>(null) }
    var savingMediaKey by remember { mutableStateOf<String?>(null) }
    var batchRetryAttempt by remember { mutableIntStateOf(0) }
    val messageState = remember { ToshiakiResultMessageState() }
    var message by messageState

    fun launchScreenAction(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): Job =
        scope.launchCompatScreenAction("CompatGallery", { failure ->
            message = failure.toCompatUserMessage("操作に失敗しました")
        }, block)
    // An NG rule the person registers is written on lasting work: closing the gallery never stops it half way.
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    fun launchLastingAction(@com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): Job =
        lastingWork.asScope.launchCompatScreenAction("CompatGallery", { failure ->
            message = failure.toCompatUserMessage("操作に失敗しました")
        }, block)
    var overflowOpen by remember { mutableStateOf(false) }
    var contextPost by remember { mutableStateOf<ClassicPostSnapshot?>(null) }
    var imageNgRegistrationPost by remember { mutableStateOf<ClassicPostSnapshot?>(null) }
    var ascii2dRegisterPost by remember { mutableStateOf<ClassicPostSnapshot?>(null) }
    var ascii2dRegistrationUrl by remember { mutableStateOf("") }
    val imageSearches = remember { ToshiakiImageSearches() }
    var thumbnailReloadTokens by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var thumbnailFallbackPostNos by remember { mutableStateOf<Set<String>>(emptySet()) }
    val apngMarkers = remember(tabKey) { mutableStateMapOf<String, Boolean>() }
    val mediaSaver = remember(httpClient, fileSystem) {
        if (httpClient != null && fileSystem != null) SingleMediaSaveService(httpClient, fileSystem) else null
    }
    val mediaZipSaver = remember(httpClient, fileSystem) {
        if (httpClient != null && fileSystem != null) ImageZipSaveService(httpClient, fileSystem) else null
    }
    val portraitColumns = preferences.classicPreferenceValue(
        "viewer", "galleryGridViewPortraitClmNum", "縦持ちの列数"
    )?.toIntOrNull()?.coerceIn(2, 16) ?: 5
    val landscapeColumns = preferences.classicPreferenceValue(
        "viewer", "galleryGridViewLandscapeClmNum", "横持ちの列数"
    )?.toIntOrNull()?.coerceIn(2, 16) ?: 7
    val withSaveDestination = rememberCompatManualSaveDestinationLauncher(store, preferences) {
        message = it.toCompatUserMessage("保存先の設定を記録できませんでした")
    }
    val manualSaveLocation = parseCompatSaveLocation(
        preferences.classicPreferenceValue("storage", "dummyDownloadDir", "保存ファイルの保存先")
    )
    val upsThumbnailMethod = preferences.classicPreferenceValue(
        "thread", "threadUpsThumbMethod", "あぷ小のサムネイルの読み込み", "あぷ小の読み込み"
    ) ?: TOSHIAKI_DEFAULT_APU_SMALL_THUMB_METHOD
    val showDeletedContent = preferences.classicPreferenceValue(
        "thread", "threadAdminDeleteShow", "削除されたレスを表示"
    ) == "ON"
    val threadPrivacyEnabled = preferences.toshiakiPrivacyEnabled()
    val threadPrivacyAlpha = parseCompatPercent(
        preferences.classicPreferenceValue("thread", "commonPrivacyAlpha", "プライバシー透明度")
    )
    val imageNgPhashThreshold = preferences.classicPreferenceValue(
        "thread", "threadImageNgPhashThreshold", "画像NG類似度閾値"
    )?.filter(Char::isDigit)?.toIntOrNull()
        ?.coerceIn(ClassicImagePhash.MIN_THRESHOLD, ClassicImagePhash.MAX_THRESHOLD)
        ?: ClassicImagePhash.DEFAULT_THRESHOLD
    val ngChain = toshiakiNgChainEnabled(preferences)
    val hideNgPostMedia = preferences[TOSHIAKI_HIDE_NG_MEDIA_KEY] == "ON" &&
        preferences.classicPreferenceValue("thread", "threadNg", "NG機能") != "OFF"
    val mediaRules = remember(tab.boardKey, tabKey, ngRules, commonNgRules, imageNgPhashThreshold, hideNgPostMedia, ngChain, upsThumbnailMethod) {
        ToshiakiMediaRules(tab, ngRules, commonNgRules, imageNgPhashThreshold, hideNgPostMedia, ngChain, upsThumbnailMethod)
    }
    LaunchedEffect(
        tabKey,
        preparedSnapshot,
        mediaRules,
        httpClient,
        showDeletedContent
    ) {
        try {
            val snapshot = preparedSnapshot ?: store.loadThreadSnapshot(tabKey)?.let {
                withContext(AppDispatchers.parsing) { normalizeCompatThreadSnapshot(it) }
            }
            snapshotRevision = snapshot?.revision ?: tab.snapshotRevision
            val rawPosts = presentCompatPostsForDeletedVisibilityOffMain(
                posts = snapshot?.posts.orEmpty(),
                showDeletedContent = showDeletedContent
            )
            collectToshiakiShownMedia(httpClient, store, rawPosts, mediaRules) { visibleMedia ->
                posts = visibleMedia
                postsLoaded = true
            }
        } catch (cancelled: CancellationException) {
            Logger.e("CompatGallery", "Media list load timed out", cancelled.toshiakiTimeoutFailureOrThrow())
            message = "画像一覧を読み込めませんでした"
            postsLoaded = true
        } catch (failure: Throwable) {
            Logger.e("CompatGallery", "Media list load failed", failure)
            message = "画像一覧を読み込めませんでした"
            postsLoaded = true
        }
    }
    // pHash matches are hidden progressively after the list first appears;
    // restore the launch position once instead of jumping back on each update.
    var initialPositionRestored by remember(tabKey, initialIndex, initialPostNo) { mutableStateOf(false) }
    val latestOnInitialPositionRestored by rememberUpdatedState(onInitialPositionRestored)
    LaunchedEffect(posts.size, initialIndex, initialPostNo) {
        if (!restoreInitialPosition || initialPositionRestored) return@LaunchedEffect
        if (posts.isNotEmpty()) {
            val readingTarget = toshiakiGalleryIndexAtOrAfterPost(posts, readingPostNo)
            val target = readingTarget ?: toshiakiViewerInitialPage(posts, initialPostNo, initialIndex)
            withFrameNanos { }
            com.valoser.futacha.shared.util.scrollUnlessHeld { gridState.scrollToItem(target) }
            if (readingTarget != null || centerOnOpen) {
                // 18-20 puts the item in the vertical middle of the grid.
                withFrameNanos { }
                val layout = gridState.layoutInfo
                layout.visibleItemsInfo.firstOrNull { it.index == target }?.let { item ->
                    val viewportMiddle = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
                    val itemMiddle = item.offset.y + item.size.height / 2
                    com.valoser.futacha.shared.util.scrollUnlessHeld { val _ = gridState.scrollBy((itemMiddle - viewportMiddle).toFloat()) }
                }
            }
            initialPositionRestored = true
            latestOnInitialPositionRestored()
        }
    }
    // Selection is by media identity, which repeats when a thread lists the
    // same media twice; counts and 全選択/全解除 compare against unique keys.
    val allMediaKeys = remember(posts) { posts.mapTo(mutableSetOf(), ::toshiakiMediaIdentity) }
    LaunchedEffect(allMediaKeys) {
        selectedMediaKeys = selectedMediaKeys.intersect(allMediaKeys)
    }
    fun savePostNow(post: ClassicPostSnapshot, selectedLocation: SaveLocation?) {
        saveToshiakiGalleryPostNow(
            post = post,
            selectedLocation = selectedLocation,
            batchSaveJobRef = StateRef({ batchSaveJob }, { batchSaveJob = it }),
            fileSystem = fileSystem,
            mediaSaver = mediaSaver,
            messageRef = StateRef({ message }, { message = it }),
            messageState = messageState,
            onSaveNotice = onSaveNotice,
            saveCoroutineScope = saveCoroutineScope ?: compositionLastingWork,
            savingMediaKeyRef = StateRef({ savingMediaKey }, { savingMediaKey = it }),
            scope = scope,
            screenPresent = screenPresent,
            tab = tab,
        )
    }
    fun savePost(post: ClassicPostSnapshot) {
        withSaveDestination { savePostNow(post, it) }
    }
    fun attachBatchRetry(format: ToshiakiGalleryBatchSaveFormat, failedMediaKeys: Set<String>) {
        if (failedMediaKeys.isNotEmpty()) {
            messageState.attach(ToshiakiSaveResultAction.RetryFailed(format, failedMediaKeys))
        }
    }
    fun startBatchSaveNow(
        targets: List<ClassicPostSnapshot>,
        format: ToshiakiGalleryBatchSaveFormat,
        isRetry: Boolean,
        selectedLocation: SaveLocation?
    ) {
        startToshiakiGalleryBatchSave(
            targets = targets,
            format = format,
            isRetry = isRetry,
            selectedLocation = selectedLocation,
            attachBatchRetry = { format, failedMediaKeys -> attachBatchRetry(format, failedMediaKeys) },
            batchProtectionProgress = batchProtectionProgress,
            batchRetryAttemptRef = StateRef({ batchRetryAttempt }, { batchRetryAttempt = it }),
            batchSaveCancelRequestedRef = StateRef({ batchSaveCancelRequested }, { batchSaveCancelRequested = it }),
            batchSaveFormatDialogRef = StateRef({ batchSaveFormatDialog }, { batchSaveFormatDialog = it }),
            batchSaveJobRef = StateRef({ batchSaveJob }, { batchSaveJob = it }),
            fileSystem = fileSystem,
            launchLastingAction = { action ->
                launchLastingAction {
                    try {
                        action()
                    } finally {
                        // The gallery is gone (a link opened another thread): its answer is told where the person is.
                        if (!screenPresent[0]) message?.let(onSaveNotice)
                    }
                }
            },
            mediaSaver = mediaSaver,
            mediaZipSaver = mediaZipSaver,
            messageRef = StateRef({ message }, { message = it }),
            saveModeRef = StateRef({ saveMode }, { saveMode = it }),
            savingMediaKeyRef = StateRef({ savingMediaKey }, { savingMediaKey = it }),
            selectedMediaKeysRef = StateRef({ selectedMediaKeys }, { selectedMediaKeys = it }),
            tab = tab,
        )
    }
    fun startBatchSave(targets: List<ClassicPostSnapshot>, format: ToshiakiGalleryBatchSaveFormat, isRetry: Boolean = false) {
        withSaveDestination { startBatchSaveNow(targets, format, isRetry, it) }
    }
    fun sharePost(post: ClassicPostSnapshot) {
        val mediaUrl = resolveCompatViewerMediaUrl(post) ?: return
        launchScreenAction {
            val saver = mediaSaver
            val fs = fileSystem
            if (saver == null || fs == null) {
                message = "画像共有を初期化できませんでした"
                return@launchScreenAction
            }
            saver.saveMedia(
                mediaUrl,
                tab.boardKey,
                tab.threadNo,
                baseSaveLocation = manualSaveLocation,
                whenWritten = {}
            )
                .onSuccess { saved ->
                    val mime = if (saved.mediaType.name == "VIDEO") "video/*" else "image/*"
                    val localPath = fs.resolveSavedFile(manualSaveLocation ?: SaveLocation.Path(MANUAL_SAVE_DIRECTORY), saved.relativePath).getOrThrow()
                    share(mediaUrl, mime, localPath)
                }
                .onFailure { message = it.toCompatUserMessage("画像を共有できませんでした") }
        }
    }
    fun searchAscii2d(post: ClassicPostSnapshot) {
        val mediaUrl = resolveCompatViewerMediaUrl(post)
        imageSearches.stop()
        if (mediaUrl == null || !isCompatImageSearchableMediaUrl(mediaUrl, allowGif = false)) {
            message = "GIF・WebM・MP4は検索できません"
            return
        }
        val client = httpClient
        if (client == null) {
            message = "二次元画像検索を初期化できませんでした"
            return
        }
        if (!isCompatAscii2dRegistered(preferences)) {
            ascii2dRegistrationUrl = preferences[TOSHIAKI_ASCII2D_ENDPOINT_KEY]
                ?.trim()
                .orEmpty()
            ascii2dRegisterPost = post
            return
        }
        searchToshiakiAscii2dImage(toshiakiAscii2dEndpoint(preferences), mediaUrl, client, imageSearches, scope) { message = it }
    }
    fun searchGoogle(
        post: ClassicPostSnapshot,
        mode: ToshiakiGoogleImageSearchMode = ToshiakiGoogleImageSearchMode.LEGACY
    ) {
        searchToshiakiGoogleImage(mode, resolveCompatViewerMediaUrl(post), httpClient, imageSearches, scope) { message = it }
    }
    fun searchUrlTarget(post: ClassicPostSnapshot, target: ToshiakiImageSearchTarget) {
        searchToshiakiUrlTargetImage(target, resolveCompatViewerMediaUrl(post), imageSearches) { message = it }
    }
    fun searchFileTarget(post: ClassicPostSnapshot, target: ToshiakiImageSearchTarget) {
        searchToshiakiFileTargetImage(target, resolveCompatViewerMediaUrl(post), httpClient, imageSearches, scope) { message = it }
    }
    val imageSearchTargets = toshiakiImageSearchActionTargets(preferences[TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY])
    fun searchConfiguredTarget(post: ClassicPostSnapshot, target: ToshiakiImageSearchTarget) {
        when (target) {
            ToshiakiImageSearchTarget.GOOGLE_FILE ->
                searchGoogle(post, ToshiakiGoogleImageSearchMode.GOOGLE_FILE)
            ToshiakiImageSearchTarget.GOOGLE_URL ->
                searchGoogle(post, ToshiakiGoogleImageSearchMode.LEGACY)
            ToshiakiImageSearchTarget.LENS_FILE ->
                searchGoogle(post, ToshiakiGoogleImageSearchMode.LENS_FILE)
            ToshiakiImageSearchTarget.LENS_URL ->
                searchGoogle(post, ToshiakiGoogleImageSearchMode.LENS_URL)
            ToshiakiImageSearchTarget.ASCII2D_URL -> searchAscii2d(post)
            else -> if (target.method == ToshiakiImageSearchMethod.FILE) {
                searchFileTarget(post, target)
            } else {
                searchUrlTarget(post, target)
            }
        }
    }
    val galleryOverflowLabels = remember { toshiakiGalleryOverflowLabels() }
    ToshiakiGalleryScaffold(
        allMediaKeys = allMediaKeys,
        apngMarkerCache = apngMarkerCache,
        apngMarkers = apngMarkers,
        batchSaveFormatDialogRef = StateRef({ batchSaveFormatDialog }, { batchSaveFormatDialog = it }),
        batchSaveJobRef = StateRef({ batchSaveJob }, { batchSaveJob = it }),
        contextPostRef = StateRef({ contextPost }, { contextPost = it }),
        galleryOverflowLabels = galleryOverflowLabels,
        gridState = gridState,
        httpClient = httpClient,
        imageLoader = imageLoader,
        landscapeColumns = landscapeColumns,
        onBack = onBack,
        onOpenCommonSettings = onOpenCommonSettings,
        onOpenHelp = onOpenHelp,
        onOpenSettings = onOpenSettings,
        onOpenViewer = onOpenViewer,
        overflowOpenRef = StateRef({ overflowOpen }, { overflowOpen = it }),
        portraitColumns = portraitColumns,
        postsRef = StateRef({ posts }, { posts = it }),
        postsLoadedRef = StateRef({ postsLoaded }, { postsLoaded = it }),
        saveModeRef = StateRef({ saveMode }, { saveMode = it }),
        savingMediaKeyRef = StateRef({ savingMediaKey }, { savingMediaKey = it }),
        selectedMediaKeysRef = StateRef({ selectedMediaKeys }, { selectedMediaKeys = it }),
        threadPrivacyAlpha = threadPrivacyAlpha,
        threadPrivacyEnabled = threadPrivacyEnabled,
        thumbnailFallbackPostNosRef = StateRef({ thumbnailFallbackPostNos }, { thumbnailFallbackPostNos = it }),
        thumbnailReloadTokensRef = StateRef({ thumbnailReloadTokens }, { thumbnailReloadTokens = it }),
    )
    if (batchSaveFormatDialog) {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { batchSaveFormatDialog = false },
            title = { Text("一括保存") },
            text = { Text("選択した${selectedMediaKeys.size}件の画像・動画を保存します") },
            confirmButton = {
                TextButton(onClick = {
                    startBatchSave(
                        posts.filter { toshiakiMediaIdentity(it) in selectedMediaKeys },
                        ToshiakiGalleryBatchSaveFormat.ZIP
                    )
                }) { Text("ZIP") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        startBatchSave(
                            posts.filter { toshiakiMediaIdentity(it) in selectedMediaKeys },
                            ToshiakiGalleryBatchSaveFormat.FOLDER
                        )
                    }) { Text("フォルダ") }
                    TextButton(onClick = { batchSaveFormatDialog = false }) { Text("キャンセル") }
                }
            }
        ) }
    }
    batchSaveProgress?.let { progress ->
        ToshiakiThreadSaveProgressDialog(
            progress = progress,
            cancelRequested = batchSaveCancelRequested,
            onCancel = {
                batchSaveCancelRequested = true
                batchSaveJob?.cancel()
            }
        )
    }
    contextPost?.let { post ->
        val mediaUrl = resolveCompatViewerMediaUrl(post)
        val entries = toshiakiGalleryContextBaseLabels() + imageSearchTargets.map { it.label }
        ToshiakiLegacyChoiceDialog(
            onDismiss = { contextPost = null },
            choices = entries,
            enabled = { mediaUrl != null || it == "元レスに移動する" },
            testTag = "compat-gallery-context-menu",
            onChoice = { label ->
                when (label) {
                    "元レスに移動する" -> launchScreenAction {
                        store.updateScrollAnchor(
                            tab.key,
                            ScrollAnchor(
                                postNo = post.postNo,
                                fallbackIndex = post.position.coerceAtLeast(0),
                                snapshotRevision = snapshotRevision
                            )
                        )
                        onBack()
                    }
                    "画像を保存する" -> savePost(post)
                    "サムネイルを再読み込みする" -> {
                        thumbnailReloadTokens = thumbnailReloadTokens +
                            (toshiakiMediaIdentity(post) to Clock.System.now().toEpochMilliseconds())
                    }
                    "NG画像に登録" -> imageNgRegistrationPost = post
                    "リンクURLをコピー" -> mediaUrl?.let {
                        clipboard.setText(it) { message = "URLをコピーしました" }
                    }
                    "ブラウザーで開く" -> mediaUrl?.let(openUrl)
                    "URLを共有" -> mediaUrl?.let { share(it, "text/plain", null) }
                    "画像を共有" -> sharePost(post)
                    else -> imageSearchTargets.firstOrNull { it.label == label }
                        ?.let { searchConfiguredTarget(post, it) }
                }
            }
        )
    }
    imageNgRegistrationPost?.let { post ->
        val mediaUrl = resolveCompatViewerMediaUrl(post).orEmpty()
        ToshiakiImageNgRegistrationDialog(
            imageUrl = mediaUrl,
            initialMemo = postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN).toCompatPlainText().cutText(MAX_COMPAT_NG_MEMO_CHARS),
            onDismiss = { imageNgRegistrationPost = null },
            onRegister = { memo, localOnly ->
                imageNgRegistrationPost = null
                val scopeKey = classicThreadImageNgScopeKey(tab.boardKey, localOnly)
                val client = httpClient
                if (client == null) {
                    message = "通信機能を初期化できませんでした"
                } else {
                    message = "NG画像登録中"
                    launchLastingAction {
                        fetchCompatImagePhash(client, mediaUrl, fallbackImageUrl = post.thumbnailUrl)
                            .onSuccess { phash ->
                                val trimmed = fetchTrimmedPictureHashes(client, phash, listOf(mediaUrl, post.thumbnailUrl))
                                val saved = store.upsertNgRule(
                                    ClassicNgRule(
                                        id = classicNgRuleId(ClassicNgKind.THREAD_IMAGE_PHASH, scopeKey, phash),
                                        kind = ClassicNgKind.THREAD_IMAGE_PHASH,
                                        scopeKey = scopeKey,
                                        normalizedValue = phash,
                                        imageUrl = mediaUrl,
                                        memo = memo,
                                        createdAtEpochMillis = Clock.System.now().toEpochMilliseconds(),
                                        trimmedHashes = trimmed
                                    )
                                )
                                // Not saved: its board or tab went away meanwhile.
                                message = if (saved) "画像pHash NGに登録しました" else "画像NGの保存に失敗しました"
                            }
                            .onFailure { failure ->
                                message = failure.toCompatUserMessage("画像pHashを作成できませんでした")
                            }
                    }
                }
            }
        )
    }
    ascii2dRegisterPost?.let {
        ToshiakiAscii2dRegisterDialog(
            store = store,
            initialEndpoint = ascii2dRegistrationUrl,
            onDismiss = { ascii2dRegisterPost = null },
            onRegistered = { ascii2dRegisterPost = null; message = "登録しました" },
            onFailed = { failure -> message = failure.toCompatUserMessage("画像検索設定の保存に失敗しました") },
            onInvalid = { message = "アドレスが間違っています" }
        )
    }
    message?.let { current ->
        val savedAction = messageState.action as? ToshiakiSaveResultAction.Share
        if (savedAction != null) {
            com.valoser.futacha.shared.ui.board.MediaSaveNotice(messageState.shows, onDismiss = { message = null }, onShare = {
                launchScreenAction {
                    val path = requireNotNull(fileSystem).resolveSavedFile(savedAction.location ?: SaveLocation.Path(MANUAL_SAVE_DIRECTORY), savedAction.file.relativePath).getOrThrow()
                    share("", if (savedAction.file.mediaType == com.valoser.futacha.shared.service.SavedMediaType.VIDEO) "video/*" else "image/*", path)
                }
            })
        } else FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { message = null },
            // R-1c: ten failed names, 「ほか…件」 and 「保存先」 outgrow the dialog at large font scales; scroll instead of cutting off.
            text = { Text(current, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
            dismissButton = {
                when (val action = messageState.action) {
                    is ToshiakiSaveResultAction.Share -> TextButton(onClick = {
                        launchScreenAction {
                            val path = requireNotNull(fileSystem).resolveSavedFile(action.location ?: SaveLocation.Path(MANUAL_SAVE_DIRECTORY), action.file.relativePath).getOrThrow()
                            share("", if (action.file.mediaType == com.valoser.futacha.shared.service.SavedMediaType.VIDEO) "video/*" else "image/*", path)
                        }
                    }) { Text("共有") }
                    is ToshiakiSaveResultAction.RetryFailed -> TextButton(onClick = {
                        val retryTargets = posts.filter { toshiakiMediaIdentity(it) in action.mediaKeys }
                        message = null
                        startBatchSave(retryTargets, action.format, isRetry = true)
                    }) { Text("失敗分を再試行") }
                    null -> Unit
                }
            }
        ) }
    }
    imageSearches.shown?.let { result ->
        ToshiakiReverseImageSearchScreen(
            result = result,
            cookieRepository = cookieRepository,
            onClose = { imageSearches.close() },
            onOpenExternal = openUrl
        )
    }
}

@Composable
internal fun ToshiakiGalleryCell(
    post: ClassicPostSnapshot,
    mediaIdentity: String,
    saveMode: Boolean,
    selected: Boolean,
    apngMarker: Boolean?,
    useOriginalPreview: Boolean,
    reloadToken: Long?,
    saving: Boolean,
    httpClient: FutachaHttp?,
    apngMarkerCache: ToshiakiApngMarkerCache,
    imageLoader: coil3.ImageLoader,
    privacyEnabled: Boolean,
    privacyAlpha: Float,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onApngResolved: (Boolean) -> Unit,
    onPreviewFailed: () -> Unit
) {
    val palette = LocalCompatibilityPalette.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 1.dp, vertical = 2.dp).combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick
        ).then(
            if (saveMode) Modifier.semantics { this.selected = selected; role = androidx.compose.ui.semantics.Role.Checkbox } else Modifier
        ).testTag("compat-gallery-item-${post.postNo}")
    ) {
        val requestedPreviewUrl = resolveCompatPostPreviewUrl(post)
        val originalMediaUrl = resolveCompatViewerMediaUrl(post)
        val isPng = originalMediaUrl
            ?.substringBefore('?')
            ?.substringBefore('#')
            ?.endsWith(".png", ignoreCase = true) == true
        val apngMarkerKnown = apngMarker != null
        val latestOnApngResolved by androidx.compose.runtime.rememberUpdatedState(onApngResolved)
        LaunchedEffect(mediaIdentity, originalMediaUrl, httpClient, apngMarkerCache) {
            if (isPng && !apngMarkerKnown) {
                // Only an answer is kept for the screen: a check that failed (offline, a slow server) is asked again
                // when the cell comes back, instead of hiding the badge for the screen's life.
                val known = if (httpClient == null) false else apngMarkerCache.getOrLoad(originalMediaUrl) {
                    fetchCompatApngMarker(httpClient, originalMediaUrl)
                }.getOrNull()
                if (known != null) latestOnApngResolved(known)
            }
        }
        val previewUrl = if (
            useOriginalPreview &&
            requestedPreviewUrl != originalMediaUrl
        ) originalMediaUrl else requestedPreviewUrl
        var promptImageState by remember(previewUrl, reloadToken) {
            mutableStateOf<coil3.compose.AsyncImagePainter.State?>(null)
        }
        val promptMetadata = rememberGenerationMetadata(originalMediaUrl, promptImageState, visible = !privacyEnabled)
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(1f)
                .background(palette.background)
                .testTag("compat-gallery-image-${post.postNo}")
        ) {
            AsyncImage(
                model = if (reloadToken == null) previewUrl else "$previewUrl#compat-reload=$reloadToken",
                imageLoader = imageLoader,
                contentDescription = "No.${post.postNo}",
                onSuccess = { promptImageState = it },
                onError = {
                    if (requestedPreviewUrl != originalMediaUrl) {
                        onPreviewFailed()
                    }
                },
                // reference app fixes the image itself to a
                // column-width square and uses fitCenter.
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().toshiakiPrivacyImageEffect(
                    if (privacyEnabled) toshiakiPrivacyContentAlpha(privacyAlpha) else 1f
                )
            )
            Text(
                post.position.toString(),
                color = palette.text,
                fontSize = 14.sp,
                modifier = Modifier.align(Alignment.TopEnd)
                    .background(palette.background).padding(horizontal = 2.dp)
            )
            PromptAiBadge(promptMetadata, Modifier.align(Alignment.BottomEnd))
            val mediaUrl = originalMediaUrl
            val mediaBadge = when {
                apngMarker == true -> "APNG"
                mediaUrl != null && isCompatVideoMediaUrl(mediaUrl) ->
                    toshiakiMediaExtension(mediaUrl).uppercase()
                mediaUrl?.substringBefore('?')?.substringBefore('#')
                    ?.endsWith(".gif", ignoreCase = true) == true -> "GIF"
                else -> null
            }
            if (mediaBadge != null) {
                Text(
                    mediaBadge,
                    color = palette.chromeContent,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomStart)
                        .background(palette.chrome).padding(horizontal = 2.dp)
                )
            }
            if (saveMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = null,
                    modifier = Modifier.align(Alignment.TopStart)
                        .testTag("compat-gallery-selection-${post.postNo}"),
                    colors = CheckboxDefaults.colors(
                        checkedColor = palette.chrome,
                        checkmarkColor = palette.chromeContent,
                        uncheckedColor = Color.White
                    )
                )
            }
            if (saving) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(28.dp),
                    color = palette.loadingProgress,
                    strokeWidth = 3.dp
                )
            }
        }
        val firstLine = remember(post.messageHtml) {
            postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN).toCompatPlainTextCached().lineSequence().firstOrNull().orEmpty()
        }
        Text(
            firstLine,
            color = palette.text,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().background(palette.background)
                .padding(horizontal = 2.dp)
        )
    }
}

@Composable
fun ToshiakiAscii2dRegistrationDialog(
    initialEndpoint: String,
    onDismiss: () -> Unit,
    onRegister: (String) -> Unit,
    onInvalid: () -> Unit = {},
    editing: Boolean = false,
    saving: Boolean = false,
) {
    var endpoint by remember(initialEndpoint) { mutableStateOf(initialEndpoint) }
    var invalid by remember(initialEndpoint) { mutableStateOf(false) }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing) "二次元画像類似検索のURL" else "詳細画像検索の設定") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("アドレス ※わかる人向け")
                TextField(
                    value = endpoint,
                    onValueChange = { endpoint = fieldEdit(endpoint, it, 512); invalid = false },
                    isError = invalid,
                    placeholder = { Text("https://") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("compat-ascii2d-address")
                )
                if (invalid) Text("ascii2d.net の検索URLを入力してください。", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { endpoint = DEFAULT_COMPAT_ASCII2D_ENDPOINT; invalid = false }) {
                    Text("初期値に戻す")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = {
                val normalized = endpoint.trim()
                if (isValidCompatAscii2dEndpoint(normalized)) {
                    onRegister(normalized)
                } else if (editing) {
                    invalid = true
                } else {
                    // Preserve the first-use registration dialog's existing behavior.
                    onDismiss()
                    onInvalid()
                }
            }) {
                Text(if (editing) "保存" else "登録する")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    ) }
}

/**
 * Registers ascii2d search: its address and its switch in one change, so a failure, a kill or a second press never
 * leaves one without the other. Throws when it was not saved. The only write of the two settings.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun saveToshiakiAscii2dRegistration(store: ClassicStore, endpoint: String) =
    store.savePreferences(mapOf(TOSHIAKI_ASCII2D_ENDPOINT_KEY to endpoint, TOSHIAKI_ASCII2D_ENABLED_KEY to "ON"))

/**
 * The registration asked from an image search: saved first, then closed and told 「登録しました」 ([onRegistered]); a
 * save that failed keeps the dialog open and tells why ([onFailed]); a second press while saving does nothing. Before,
 * the two settings were saved one by one after the dialog had already closed and said it was done.
 */
@Composable
internal fun ToshiakiAscii2dRegisterDialog(
    store: ClassicStore,
    initialEndpoint: String,
    onDismiss: () -> Unit,
    onRegistered: () -> Unit,
    onFailed: (Throwable) -> Unit,
    onInvalid: () -> Unit,
    @com.valoser.futacha.shared.util.OutlivesTheScreen save: suspend (ClassicStore, String) -> Unit = ::saveToshiakiAscii2dRegistration,
) {
    val scope = rememberCoroutineScope()
    val registrationLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    var saving by remember { mutableStateOf(false) }
    ToshiakiAscii2dRegistrationDialog(
        initialEndpoint = initialEndpoint,
        onDismiss = { if (!saving) onDismiss() },
        onRegister = { endpoint ->
            if (!saving) {
                saving = true
                val _ = scope.launch {
                    com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { registrationLastingWork.async { save(store, endpoint) }.await() }
                        .onSuccess { onRegistered() }
                        .onFailure { failure -> saving = false; onFailed(failure) }
                }
            }
        },
        onInvalid = onInvalid,
        saving = saving,
    )
}

/** Whether every distinct media of the gallery is selected (duplicates share one key). */
internal fun toshiakiGalleryAllSelected(selected: Set<String>, allMediaKeys: Set<String>): Boolean =
    selected.containsAll(allMediaKeys)

/** File-name suffix of a gallery selection ZIP: `selected_yyyyMMdd-HHmmss[_retryN]`. */
internal fun toshiakiSelectionZipFileSuffix(
    nowEpochMillis: Long,
    retryAttempt: Int?,
    timeZone: TimeZone = TimeZone.currentSystemDefault()
): String {
    val local = kotlin.time.Instant.fromEpochMilliseconds(nowEpochMillis).toLocalDateTime(timeZone)
    fun Int.two() = toString().padStart(2, '0')
    return buildString {
        append("selected_")
        append(local.year.toString().padStart(4, '0'))
        append(local.month.number.two())
        append(local.day.two())
        append('-')
        append(local.hour.two())
        append(local.minute.two())
        append(local.second.two())
        if (retryAttempt != null) append("_retry").append(retryAttempt)
    }
}
