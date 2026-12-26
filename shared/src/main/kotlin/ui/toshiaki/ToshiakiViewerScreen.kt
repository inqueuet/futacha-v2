@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.rememberUnmeteredNetwork
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import androidx.compose.runtime.mutableStateListOf
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.image.rememberGenerationMetadata
import com.valoser.futacha.shared.ui.image.PromptInfoAction

import com.valoser.futacha.shared.ui.image.rememberViewerImagePainter

import androidx.compose.animation.core.snap
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.HardwareShortcutsSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.reconcileCompatToolbar
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.ui.board.VideoMediaInfo
import com.valoser.futacha.shared.ui.board.formatVideoMediaInfoLines
import com.valoser.futacha.shared.ui.board.formatMediaLoadFailure
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.time.Clock
import com.valoser.futacha.shared.classic.classicApuSmallThumbnailUrl
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.util.StateRef

/** The post's words as the media info dialog shows them. */
internal fun toshiakiViewerInfoComment(messageHtml: String): String =
    com.valoser.futacha.shared.parser.messageHtmlToPlainText(postBodyHtmlFor(messageHtml, PostTextUse.LEAVES_THE_SCREEN)).trim()

@Composable
internal fun ToshiakiViewerScreen(
    tab: ClassicTab,
    initialIndex: Int,
    initialPostNo: String? = null,
    preparedSnapshot: com.valoser.futacha.shared.classic.ClassicThreadSnapshot? = null,
    /** としあき(仮) follows 参考アプリ 18-20's video defaults; ふたちゃ's shared viewer keeps its own until set. */
    followsFutabaViewer: Boolean = true,
    directMediaUrl: String? = null,
    directSourcePosition: Int? = null,
    store: ClassicStore,
    toolbarRefreshToken: Long = 0L,
    preferences: Map<String, String>,
    ngRules: List<ClassicNgRule>,
    commonNgRules: List<ClassicNgRule> = emptyList(),
    httpClient: FutachaHttp?,
    fileSystem: FileSystem?,
    cookieRepository: CookieRepository? = null,
    onToolbarEdit: () -> Unit,
    onShowSourcePost: (ScrollAnchor) -> Unit,
    onOpenGallery: (Int, String?) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCommonSettings: () -> Unit,
    onOpenHelp: () -> Unit = {},
    onBack: () -> Unit,
    saveCoroutineScope: com.valoser.futacha.shared.ui.LastingWork? = null,
    returnPosition: ToshiakiViewerReturnPosition? = null,
    onSaveNotice: (String) -> Unit
) {
    val compositionLastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val viewerLastingWork = saveCoroutineScope ?: compositionLastingWork
    val tabKey = tab.key
    val scope = rememberCoroutineScope()
    val screenPresent = remember { booleanArrayOf(true) }
    DisposableEffect(Unit) { onDispose { screenPresent[0] = false } }
    val openUrl = rememberUrlLauncher()
    val share = rememberCompatShareLauncher()
    val clipboard = com.valoser.futacha.shared.ui.rememberPlainTextClipboard()
    val imageLoader = LocalFutachaImageLoader.current
    var loadedPosts by remember(tabKey, directMediaUrl, directSourcePosition, initialIndex, initialPostNo) {
        mutableStateOf<List<ClassicPostSnapshot>?>(null)
    }
    val posts = loadedPosts.orEmpty()
    val pagerKeys = remember(posts) { toshiakiUniqueMediaKeys(posts) }
    var snapshotRevision by remember(tabKey) { mutableLongStateOf(tab.snapshotRevision) }
    var chromeVisible by remember { mutableStateOf(true) }
    // may 1447447697: a mute for the viewer's videos, kept while the viewer is open.
    var videoMuted by remember { mutableStateOf(false) }
    // Each menu is about the picture it was opened on, whatever the page shows by the time a line of it is pressed (NG
    // that came late takes a picture out, and the page is another one); it closes when that picture leaves the viewer.
    var quickMenuOn by remember { mutableStateOf<ToshiakiPictureId?>(null) }
    var imageSearchOn by remember { mutableStateOf<ToshiakiPictureId?>(null) }
    var ascii2dRegistrationOpen by remember { mutableStateOf(false) }
    var ascii2dRegistrationUrl by remember { mutableStateOf("") }
    val imageSearches = remember { ToshiakiImageSearches() }
    var topOverflowOpen by remember { mutableStateOf(false) }
    var toolbarOverflowOn by remember { mutableStateOf<ToshiakiPictureId?>(null) }
    val messageState = remember { ToshiakiResultMessageState() }
    var message by messageState

    fun launchScreenAction(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): Job =
        scope.launchCompatScreenAction("CompatViewer", { failure ->
            message = failure.toCompatUserMessage("操作に失敗しました")
        }, block)
    var infoOpen by remember { mutableStateOf(false) }
    // Per image: reading one image's information no longer keeps the next one's from being read (L56).
    var infoLoadingUrls by remember { mutableStateOf<Set<String>>(emptySet()) }
    var remoteMediaInfo by remember { mutableStateOf<Map<String, ToshiakiRemoteMediaInfo>>(emptyMap()) }
    var remoteExifInfo by remember { mutableStateOf<Map<String, ToshiakiExifInfo>>(emptyMap()) }
    // Dimensions are only metadata for the optional information dialog. They
    // are not rendering state, so keeping them as a plain screen-local cache
    // prevents a Pager child from invalidating/recomposing the parent while
    // HorizontalPager is subcomposing its pages.
    val mediaDimensions = remember(tabKey) { mutableMapOf<String, Pair<Int, Int>>() }
    val videoMediaInfo = remember(tabKey) { mutableStateMapOf<String, VideoMediaInfo>() }
    // Only the image being saved is blocked; saving the next image while one is still
    // writing used to be dropped silently, leaving gaps in rapid saves (aimg seq31).
    val savingUrls = remember { mutableStateListOf<String>() }
    var toolbarItems by remember { mutableStateOf(reconcileCompatToolbar(ClassicToolbarSurface.VIEWER, emptyList())) }
    // Telephoto's FlickToDismiss keeps the unmodified drag offset as state. The
    // rubber-banded value is only used for rendering; using the rendered value
    // for the threshold makes the compat mode require roughly twice the reference app
    // distance before dismissing.
    var verticalRawOffset by remember { mutableFloatStateOf(0f) }
    var verticalDismissAnimating by remember { mutableStateOf(false) }
    // The current page's zoom (Telephoto's, kept in the page): the pager stops paging and the swipe to close is off.
    var isZoomed by remember { mutableStateOf(false) }
    var viewerReloadTokens by remember(tabKey) { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var verticalResetJob by remember { mutableStateOf<Job?>(null) }
    val verticalVelocityTracker = remember { VelocityTracker() }
    val mediaSaver = remember(httpClient, fileSystem) {
        if (httpClient != null && fileSystem != null) SingleMediaSaveService(httpClient, fileSystem) else null
    }
    val withSaveDestination = rememberCompatManualSaveDestinationLauncher(store, preferences) {
        message = it.toCompatUserMessage("保存先の設定を記録できませんでした")
    }
    val manualSaveLocation = parseCompatSaveLocation(
        preferences.classicPreferenceValue("storage", "dummyDownloadDir", "保存ファイルの保存先")
    )
    val verticalSwipeCloseEnabled = preferences.classicPreferenceValue(
        "control", "controlViewerSwipeClose", "下にスワイプして閉じる", "縦にスワイプして閉じる"
    ) != "OFF"
    // ふたちゃ拡張（既定OFF）：ダブルタップで押した所を拡大・元に戻す。OFF は原作どおり表示形式の切り替え。
    val doubleTapZoom = preferences.classicPreferenceValue(
        "control", TOSHIAKI_VIEWER_DOUBLE_TAP_ZOOM_KEY, "ダブルタップで拡大"
    ) == "ON"
    val upsThumbnailMethod = preferences.classicPreferenceValue(
        "thread", "threadUpsThumbMethod", "あぷ小のサムネイルの読み込み", "あぷ小の読み込み"
    ) ?: TOSHIAKI_DEFAULT_APU_SMALL_THUMB_METHOD
    val showDeletedContent = preferences.classicPreferenceValue(
        "thread", "threadAdminDeleteShow", "削除されたレスを表示"
    ) == "ON"
    val wifiConnected = rememberUnmeteredNetwork()
    val threadPrivacyEnabled = preferences.toshiakiPrivacyEnabled()
    val threadPrivacyAlpha = parseCompatPercent(
        preferences.classicPreferenceValue("thread", "commonPrivacyAlpha", "プライバシー透明度")
    )
    val viewerPreloadMode = preferences.classicPreferenceValue(
        "viewer", "viewerPreloadMode", "前後の画像を先読みする"
    ) ?: "常に利用する"
    val switchWebmToMp4 = preferences.classicPreferenceValue(
        "viewer", "viewerWebMSwitchMp4", "WebMをMP4で再生する"
    ) == "ON"
    val viewerBehaviour = toshiakiViewerBehaviour(preferences, reference = followsFutabaViewer)
    val platformContext = LocalPlatformContext.current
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
        showDeletedContent,
        directMediaUrl,
        directSourcePosition,
        initialIndex,
        initialPostNo
    ) {
        try {
            val snapshot = preparedSnapshot ?: store.loadThreadSnapshot(tabKey)
            snapshotRevision = snapshot?.revision ?: tab.snapshotRevision
            val rawPosts = snapshot
                ?.let { loadedSnapshot ->
                    if (preparedSnapshot != null) loadedSnapshot
                    else withContext(AppDispatchers.parsing) { normalizeCompatThreadSnapshot(loadedSnapshot) }
                }
                ?.posts
                .orEmpty()
                .let { posts ->
                    presentCompatPostsForDeletedVisibilityOffMain(posts, showDeletedContent)
                }
            // One picture opened from a link goes through the same decision as the whole list.
            val direct = directMediaUrl?.let { url ->
                val sourcePost = rawPosts.firstOrNull { it.postNo == initialPostNo }
                ClassicPostSnapshot(
                    position = directSourcePosition ?: sourcePost?.position ?: 0,
                    postNo = initialPostNo ?: sourcePost?.postNo ?: tab.threadNo,
                    timestamp = sourcePost?.timestamp.orEmpty(),
                    messageHtml = sourcePost?.messageHtml.orEmpty(),
                    imageUrl = url,
                    thumbnailUrl = classicApuSmallThumbnailUrl(url).takeIf { isCompatVideoMediaUrl(url) },
                    mediaKey = "direct::$url"
                )
            }
            collectToshiakiShownMedia(httpClient, store, rawPosts, mediaRules, direct) { visibleMedia ->
                loadedPosts = visibleMedia
            }
        } catch (cancelled: CancellationException) {
            Logger.e("CompatViewer", "Media list load timed out", cancelled.toshiakiTimeoutFailureOrThrow())
            message = "画像一覧を読み込めませんでした"
            loadedPosts = emptyList()
        } catch (failure: Throwable) {
            Logger.e("CompatViewer", "Media list load failed", failure)
            message = "画像一覧を読み込めませんでした"
            loadedPosts = emptyList()
        }
    }
    LaunchedEffect(toolbarRefreshToken) {
        runSuspendCatchingPreservingCancellation { store.loadToolbar(ClassicToolbarSurface.VIEWER) }
            .onSuccess { toolbarItems = it }
            .onFailure { failure ->
                Logger.e("CompatViewer", "Toolbar load failed", failure)
                message = "ツールバー設定を読み込めませんでした"
            }
    }
    if (posts.isEmpty()) {
        // Never create a placeholder pager with pageCount=1: it can paint
        // page zero before the asynchronously loaded launch identity is applied.
        BackHandler(onBack = onBack)
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            IconButton(onClick = onBack, modifier = Modifier.statusBarsPadding()) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る", tint = Color.White)
            }
            if (loadedPosts == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            } else {
                Text(message ?: "表示できる画像がありません", color = Color.White, modifier = Modifier.align(Alignment.Center))
            }
        }
        return
    }
    // Resolve the actual media identity before the very first pager measure.
    // No corrective scroll (and no intervening wrong-image frame) is needed.
    val pagerState = rememberPagerState(
        initialPage = toshiakiViewerInitialPage(posts,
            returnPosition?.mediaIdentity ?: initialPostNo, returnPosition?.index ?: initialIndex)
    ) { posts.size }
    // The pager retains the current media by its layout key when the list changes.
    // Only record a position after its measured page agrees with the current list.
    LaunchedEffect(pagerState, pagerKeys, returnPosition) {
        if (returnPosition == null) return@LaunchedEffect
        snapshotFlow {
            val index = pagerState.currentPage
            val measuredKey = pagerState.layoutInfo.visiblePagesInfo.firstOrNull { it.index == index }?.key
            posts.getOrNull(index)?.takeIf { measuredKey != null && measuredKey == pagerKeys.getOrNull(index) }
                ?.let { index to toshiakiMediaIdentity(it) }
        }.collect { position ->
            position?.let { (index, identity) -> returnPosition.update(index, identity) }
        }
    }
    val canDismissVertically = verticalSwipeCloseEnabled && !isZoomed
    // Read inside the gesture detectors, so a new list or callback never restarts them mid-drag (A11, A12).
    val latestOnBack by rememberUpdatedState(onBack)
    val latestPageCount by rememberUpdatedState(posts.size)
    ApplyCompatViewerSystemBars(hidden = !chromeVisible)
    BackHandler(enabled = !chromeVisible) { chromeVisible = true }
    LaunchedEffect(pagerState.currentPage) {
        // A new current image page reports its own zoom right after this; a video page is never zoomed here.
        isZoomed = false
        verticalRawOffset = 0f
        verticalDismissAnimating = false
    }
    val imagePrefetcher = remember(imageLoader) { com.valoser.futacha.shared.ui.image.ImagePrefetcher(imageLoader) }
    DisposableEffect(imagePrefetcher) { onDispose { imagePrefetcher.close() } }
    // Telephoto asks for a frame about the screen's size (and reads tiles from the disk cache once zoomed), so the
    // neighbours are warmed at the screen's size too, not at Size.ORIGINAL.
    val prefetchSize = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    LaunchedEffect(pagerState.currentPage, viewerPreloadMode, wifiConnected, upsThumbnailMethod, posts, prefetchSize) {
        val currentUrl = posts.getOrNull(pagerState.currentPage)?.let(::resolveCompatViewerMediaUrl)
        val requests = if (!shouldPreloadCompatViewer(viewerPreloadMode, wifiConnected)) emptyList() else {
            listOf(pagerState.currentPage - 1, pagerState.currentPage + 1)
                .mapNotNull(posts::getOrNull)
                .mapNotNull { post ->
                    // Respect the preview setting, but warm the source URL the
                    // page decodes. A 1024px decode of the preview URL never
                    // produced a cache hit for the viewer page.
                    if (resolveCompatPostPreviewUrl(post, upsThumbnailMethod, wifiConnected) == null) return@mapNotNull null
                    val url = resolveCompatViewerMediaUrl(post) ?: return@mapNotNull null
                    if (isCompatVideoMediaUrl(url)) return@mapNotNull null
                    ImageRequest.Builder(platformContext)
                        .data(url)
                        .toshiakiImageFallbackPolicy()
                        .crossfade(false)
                        .size(prefetchSize.width.coerceAtLeast(1), prefetchSize.height.coerceAtLeast(1)).scale(coil3.size.Scale.FIT)
                        .build()
                }
        }
        imagePrefetcher.update(requests, currentUrl)
    }
    fun saveCurrentNow(mediaUrl: String, shareAfterSave: Boolean, selectedLocation: SaveLocation?) {
        saveToshiakiViewerMediaNow(
            mediaUrl = mediaUrl,
            shareAfterSave = shareAfterSave,
            selectedLocation = selectedLocation,
            fileSystem = fileSystem,
            mediaSaver = mediaSaver,
            messageRef = StateRef({ message }, { message = it }),
            messageState = messageState,
            onSaveNotice = onSaveNotice,
            saveCoroutineScope = saveCoroutineScope ?: compositionLastingWork,
            savingUrls = savingUrls,
            scope = scope,
            screenPresent = screenPresent,
            share = share,
            tab = tab,
        )
    }
    val choosePhotoSaveDestination = com.valoser.futacha.shared.ui.board.rememberPhotoSaveDestination(httpClient, fileSystem, preferences, store) { message = it }
    val pagePicture = posts.getOrNull(pagerState.currentPage)
    fun pictureAt(id: ToshiakiPictureId?): ClassicPostSnapshot? = id?.let { posts.firstOrNull { post -> post.toshiakiPictureId() == it } }
    LaunchedEffect(posts, quickMenuOn, imageSearchOn, toolbarOverflowOn) {
        if (pictureAt(quickMenuOn) == null) quickMenuOn = null
        if (pictureAt(imageSearchOn) == null) imageSearchOn = null
        if (toolbarOverflowOn != NO_VIEWER_PICTURE && pictureAt(toolbarOverflowOn) == null) toolbarOverflowOn = null
    }
    fun savePicture(picture: ClassicPostSnapshot?, shareAfterSave: Boolean) {
        val mediaUrl = picture?.let(::resolveCompatViewerMediaUrl) ?: return
        if (mediaUrl in savingUrls) return
        if (shareAfterSave) withSaveDestination { saveCurrentNow(mediaUrl, true, it) }
        else choosePhotoSaveDestination(mediaUrl) { withSaveDestination { saveCurrentNow(mediaUrl, false, it) } }
    }
    fun searchAscii2d(mediaUrl: String?) {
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
            ascii2dRegistrationOpen = true
            return
        }
        searchToshiakiAscii2dImage(toshiakiAscii2dEndpoint(preferences), mediaUrl, client, imageSearches, scope) { message = it }
    }
    fun searchGoogle(mediaUrl: String?, mode: ToshiakiGoogleImageSearchMode) {
        searchToshiakiGoogleImage(mode, mediaUrl, httpClient, imageSearches, scope) { message = it }
    }
    val imageSearchTargets = toshiakiImageSearchActionTargets(preferences[TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY])
    fun searchUrlTarget(mediaUrl: String?, target: ToshiakiImageSearchTarget) {
        searchToshiakiUrlTargetImage(target, mediaUrl, imageSearches) { message = it }
    }
    fun searchFileTarget(mediaUrl: String?, target: ToshiakiImageSearchTarget) {
        searchToshiakiFileTargetImage(target, mediaUrl, httpClient, imageSearches, scope) { message = it }
    }
    fun searchConfiguredTarget(mediaUrl: String?, target: ToshiakiImageSearchTarget) {
        when (target) {
            ToshiakiImageSearchTarget.GOOGLE_FILE ->
                searchGoogle(mediaUrl, ToshiakiGoogleImageSearchMode.GOOGLE_FILE)
            ToshiakiImageSearchTarget.GOOGLE_URL ->
                searchGoogle(mediaUrl, ToshiakiGoogleImageSearchMode.LEGACY)
            ToshiakiImageSearchTarget.LENS_FILE ->
                searchGoogle(mediaUrl, ToshiakiGoogleImageSearchMode.LENS_FILE)
            ToshiakiImageSearchTarget.LENS_URL ->
                searchGoogle(mediaUrl, ToshiakiGoogleImageSearchMode.LENS_URL)
            ToshiakiImageSearchTarget.ASCII2D_URL -> searchAscii2d(mediaUrl)
            else -> if (target.method == ToshiakiImageSearchMethod.FILE) {
                searchFileTarget(mediaUrl, target)
            } else {
                searchUrlTarget(mediaUrl, target)
            }
        }
    }
    fun searchPicture(picture: ClassicPostSnapshot?) {
        if (imageSearchTargets.isEmpty()) {
            message = "画像検索が設定されていません"
        } else {
            imageSearchOn = picture?.toshiakiPictureId()
        }
    }
    fun readCurrentInfo() {
        val mediaUrl = posts.getOrNull(pagerState.currentPage)?.let(::resolveCompatViewerMediaUrl) ?: return
        val client = httpClient ?: return
        // Only what is not read yet: a failed Exif read is asked again, a read one is not.
        val ask = toshiakiViewerInfoToAsk(mediaUrl in remoteMediaInfo, remoteExifInfo[mediaUrl])
        if (!ask.any || mediaUrl in infoLoadingUrls) return
        infoLoadingUrls = infoLoadingUrls + mediaUrl
        launchScreenAction {
            try {
                if (ask.media) {
                    fetchCompatRemoteMediaInfo(client, mediaUrl)
                        .onSuccess { info -> remoteMediaInfo = remoteMediaInfo + (mediaUrl to info) }
                        // Not shown, as before: the info row stays as it was; the next page shown asks again.
                        .onFailure { Logger.w("CompatViewer", "media info not read: ${it::class.simpleName}") }
                }
                if (ask.exif) {
                    val exif = if (isCompatVideoMediaUrl(mediaUrl)) ToshiakiExifInfo.NotApplicable
                    else fetchCompatExifSummary(client, mediaUrl).fold({ ToshiakiExifInfo.Read(it) }, { ToshiakiExifInfo.Unavailable })
                    remoteExifInfo = remoteExifInfo + (mediaUrl to exif)
                }
            } finally {
                infoLoadingUrls = infoLoadingUrls - mediaUrl
            }
        }
    }
    fun showCurrentInfo() {
        infoOpen = true
        readCurrentInfo()
    }
    // A page turned while the information is shown reads that image's too.
    LaunchedEffect(infoOpen, pagerState.currentPage) {
        if (infoOpen) readCurrentInfo()
    }
    pictureAt(imageSearchOn)?.let { picture ->
        ToshiakiLegacyChoiceDialog(
            onDismiss = { imageSearchOn = null },
            choices = imageSearchTargets.map { it.label },
            testTag = "compat-viewer-image-search-menu",
            onChoice = { label ->
                imageSearchTargets.firstOrNull { it.label == label }
                    ?.let { searchConfiguredTarget(resolveCompatViewerMediaUrl(picture), it) }
            }
        )
    }
    if (ascii2dRegistrationOpen) {
        ToshiakiAscii2dRegisterDialog(
            store = store,
            initialEndpoint = ascii2dRegistrationUrl,
            onDismiss = { ascii2dRegistrationOpen = false },
            onRegistered = { ascii2dRegistrationOpen = false; message = "登録しました" },
            onFailed = { failure -> message = failure.toCompatUserMessage("画像検索設定の保存に失敗しました") },
            onInvalid = { message = "アドレスが間違っています" }
        )
    }
    fun viewerActionsOn(picture: ClassicPostSnapshot?): Map<String, () -> Unit> = buildMap {
        val at = posts.indexOfFirst { it === picture }
        if (pagerState.currentPage > 0) {
            put("left") {
                launchScreenAction { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
            }
        }
        if (pagerState.currentPage < posts.lastIndex) {
            put("right") {
                launchScreenAction { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
            }
        }
        put("download") { savePicture(picture, shareAfterSave = false) }
        put("search") { searchPicture(picture) }
        put("back") {
            when (val target = toshiakiViewerNavigationTarget("back", posts, at, snapshotRevision)) {
                is ToshiakiViewerNavigationTarget.SourcePost -> onShowSourcePost(target.anchor)
                else -> Unit
            }
        }
        if (directMediaUrl == null) {
            put("gallery") {
                when (val target = toshiakiViewerNavigationTarget("gallery", posts, at, snapshotRevision)) {
                    is ToshiakiViewerNavigationTarget.Gallery -> onOpenGallery(target.index, target.mediaIdentity)
                    else -> Unit
                }
            }
        }
        put("share") { savePicture(picture, shareAfterSave = true) }
        put("info") { showCurrentInfo() }
        put("screen") { chromeVisible = !chromeVisible }
        put("privacy") {
            val enabled = threadPrivacyEnabled
            launchScreenAction {
                viewerLastingWork.async { store.savePreference(
                    TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY,
                    if (enabled) "OFF" else "ON"
                ) }.await()
            }
        }
        put("reload") {
            picture
                ?.let(::resolveCompatViewerMediaUrl)
                ?.let { mediaUrl ->
                    viewerReloadTokens = viewerReloadTokens +
                        (mediaUrl to Clock.System.now().toEpochMilliseconds())
                    message = "再読み込みしました"
                }
        }
    }
    val viewerActions = viewerActionsOn(pagePicture)
    val currentViewerMediaUrl = pagePicture?.let(::resolveCompatViewerMediaUrl)
    val viewerTopOverflowLabels = remember { toshiakiViewerTopOverflowLabels() }
    val currentViewerFileName = currentViewerMediaUrl
        ?.substringAfterLast('/')
        ?.substringBefore('?')
        ?.takeIf { it.isNotBlank() }
    ToshiakiViewerScaffold(
        canDismissVertically = canDismissVertically,
        chromeVisibleRef = StateRef({ chromeVisible }, { chromeVisible = it }),
        currentViewerFileName = currentViewerFileName,
        doubleTapZoom = doubleTapZoom,
        imageLoader = imageLoader,
        isZoomedRef = StateRef({ isZoomed }, { isZoomed = it }),
        latestOnBackRef = StateRef({ latestOnBack }),
        latestPageCountRef = StateRef({ latestPageCount }),
        launchScreenAction = { launchScreenAction(it) },
        mediaDimensions = mediaDimensions,
        onBack = onBack,
        onOpenCommonSettings = onOpenCommonSettings,
        onOpenHelp = onOpenHelp,
        onOpenSettings = onOpenSettings,
        onToolbarEdit = onToolbarEdit,
        openUrl = openUrl,
        pagerKeys = pagerKeys,
        pagerState = pagerState,
        platformContext = platformContext,
        posts = posts,
        quickMenuRef = StateRef({ quickMenuOn != null }, { open -> quickMenuOn = if (open) posts.getOrNull(pagerState.currentPage)?.toshiakiPictureId() else null }),
        switchWebmToMp4 = switchWebmToMp4,
        tab = tab,
        threadPrivacyAlpha = threadPrivacyAlpha,
        threadPrivacyEnabled = threadPrivacyEnabled,
        toolbarItemsRef = StateRef({ toolbarItems }, { toolbarItems = it }),
        toolbarOverflowOpenRef = StateRef({ toolbarOverflowOn != null }, { open -> toolbarOverflowOn = if (open) posts.getOrNull(pagerState.currentPage)?.toshiakiPictureId() ?: NO_VIEWER_PICTURE else null }),
        topOverflowOpenRef = StateRef({ topOverflowOpen }, { topOverflowOpen = it }),
        verticalDismissAnimatingRef = StateRef({ verticalDismissAnimating }, { verticalDismissAnimating = it }),
        verticalRawOffsetRef = StateRef({ verticalRawOffset }, { verticalRawOffset = it }),
        verticalResetJobRef = StateRef({ verticalResetJob }, { verticalResetJob = it }),
        verticalVelocityTracker = verticalVelocityTracker,
        videoMediaInfo = videoMediaInfo,
        videoMutedRef = StateRef({ videoMuted }, { videoMuted = it }),
        viewerActions = viewerActions,
        viewerBehaviour = viewerBehaviour,
        viewerReloadTokensRef = StateRef({ viewerReloadTokens }, { viewerReloadTokens = it }),
        viewerTopOverflowLabels = viewerTopOverflowLabels,
    )
    val copyImageUrl = com.valoser.futacha.shared.ui.image.rememberImageCopyAction(httpClient) { message = it }
    pictureAt(quickMenuOn)?.let { picture ->
        val pictureUrl = resolveCompatViewerMediaUrl(picture)
        val copyImage: (() -> Unit)? = copyImageUrl
            ?.takeIf { com.valoser.futacha.shared.ui.image.isImageCopyTarget(pictureUrl) }
            ?.let { copy -> { pictureUrl?.let(copy) } }
        ToshiakiLegacyChoiceDialog(
            onDismiss = { quickMenuOn = null },
            choices = toshiakiViewerQuickMenuLabels() + if (copyImage != null) listOf("画像をコピー") else emptyList(),
            enabled = { it == "検索" || pictureUrl !in savingUrls },
            testTag = "compat-viewer-quick-menu",
            onChoice = { choice ->
                when (choice) {
                    "保存" -> savePicture(picture, shareAfterSave = false)
                    "共有" -> savePicture(picture, shareAfterSave = true)
                    "検索" -> searchPicture(picture)
                    "画像をコピー" -> copyImage?.invoke()
                }
            }
        )
    }
    val overflowPicture = pictureAt(toolbarOverflowOn)
    if (overflowPicture != null || toolbarOverflowOn == NO_VIEWER_PICTURE) {
        ViewerToolbarOverflowDialog(
            items = toolbarItems,
            actions = viewerActionsOn(overflowPicture),
            currentUrl = overflowPicture?.let(::resolveCompatViewerMediaUrl),
            onCopyUrl = { url -> clipboard.setText(url) { message = "URLをコピーしました" } },
            onOpenUrl = openUrl,
            onShareUrl = { url -> share(url, "text/plain", null) },
            onShareImage = { savePicture(overflowPicture, shareAfterSave = true) },
            onDismiss = { toolbarOverflowOn = null }
        )
    }
    if (infoOpen) {
        val current = posts.getOrNull(pagerState.currentPage)
        val mediaUrl = current?.let(::resolveCompatViewerMediaUrl)
        val mediaInfo = mediaUrl?.let(remoteMediaInfo::get)
        val exifInfo = mediaUrl?.let(remoteExifInfo::get)?.text
        val dimensions = mediaUrl?.let(mediaDimensions::get)
        val videoInfo = mediaUrl?.let(videoMediaInfo::get)
        val isVideo = mediaUrl?.let(::isCompatVideoMediaUrl) == true
        val infoLoading = mediaUrl != null && mediaUrl in infoLoadingUrls
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { infoOpen = false },
            title = { Text(if (isVideo) "動画情報" else "画像情報") },
            text = {
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    Text("${pagerState.currentPage + 1} / ${posts.size}")
                    current?.let { post ->
                        Text("No.${post.postNo}")
                        // The post's own words, so the comment is read without going back to the thread.
                        val comment = remember(post.messageHtml) { toshiakiViewerInfoComment(post.messageHtml) }
                        if (comment.isNotEmpty()) Text("コメント:\n$comment", modifier = Modifier.testTag("compat-viewer-info-comment"))
                        Text("ファイル: ${mediaUrl?.substringAfterLast('/')?.substringBefore('?').orEmpty()}")
                        Text("形式: ${mediaInfo?.contentType ?: mediaUrl?.substringAfterLast('.', "不明")?.substringBefore('?')?.uppercase()}")
                        Text("サイズ: ${formatCompatMediaByteSize(mediaInfo?.contentLengthBytes)}")
                        if (isVideo) {
                            val resolvedVideoInfo = videoInfo ?: dimensions?.let { (width, height) ->
                                VideoMediaInfo(width = width, height = height)
                            }
                            val technicalLines = resolvedVideoInfo?.let(::formatVideoMediaInfoLines).orEmpty()
                            if (technicalLines.none { it.startsWith("解像度:") }) {
                                Text("解像度: 不明")
                            }
                            technicalLines.forEach { Text(it) }
                        } else {
                            Text("解像度: ${dimensions?.let { "${it.first} × ${it.second}" } ?: "不明"}")
                            Text("Exif:\n${exifInfo ?: if (infoLoading) "取得中…" else "未取得"}")
                        }
                        Text(mediaUrl.orEmpty())
                        if (infoLoading) CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { infoOpen = false }) { Text("閉じる") } }
        ) }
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
            text = { Text(current) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("OK") } },
            dismissButton = {
                (messageState.action as? ToshiakiSaveResultAction.Share)?.let { action ->
                    TextButton(onClick = {
                        launchScreenAction {
                            val path = requireNotNull(fileSystem).resolveSavedFile(action.location ?: SaveLocation.Path(MANUAL_SAVE_DIRECTORY), action.file.relativePath).getOrThrow()
                            share("", if (action.file.mediaType == com.valoser.futacha.shared.service.SavedMediaType.VIDEO) "video/*" else "image/*", path)
                        }
                    }) { Text("共有") }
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

/**
 * Image content for one viewer page (としあき, ふたばー風 and ふたったー風 share it). Owner 2026-12-09 (standard parts or
 * well-known OSS): the image is Telephoto's ZoomableAsyncImage, as in ふたちゃ's viewer. It decodes a screen-size frame
 * and, once zoomed, only the tiles in view at the resolution needed (sub-sampling), so a large image is never decoded and
 * redrawn whole (the old Size.ORIGINAL request is gone). Pinch, pan with a fling, the edges, and a mouse wheel are
 * Telephoto's; the zoom state lives in this page, so a pointer event never recomposes the Scaffold or the pager.
 * - Unzoomed, a one-finger drag is left to the pager (turn the page) and to the swipe to close.
 * - A double tap cycles fit / width / original, or with [onDoubleTapZoom] zooms in around the tapped point and back.
 * - With [onDoubleTapZoom], tap then touch again and slide with one finger to zoom, in the way [quickZoomIn] says;
 *   without it, Telephoto's own one-finger zoom (slide down zooms in) is there.
 */
@Composable
internal fun ToshiakiViewerImagePage(
    post: ClassicPostSnapshot?,
    mediaUrl: String?,
    reloadSuffix: String,
    isCurrentPage: Boolean,
    resetKey: Int,
    privacyEnabled: Boolean,
    privacyAlpha: Float,
    onZoomedChanged: (Boolean) -> Unit,
    onDimensionsKnown: (Int, Int) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    /**
     * ふたばー風 only: a double tap zooms in around the tapped point and again zooms out (the others cycle fit / width /
     * original). Called with true when it zoomed in; null (the default) keeps the cycle.
     */
    onDoubleTapZoom: ((zoomedIn: Boolean) -> Unit)? = null,
    quickZoomIn: ViewerQuickZoomIn = ViewerQuickZoomIn.SLIDING_DOWN
) {
    val platformContext = LocalPlatformContext.current
    val imageLoader = LocalFutachaImageLoader.current
    var displayMode by remember(mediaUrl) { mutableIntStateOf(0) }
    val thumbnailUrl = toshiakiViewerThumbnailFallbackUrl(post?.thumbnailUrl, mediaUrl)
    LaunchedEffect(resetKey, mediaUrl) {
        displayMode = 0
    }

    // BoxWithConstraints gives the viewport size without a State write from
    // the layout phase (an onSizeChanged write during HorizontalPager
    // measurement crashed with "Unsupported concurrent change").
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val viewportSize = with(density) {
            IntSize(
                maxWidth.roundToPx().coerceAtLeast(1),
                maxHeight.roundToPx().coerceAtLeast(1)
            )
        }
        val thumbnailRequest = remember(platformContext, mediaUrl, thumbnailUrl, viewportSize, reloadSuffix) {
            val url = thumbnailUrl?.plus(reloadSuffix)
            url?.let {
                ImageRequest.Builder(platformContext)
                    .data(it)
                    .toshiakiImageFallbackPolicy()
                    .crossfade(false)
                    .size(viewportSize.width, viewportSize.height).scale(coil3.size.Scale.FIT)
                    .build()
            }
        }
        // The reference app decodes the source URL itself; a thumbnail is
        // only an error fallback and never the normal first frame.
        var sourceLoad by remember(mediaUrl, reloadSuffix) {
            mutableStateOf<ToshiakiViewerSourceLoad>(ToshiakiViewerSourceLoad.Loading)
        }
        val sourceRequest = remember(platformContext, mediaUrl, reloadSuffix) {
            mediaUrl?.let { url ->
                ImageRequest.Builder(platformContext)
                    .data(url + reloadSuffix)
                    .toshiakiImageFallbackPolicy()
                    .crossfade(false)
                    .listener(
                        onStart = { sourceLoad = ToshiakiViewerSourceLoad.Loading },
                        onError = { _, result -> sourceLoad = ToshiakiViewerSourceLoad.Failed(result.throwable) },
                        onSuccess = { _, result -> sourceLoad = ToshiakiViewerSourceLoad.Loaded(result) }
                    )
                    .build()
            }
        }
        val thumbnailImage = rememberViewerImagePainter(
            request = thumbnailRequest,
            imageLoader = imageLoader
        )
        val thumbnailPainter = thumbnailImage.painter
        val thumbnailState = thumbnailImage.state
        val loadedSource = (sourceLoad as? ToshiakiViewerSourceLoad.Loaded)?.result
        val sourcePainterState = loadedSource?.let {
            coil3.compose.AsyncImagePainter.State.Success(ColorPainter(Color.Transparent), it)
        }
        val promptMetadata = rememberGenerationMetadata(mediaUrl, sourcePainterState, visible = !privacyEnabled)
        val sourceReady = loadedSource != null
        val sourceFailed = sourceLoad is ToshiakiViewerSourceLoad.Failed
        val sourceFailureDetail = formatMediaLoadFailure((sourceLoad as? ToshiakiViewerSourceLoad.Failed)?.throwable)
        val thumbnailFallbackReady = thumbnailState is coil3.compose.AsyncImagePainter.State.Success
        val loadPresentation = resolveCompatViewerLoadPresentation(
            hasSource = sourceRequest != null,
            sourceReady = sourceReady,
            sourceFailed = sourceFailed,
            hasThumbnailFallback = thumbnailUrl != null,
            thumbnailReady = thumbnailFallbackReady,
            thumbnailFailed = thumbnailState is coil3.compose.AsyncImagePainter.State.Error
        )
        val showingThumbnailFallback =
            loadPresentation == ToshiakiViewerLoadPresentation.THUMBNAIL_FALLBACK
        val isLoading = loadPresentation == ToshiakiViewerLoadPresentation.LOADING

        val zoomableState = key(mediaUrl) {
            rememberZoomableState(
                zoomSpec = ToshiakiViewerZoomSpec,
                hardwareShortcutsSpec = HardwareShortcutsSpec(shortcutDetector = ToshiakiViewerShortcutDetector)
            )
        }
        val imageState = rememberZoomableImageState(zoomableState)
        val latestZoomedChanged by rememberUpdatedState(onZoomedChanged)
        // Restarted when the page becomes current, so the screen learns this page's zoom at once. A page that is no
        // longer current goes back to the whole picture.
        LaunchedEffect(zoomableState, isCurrentPage) {
            if (!isCurrentPage) {
                zoomableState.resetZoom(animationSpec = snap())
                return@LaunchedEffect
            }
            snapshotFlow { toshiakiViewerIsZoomed(zoomableState.zoomFraction) }
                .collect { latestZoomedChanged(it) }
        }
        // The info dialog's resolution: the image's own size, which Telephoto knows even when it shows a smaller frame.
        val latestDimensionsKnown by rememberUpdatedState(onDimensionsKnown)
        LaunchedEffect(zoomableState, mediaUrl) {
            if (mediaUrl == null) return@LaunchedEffect
            snapshotFlow { toshiakiViewerContentSize(zoomableState) }
                .collect { size -> if (size != null) latestDimensionsKnown(size.width, size.height) }
        }
        LaunchedEffect(showingThumbnailFallback, thumbnailState, mediaUrl) {
            val size = thumbnailPainter.intrinsicSize
            if (showingThumbnailFallback && mediaUrl != null && size.width.isFinite() && size.height.isFinite() &&
                size.width > 0f && size.height > 0f
            ) {
                latestDimensionsKnown(size.width.toInt(), size.height.toInt())
            }
        }

        val latestDoubleTapZoom by rememberUpdatedState(onDoubleTapZoom)
        val doubleTap = remember(mediaUrl) {
            DoubleClickToZoomListener { state, centroid ->
                val zoomToggle = latestDoubleTapZoom
                if (zoomToggle == null) {
                    // Double-tap changes the reference app-compatible display mode; a zoom stays as it is.
                    displayMode = (displayMode + 1) % 3
                    return@DoubleClickToZoomListener
                }
                val base = toshiakiViewerBaseScale(state)
                val zoomIn = base != null && !toshiakiViewerIsZoomed(state.zoomFraction)
                zoomToggle(zoomIn)
                if (base != null && zoomIn) {
                    state.zoomTo(zoomFactor = base * TOSHIAKI_VIEWER_DOUBLE_TAP_ZOOM, centroid = centroid)
                } else {
                    state.resetZoom()
                }
            }
        }

        // The double-tap zoom's one-finger zoom: tap, then touch again and slide up (zoom in) or down (zoom out)
        // (1447426705). Telephoto's own one-finger zoom goes the other way (down zooms in) and cannot be turned off, so
        // this reads the Initial pass and takes the slide at half Telephoto's touch slop: consumed, it is never seen by
        // Telephoto (its slide and its double tap give up), the pager or the swipe to close. Keyed only on the zoom
        // state; the rest is read through rememberUpdatedState so a recomposition never restarts it mid-gesture.
        val quickScaleEnabled by rememberUpdatedState(onDoubleTapZoom != null && isCurrentPage)
        val latestQuickZoomIn by rememberUpdatedState(quickZoomIn)
        val gestureScope = rememberCoroutineScope()
        val quickScale = Modifier.pointerInput(zoomableState) {
            var lastUpTime = -1L
            var lastUpPosition = Offset.Zero
            awaitEachGesture {
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial
                )
                if (!quickScaleEnabled) {
                    lastUpTime = -1L
                    return@awaitEachGesture
                }
                val secondTap = lastUpTime >= 0 &&
                    down.uptimeMillis - lastUpTime <= viewConfiguration.doubleTapTimeoutMillis &&
                    (down.position - lastUpPosition).getDistance() <= viewConfiguration.touchSlop * 4
                lastUpTime = -1L
                val startZoom = toshiakiViewerUserZoom(zoomableState.zoomFraction)
                val baseScale = toshiakiViewerBaseScale(zoomableState)
                var moved = false
                var dragging = false
                var single = true
                while (true) {
                    val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    if (event.changes.size > 1) single = false
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    val dy = change.position.y - down.position.y
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    if (secondTap && single && !dragging && baseScale != null &&
                        kotlin.math.abs(dy) > viewConfiguration.touchSlop / 2f
                    ) {
                        dragging = true
                    }
                    if (dragging && baseScale != null) {
                        val target = baseScale * toshiakiViewerQuickScale(startZoom, dy, latestQuickZoomIn)
                        gestureScope.launch {
                            zoomableState.zoomTo(zoomFactor = target, centroid = down.position, animationSpec = snap())
                        }
                        change.consume()
                    }
                    if (!change.pressed) {
                        if (!secondTap && !moved && single) {
                            lastUpTime = change.uptimeMillis
                            lastUpPosition = change.position
                        }
                        break
                    }
                }
            }
        }

        // One accessibility node for the page, as the clickable one before: the image's description merged with the
        // zoom state. The inner node keeps the load state's tag.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isCurrentPage) Modifier.testTag("compat-viewer-image-page") else Modifier)
                .semantics(mergeDescendants = true) {}
                .toshiakiViewerZoomSemantics(isCurrentPage) { toshiakiViewerTelephotoTransform(zoomableState, viewportSize) }
                .then(quickScale)
        ) {
            val contentScale = when (displayMode) {
                1 -> ContentScale.FillWidth
                2 -> ContentScale.None
                else -> ContentScale.Fit
            }
            val imageDescription = post?.let { "No.${it.postNo}の画像" }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics { if (imageDescription != null) contentDescription = imageDescription }
                    .testTag(
                        when {
                            sourceReady -> "compat-viewer-source-ready"
                            showingThumbnailFallback -> "compat-viewer-thumbnail-fallback"
                            else -> "compat-viewer-source-loading"
                        }
                    )
            ) {
                // Do not paint the thumbnail while the source is merely loading
                // (AQUOS: a small bitmap first, then suddenly sharp). It is an
                // error fallback only.
                if (showingThumbnailFallback) {
                    Image(
                        painter = thumbnailPainter,
                        contentDescription = null,
                        contentScale = contentScale,
                        modifier = Modifier
                            .fillMaxSize()
                            .toshiakiPrivacyImageEffect(toshiakiPrivacyRenderAlpha(privacyEnabled, privacyAlpha))
                    )
                }
                if (sourceRequest != null) {
                    ZoomableAsyncImage(
                        model = sourceRequest,
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .toshiakiPrivacyImageEffect(toshiakiPrivacyRenderAlpha(privacyEnabled, privacyAlpha)),
                        state = imageState,
                        imageLoader = imageLoader,
                        alpha = if (showingThumbnailFallback) 0f else 1f,
                        contentScale = contentScale,
                        onClick = { onClick() },
                        onLongClick = { onLongClick() },
                        onDoubleClick = doubleTap
                    )
                }
            }
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (loadPresentation == ToshiakiViewerLoadPresentation.ERROR) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "画像を読み込めませんでした",
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                    sourceFailureDetail?.let { detail ->
                        Text(
                            text = detail,
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
        if (isCurrentPage && !privacyEnabled) {
            PromptInfoAction(promptMetadata, Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 72.dp))
        }
    }
}

/** The viewer source request's progress, from its listener (Telephoto runs the request). */
private sealed interface ToshiakiViewerSourceLoad {
    data object Loading : ToshiakiViewerSourceLoad
    data class Loaded(val result: coil3.request.SuccessResult) : ToshiakiViewerSourceLoad
    data class Failed(val throwable: Throwable?) : ToshiakiViewerSourceLoad
}

/** The toolbar's menu opened while the viewer has no picture (it is still loading). */
private val NO_VIEWER_PICTURE = ToshiakiPictureId("", null)

@Composable
private fun ViewerToolbarOverflowDialog(
    items: List<ClassicToolbarItem>,
    actions: Map<String, () -> Unit>,
    currentUrl: String?,
    onCopyUrl: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onShareUrl: (String) -> Unit,
    onShareImage: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalCompatibilityPalette.current
    // viewer_toolbar_overflow.xml is a fixed menu.  It contains actions even
    // when the same action is currently present in the bottom toolbar.
    val candidates = listOf(
        "copy_url", "browser", "share_url", "share", "privacy", "reload",
        "download", "search", "back", "gallery", "info", "screen"
    )
    val labels = mapOf(
        "copy_url" to "URLコピー",
        "browser" to "ブラウザーで開く",
        "share_url" to "URLを共有",
        "share" to "画像を共有",
        "privacy" to "プライバシー",
        "reload" to "再読み込み"
    )
    // Keep the viewer overflow above its 40dp bottom toolbar and the system
    // navigation inset; the old 60dp value was clipped/overlapped on Android
    // 11 devices (#33).
    val bottomInset = with(LocalDensity.current) { 96.dp.roundToPx() }
    FutachaAppLockAwareWindow { Popup(
        alignment = Alignment.BottomEnd,
        offset = IntOffset(0, -bottomInset),
        properties = PopupProperties(focusable = true),
        onDismissRequest = onDismiss
    ) {
        Surface(
            color = toshiakiPopupSurface(palette),
            contentColor = toshiakiPopupContent(palette),
            tonalElevation = 0.dp,
            shadowElevation = 8.dp
        ) {
            LazyColumn(
                modifier = Modifier.width(200.dp).heightIn(max = 560.dp)
            ) {
                items(candidates) { key ->
                    val enabled = when (key) {
                        "copy_url", "browser", "share_url", "share" -> currentUrl != null
                        "reload" -> currentUrl != null && actions["reload"] != null
                        else -> actions[key] != null
                    }
                    TextButton(
                        enabled = enabled,
                        onClick = {
                            onDismiss()
                            when (key) {
                                "copy_url" -> currentUrl?.let(onCopyUrl)
                                "browser" -> currentUrl?.let(onOpenUrl)
                                "share_url" -> currentUrl?.let(onShareUrl)
                                "share" -> onShareImage()
                                else -> actions[key]?.invoke()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        ToshiakiToolbarArtworkIcon(
                            artwork = secondaryToolbarIcon(ClassicToolbarSurface.VIEWER, key),
                            contentDescription = null,
                            tint = LocalContentColor.current
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            labels[key] ?: toshiakiToolbarLabel(ClassicToolbarSurface.VIEWER, key),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    } }
}

@Composable
internal fun RowScope.ViewerButton(
    icon: ToshiakiToolbarArtwork,
    label: String,
    testTag: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
        IconButton(onClick = onClick, enabled = enabled) {
            ToshiakiToolbarArtworkIcon(
                artwork = icon,
                contentDescription = label,
                tint = Color.White.copy(alpha = if (enabled) 1f else 0.38f),
                modifier = Modifier.size(24.dp).testTag(testTag)
            )
        }
    }
}

internal val TOSHIAKI_VIDEO_ZOOM_STEPS = listOf(1f, 2f, 3f)

/** The zoom button's next step: 1x → 2x → 3x → back to the whole video, about the centre. */
internal fun toshiakiNextVideoZoom(
    zoom: com.valoser.futacha.shared.ui.board.AttachmentZoom,
    box: androidx.compose.ui.unit.IntSize
): com.valoser.futacha.shared.ui.board.AttachmentZoom {
    val next = TOSHIAKI_VIDEO_ZOOM_STEPS.firstOrNull { it > zoom.scale + 0.01f }
        ?: return com.valoser.futacha.shared.ui.board.AttachmentZoom()
    return zoom.transformed(Offset(box.width / 2f, box.height / 2f), Offset.Zero, next / zoom.scale, box)
}

internal fun toshiakiVideoZoomLabel(zoom: com.valoser.futacha.shared.ui.board.AttachmentZoom): String =
    "${zoom.scale.toInt()}倍"
