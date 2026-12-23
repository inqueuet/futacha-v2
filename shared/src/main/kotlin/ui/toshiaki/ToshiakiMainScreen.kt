@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.lazy.uniqueKeyedItems
import com.valoser.futacha.shared.ui.EndsAfter
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.image.rememberGenerationMetadata
import com.valoser.futacha.shared.ui.image.PromptAiBadge
import com.valoser.futacha.shared.ui.image.InlinePrompt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material.icons.filled.ScreenLockRotation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.ImageLoader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import com.valoser.futacha.shared.ui.image.refreshImageOnce
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.valoser.futacha.shared.R
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicBoardDefaultText
import com.valoser.futacha.shared.classic.classicBoardDefaultNamePreferenceKey
import com.valoser.futacha.shared.classic.classicBoardDefaultSubjectPreferenceKey
import com.valoser.futacha.shared.classic.learnCompatBoardDefaultText
import com.valoser.futacha.shared.classic.shouldHideCompatDefaultName
import com.valoser.futacha.shared.classic.shouldHideCompatDefaultSubject
import com.valoser.futacha.shared.classic.ClassicCatalogLayout
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicCatalogSnapshot
import com.valoser.futacha.shared.classic.ClassicCatalogItemState
import com.valoser.futacha.shared.classic.ClassicCatalogDroppedClass
import com.valoser.futacha.shared.classic.ClassicDroppedCatalogItem
import com.valoser.futacha.shared.classic.appendCompatDroppedCatalogItems
import com.valoser.futacha.shared.classic.calculateCompatCatalogProjection
import com.valoser.futacha.shared.classic.ToshiakiCatalogProjectionRequest
import com.valoser.futacha.shared.classic.diffCompatCatalogGenerations
import com.valoser.futacha.shared.classic.truncateCompatCatalogSourceTitle
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.site.CanonicalThreadUrl
import com.valoser.futacha.shared.classic.ClosedTabBatch
import com.valoser.futacha.shared.classic.toVisitedHistoryEntry
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicExtractionKind
import com.valoser.futacha.shared.classic.ClassicNgExtractionAction
import com.valoser.futacha.shared.classic.classicNgExtractionAction
import com.valoser.futacha.shared.classic.ClassicHeaderExtractionKind
import com.valoser.futacha.shared.classic.ClassicHeaderTapTarget
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.MAX_COMPAT_NG_MEMO_CHARS
import com.valoser.futacha.shared.classic.appliesToThreadImage
import com.valoser.futacha.shared.classic.classicThreadImageNgScopeKey
import com.valoser.futacha.shared.classic.classicCatalogMatchedWords
import com.valoser.futacha.shared.classic.classicCatalogManagementDisplayValue
import com.valoser.futacha.shared.classic.classicCatalogManagementKinds
import com.valoser.futacha.shared.classic.classicCatalogManagementRules
import com.valoser.futacha.shared.classic.classicCatalogRefuseDisplayText
import com.valoser.futacha.shared.classic.classicCatalogRulesForBoard
import com.valoser.futacha.shared.classic.hasCompatCatalogManagementDuplicate
import com.valoser.futacha.shared.classic.cleanCompatThreadReferenceWord
import com.valoser.futacha.shared.classic.classicThreadReferenceDisplayValue
import com.valoser.futacha.shared.classic.classicThreadReferenceKinds
import com.valoser.futacha.shared.classic.classicThreadReferenceRules
import com.valoser.futacha.shared.classic.classicReferenceThreadNgCandidates
import com.valoser.futacha.shared.classic.hasCompatThreadReferenceDuplicate
import com.valoser.futacha.shared.classic.isCompatThreadRefuseForbidden
import com.valoser.futacha.shared.classic.buildCompatCatalogRuleIndex
import com.valoser.futacha.shared.classic.buildCompatCatalogReplyDeltas
import com.valoser.futacha.shared.classic.classicCatalogReplyDeltaKey
import com.valoser.futacha.shared.classic.ClassicCatalogReplyIndicator
import com.valoser.futacha.shared.classic.ClassicCatalogReplyIndicatorKind
import com.valoser.futacha.shared.classic.resolveCompatCatalogReplyIndicator
import com.valoser.futacha.shared.classic.mergeCompatCatalogTab
import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.classicImagePhashCachePreferenceKey
import com.valoser.futacha.shared.classic.isValidCompatImagePhash
import com.valoser.futacha.shared.classic.ClassicImageNgSource
import com.valoser.futacha.shared.classic.classicImageNgBoardLabel
import com.valoser.futacha.shared.classic.classicImageNgDisplayTitle
import com.valoser.futacha.shared.classic.classicImageNgFirstUrl
import com.valoser.futacha.shared.classic.classicImageNgKinds
import com.valoser.futacha.shared.classic.classicImageNgManagementRules
import com.valoser.futacha.shared.classic.classicImageNgMatchesSearch
import com.valoser.futacha.shared.classic.ClassicOtherMenuItem
import com.valoser.futacha.shared.classic.ClassicOtherMenuRoute
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.classicInlineLinks
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicPostActionCandidate
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadOrigin
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicSelectorActionEffect
import com.valoser.futacha.shared.classic.ClassicToolbarSurface
import com.valoser.futacha.shared.classic.ClassicToolbarItem
import com.valoser.futacha.shared.classic.ClassicViewerCaller
import com.valoser.futacha.shared.classic.ClassicEvent
import com.valoser.futacha.shared.classic.ClassicEffect
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.resolveCompatCloseToastDurationMillis
import com.valoser.futacha.shared.classic.shouldShowCompatCloseToast
import com.valoser.futacha.shared.classic.ClassicAutoScrollAction
import com.valoser.futacha.shared.classic.CLASSIC_AUTO_SCROLL_TOUCH_PAUSE_MILLIS
import com.valoser.futacha.shared.classic.CLASSIC_AUTO_SCROLL_RELOAD_WAIT_MILLIS
import com.valoser.futacha.shared.classic.resolveCompatAutoScrollAction
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.classic.distinctCompatBoards
import com.valoser.futacha.shared.classic.distinctCompatTabs
import com.valoser.futacha.shared.classic.distinctCompatHistory
import com.valoser.futacha.shared.classic.prependCompatTab
import com.valoser.futacha.shared.classic.ClassicWorkspaceRecord
import com.valoser.futacha.shared.classic.ClassicDrawerPage
import com.valoser.futacha.shared.mode.ModeVolumeKey
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.mode.LocalExperienceProfileUiController
import com.valoser.futacha.shared.classic.SelectorPresentation
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.classic.reconcileCompatToolbar
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.classic.classicNgRuleId
import com.valoser.futacha.shared.classic.reduceCompatibilityWorkspace
import com.valoser.futacha.shared.classic.refreshCompatTabsInBackground
import com.valoser.futacha.shared.classic.classicQuoteQueryForLine
import com.valoser.futacha.shared.classic.resolveCompatQuotePosts
import com.valoser.futacha.shared.classic.resolveCompatSelectorLongTapEffect
import com.valoser.futacha.shared.classic.resolveCompatSelectorMenuEffect
import com.valoser.futacha.shared.classic.classicSelectorContextChoices
import com.valoser.futacha.shared.classic.resolveCompatScrollPosition
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.text.normalizeCompatSearchText
import com.valoser.futacha.shared.parser.extractFirstUsableTitleLine
import com.valoser.futacha.shared.classic.toCompatHistoryEntry
import com.valoser.futacha.shared.classic.toModernThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.ui.buildImportedHistoryRepository
import com.valoser.futacha.shared.ui.clearHistory
import com.valoser.futacha.shared.ui.dismissHistoryEntry
import com.valoser.futacha.shared.classic.classicPostActionCandidates
import com.valoser.futacha.shared.classic.classicReferencePostContextLabels
import com.valoser.futacha.shared.classic.classicQuickQuoteText
import com.valoser.futacha.shared.classic.classicMissingQuoteNotice
import com.valoser.futacha.shared.classic.hasCompatTabToolbarUpdate
import com.valoser.futacha.shared.classic.resolveCompatThreadBottomScrollIndex
import com.valoser.futacha.shared.classic.classicQuoteSelection
import com.valoser.futacha.shared.classic.classicGoogleSearchTerms
import com.valoser.futacha.shared.classic.extractCompatPosts
import com.valoser.futacha.shared.classic.extractCompatHeaderPosts
import com.valoser.futacha.shared.classic.buildCompatThreadNgRuleIndex
import com.valoser.futacha.shared.classic.classicHeaderExtractionKinds
import com.valoser.futacha.shared.classic.classicHeaderTapTarget
import com.valoser.futacha.shared.classic.classicHeaderText
import com.valoser.futacha.shared.classic.classicPosterIdentity
import com.valoser.futacha.shared.classic.classicPosterIdentityProgressByPost
import com.valoser.futacha.shared.classic.ClassicPosterIdentityProgress
import com.valoser.futacha.shared.classic.parseCompatPosterIdentity
import com.valoser.futacha.shared.classic.matchesCompatThreadNg
import com.valoser.futacha.shared.classic.CLASSIC_FOREGROUND_TICK_MILLIS
import com.valoser.futacha.shared.classic.CLASSIC_BACKGROUND_EXISTENCE_TIME_PREFERENCE
import com.valoser.futacha.shared.classic.CLASSIC_BACKGROUND_UPDATE_TIME_PREFERENCE
import com.valoser.futacha.shared.classic.CLASSIC_THREAD_EXISTENCE_STALE_MILLIS
import com.valoser.futacha.shared.classic.classicReplyCount
import com.valoser.futacha.shared.classic.classicForegroundLastCheckStoredValue
import com.valoser.futacha.shared.classic.parseCompatForegroundNetworkPolicy
import com.valoser.futacha.shared.classic.parseCompatForegroundLastCheckEpochMillis
import com.valoser.futacha.shared.classic.parseCompatWatchWords
import com.valoser.futacha.shared.classic.ClassicWatcherRepository
import com.valoser.futacha.shared.classic.classicWatchAllowed
import com.valoser.futacha.shared.classic.classicWatchWordsForBoard
import com.valoser.futacha.shared.classic.collectCompatWatchMatches
import com.valoser.futacha.shared.classic.planCompatForegroundChecks
import com.valoser.futacha.shared.classic.toCompatThreadSnapshot
import com.valoser.futacha.shared.classic.shouldPreferLocalCompatSnapshot
import com.valoser.futacha.shared.classic.applyCompatOwnDeletion
import com.valoser.futacha.shared.classic.ClassicNewReplyNotice
import com.valoser.futacha.shared.classic.classicThreadFooterLabel
import com.valoser.futacha.shared.classic.parseCompatThreadStatusFlags
import com.valoser.futacha.shared.classic.ClassicManualRefreshNotice
import com.valoser.futacha.shared.classic.resolveCompatThreadUpdateNotices
import com.valoser.futacha.shared.classic.message
import com.valoser.futacha.shared.classic.classicCatalogCachedAtForSession
import com.valoser.futacha.shared.classic.classicCatalogOtherMenu
import com.valoser.futacha.shared.classic.classicThreadOtherMenu
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.normalizeCatalogSearchText
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SavePhase
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.service.toThreadPage
import com.valoser.futacha.shared.network.BoardUrlResolver
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.network.extractArchiveSearchScope
import com.valoser.futacha.shared.network.buildInqueuetArchiveThreadUrlFromUrl
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.audio.TextSpeaker
import com.valoser.futacha.shared.audio.createTextSpeaker
import com.valoser.futacha.shared.audio.JAPANESE_TTS_UNAVAILABLE_MESSAGE
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandRisk
import com.valoser.futacha.shared.ai.boardSelector
import com.valoser.futacha.shared.ai.boardUrlParameter
import com.valoser.futacha.shared.ai.catalogModeParameter
import com.valoser.futacha.shared.ai.threadIdParameter
import com.valoser.futacha.shared.ai.threadUrlParameter
import com.valoser.futacha.shared.ai.wordParameter
import com.valoser.futacha.shared.service.RawHtmlSaveOptions
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.repository.buildCompatManualImageFolderName
import com.valoser.futacha.shared.service.ThreadSaveLimits
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.service.runProtectedThreadSave
import com.valoser.futacha.shared.service.ImageZipSaveService
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.media.FutabaMediaKind
import com.valoser.futacha.shared.media.classifyFutabaMedia
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.network.http.FutachaHttp
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.ui.util.ThreadDrawerBackGestureHandler
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.image.VideoThumbnailRequestPriority
import com.valoser.futacha.shared.ui.image.videoThumbnailRequestPriority
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.board.buildManualThreadSaveStorageOptions
import com.valoser.futacha.shared.ui.board.catalog.buildCatalogItemLazyKeys
import com.valoser.futacha.shared.ui.util.platformSystemGestureExclusion
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import com.valoser.futacha.shared.util.isLegacyCompatImeBackBehavior
import com.valoser.futacha.shared.util.shouldResolveCatalogItemTitleFromHead
import com.valoser.futacha.shared.util.hasEpochIntervalElapsed
import com.valoser.futacha.shared.network.url.encodeURLParameter
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import com.valoser.futacha.shared.util.movedByKey
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState


@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ToshiakiMainScreen(
    boards: List<ClassicBoard>,
    isDrawerOpen: Boolean = false,
    onOpenDrawer: () -> Unit,
    onCloseDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenSavedThreads: () -> Unit,
    onUpdateBoards: () -> Unit,
    onBoardSelected: (ClassicBoard) -> Unit,
    /** Stores the boards in this order; the second argument runs only once all of them are stored (a failure is told by the caller). */
    onBoardsUpsert: (List<ClassicBoard>, () -> Unit) -> Unit,
    onBoardsDelete: (List<ClassicBoard>, () -> Unit) -> Unit,
    onBoardsReordered: (List<ClassicBoard>) -> Unit,
    /** Boards pinned in the shared AppState; shown as a small pin beside the name. Empty without a state store. */
    pinnedBoardKeys: Set<String> = emptySet(),
    /** Null where the pin cannot be saved (no state store): the long-press menu then has no pin entry. */
    onBoardPinToggle: ((ClassicBoard) -> Unit)? = null,
    boardsFromBottom: Boolean = false,
    /** Non-null only where まとめカタログ is available; adds a menu entry after the reference list. */
    onOpenMix: (() -> Unit)? = null
) {
    var overflowOpen by remember { mutableStateOf(false) }
    var reorderMode by remember { mutableStateOf(false) }
    var deleteMode by remember { mutableStateOf(false) }
    // 1447424087：削除モードで行を押して選び、まとめて削除する。
    var selectedForDelete by remember { mutableStateOf(emptySet<String>()) }
    var deletingSelected by remember { mutableStateOf(false) }
    LaunchedEffect(deleteMode) { if (!deleteMode) selectedForDelete = emptySet() }
    var addDialog by remember { mutableStateOf(false) }
    var openThreadUrl by remember { mutableStateOf(false) }
    if (openThreadUrl) com.valoser.futacha.shared.ui.OpenThreadUrlDialog(onDismiss = { openThreadUrl = false })
    var editingBoard by remember { mutableStateOf<ClassicBoard?>(null) }
    var deletingBoard by remember { mutableStateOf<ClassicBoard?>(null) }
    var contextBoard by remember { mutableStateOf<ClassicBoard?>(null) }
    val boardOperationNoticeState = remember { com.valoser.futacha.shared.ui.TimedShowState<String>() }
    var boardOperationNotice by boardOperationNoticeState
    val uniqueBoards = remember(boards) { distinctCompatBoards(boards) }
    var localBoards by remember(uniqueBoards) { mutableStateOf(uniqueBoards) }
    // Phase 14 stage 4 (11-4): the drag (lift, follow, auto-scroll at the edges) is Reorderable's; the order is
    // saved once, when the finger is lifted, as before.
    var dragStartBoards by remember { mutableStateOf<List<ClassicBoard>>(emptyList()) }
    val latestLocalBoards by rememberUpdatedState(localBoards)
    val latestBoardsReordered by rememberUpdatedState(onBoardsReordered)
    val boardListState = rememberLazyListState()
    val boardReorderState = rememberReorderableLazyListState(boardListState) { from, to ->
        // Updated at once (not through rememberUpdatedState), so moves in one frame build on each other.
        localBoards = localBoards.movedByKey(from.key, to.key) { it.key }
    }
    fun dragStart() {
        dragStartBoards = latestLocalBoards
    }
    fun dragEnd() {
        val finalOrder = localBoards
        if (dragStartBoards.isNotEmpty() && finalOrder != dragStartBoards) {
            latestBoardsReordered(finalOrder)
        }
        dragStartBoards = emptyList()
    }
    // TalkBack (owner 2026-12-09): the handle's 上へ/下へ, one row at a time, saved as a finished drag is.
    fun moveBoardBy(board: ClassicBoard, delta: Int): Boolean {
        val order = latestLocalBoards
        val from = order.indexOfFirst { it.key == board.key }
        val to = from + delta
        if (from < 0 || to !in order.indices) return false
        val moved = order.toMutableList().apply { add(to, removeAt(from)) }
        localBoards = moved
        latestBoardsReordered(moved)
        return true
    }

    BackHandler(
        enabled = reorderMode || deleteMode
    ) { reorderMode = false; deleteMode = false }
    with(boardOperationNoticeState) { EndsAfter { 2_000 } }

    Scaffold(
            // TopAppBar owns the status-bar inset. Let the scaffold itself use
            // the full window; its default system-bar union includes the
            // mandatory gesture area on API 37 and leaves a 94px black band
            // below the content instead of the reference 63px navigation bar.
            contentWindowInsets = WindowInsets(),
            containerColor = ToshiakiFutabaBackground,
            bottomBar = {
                if (deleteMode) {
                    androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(onClick = {
                            selectedForDelete = if (selectedForDelete.size == localBoards.size) emptySet() else localBoards.map { it.key }.toSet()
                        }) { Text(if (selectedForDelete.size == localBoards.size && localBoards.isNotEmpty()) "すべて解除" else "すべて選択") }
                        androidx.compose.material3.Button(
                            enabled = selectedForDelete.isNotEmpty(),
                            onClick = { deletingSelected = true },
                            modifier = Modifier.testTag("compat-board-delete-selected")
                        ) { Text("選んだ${selectedForDelete.size}件を削除") }
                    }
                }
            },
            snackbarHost = {
                boardOperationNotice?.let { message ->
                    Snackbar(
                        modifier = Modifier
                            .padding(16.dp)
                            // TalkBack (owner 2026-12-09): read when it appears.
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("compat-board-operation-toast")
                    ) { Text(message) }
                }
            },
            topBar = {
                TopAppBar(
                    expandedHeight = 56.dp,
                    title = { Text("ふたば", modifier = Modifier.padding(start = 16.dp)) },
                    navigationIcon = {
                        IconButton(onClick = if (isDrawerOpen) onCloseDrawer else onOpenDrawer) {
                            Icon(
                                if (isDrawerOpen) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.Menu,
                                contentDescription = if (isDrawerOpen) "戻る" else "ドロワー"
                            )
                        }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { overflowOpen = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "その他")
                            }
                            if (overflowOpen) {
                                ToshiakiMainOverflowPopup(
                                    onOpenMix = onOpenMix?.let { open -> { overflowOpen = false; open() } },
                                    onDismiss = { overflowOpen = false },
                                    onItem = { label ->
                                        overflowOpen = false
                                        when (label) {
                                            "板一覧" -> onUpdateBoards()
                                            "新規追加" -> addDialog = true
                                            "URLから開く" -> openThreadUrl = true
                                            "並び替え" -> { reorderMode = !reorderMode; deleteMode = false }
                                            "削除" -> { deleteMode = !deleteMode; reorderMode = false }
                                            "設定" -> onOpenSettings()
                                            "ヘルプ" -> onOpenHelp()
                                            "保存済みスレッド" -> onOpenSavedThreads()
                                        }
                                    }
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = ToshiakiTeal,
                        titleContentColor = Color.White,
                        navigationIconContentColor = Color.White,
                        actionIconContentColor = Color.White
                    )
                )
            }
    ) { padding ->
            LazyColumn(
                state = boardListState,
                verticalArrangement = if (boardsFromBottom) Arrangement.Bottom else Arrangement.Top,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .navigationBarsPadding()
                    .testTag("compat-board-list")
            ) {
                uniqueKeyedItems(localBoards, key = { it.key }) { _, rowKey, board ->
                    ReorderableItem(boardReorderState, key = rowKey, enabled = reorderMode) { isDragging ->
                    Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(60.dp)
                            .graphicsLayer {
                                if (isDragging) {
                                    shadowElevation = 12.dp.toPx()
                                    alpha = 0.6f
                                }
                            }
                            .background(if (isDragging) Color(0x33808080) else Color.Transparent)
                            // In the reorder mode a long press anywhere on the row picks it up, as
                            // well as the handle (808SH: long-pressing the name did nothing).
                            .then(if (reorderMode) Modifier.longPressDraggableHandle(
                                onDragStarted = { dragStart() },
                                onDragStopped = { dragEnd() }
                            ) else Modifier)
                            // Off in the reorder mode: its long press would take the gesture first.
                            .then(if (reorderMode) Modifier else Modifier.combinedClickable(
                                onClick = { if (deleteMode) selectedForDelete = toshiakiToggleSelection(selectedForDelete, board.key) else onBoardSelected(board) },
                                onLongClick = { if (!deleteMode) contextBoard = board }
                            ))
                            .semantics(mergeDescendants = true) { role = Role.Button },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.size(60.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (!com.valoser.futacha.shared.ui.aimoge.aimogeBoardIcon(board.canonicalUrl, 48.dp)) {
                                Image(
                                    painter = toshiakiVectorPainter(R.drawable.board_listview_ico_default),
                                    contentDescription = "アイコン",
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            if (board.key in pinnedBoardKeys) {
                                ToshiakiPinnedBoardName(board.name)
                            } else {
                                Text(board.name, fontSize = 18.sp, maxLines = 1)
                            }
                            Text(board.canonicalUrl, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Clip)
                        }
                        if (reorderMode) {
                            Box(
                                modifier = Modifier
                                    .size(60.dp)
                                    // The handle moves the row at once, without a long press.
                                    .draggableHandle(
                                        onDragStarted = { dragStart() },
                                        onDragStopped = { dragEnd() }
                                    )
                                    .semantics {
                                        customActions = listOf(
                                            CustomAccessibilityAction("上へ") { moveBoardBy(board, -1) },
                                            CustomAccessibilityAction("下へ") { moveBoardBy(board, 1) }
                                        )
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    painter = toshiakiVectorPainter(R.drawable.cmn_listview_handle),
                                    contentDescription = "ハンドル",
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                        if (deleteMode) {
                            androidx.compose.material3.Checkbox(
                                checked = board.key in selectedForDelete,
                                onCheckedChange = { selectedForDelete = toshiakiToggleSelection(selectedForDelete, board.key) },
                                modifier = Modifier.testTag("compat-board-delete-select-${board.name}")
                            )
                            IconButton(onClick = { deletingBoard = board }) {
                                Image(
                                    painter = toshiakiVectorPainter(R.drawable.cmn_listview_delete),
                                    contentDescription = "${board.name}を削除",
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = ToshiakiDivider)
                    }
                    }
                }
                if (localBoards.isEmpty()) {
                    item { Text("板が登録されていません。右上のメニューから板を追加してください。", modifier = Modifier.padding(16.dp)) }
                }
            }
    }

    if (addDialog) {
        ToshiakiBoardEditDialog(
            title = "新しい板の追加",
            initialName = "",
            initialUrl = "",
            urlEditable = true,
            existingBoards = localBoards,
            onDismiss = { addDialog = false },
            onConfirmBoards = { selected ->
                onBoardsUpsert(selected.mapIndexed { index, board ->
                    ClassicBoard(compatBoardKey(board.url), board.name, board.url, board.url, localBoards.size + index)
                }) { boardOperationNotice = "${selected.size}件の板を追加しました\n" }
                addDialog = false
            },
            onConfirm = { name, canonical, original ->
                onBoardsUpsert(listOf(
                    ClassicBoard(
                        key = compatBoardKey(canonical),
                        name = name,
                        canonicalUrl = canonical,
                        originalUrl = original,
                        sortOrder = localBoards.size
                    )
                )) { boardOperationNotice = "${name}を追加しました\n" }
                addDialog = false
            }
        )
    }
    editingBoard?.let { board ->
        ToshiakiBoardEditDialog(
            title = "名前の変更",
            initialName = board.name,
            initialUrl = board.originalUrl,
            urlEditable = false,
            existingBoards = localBoards,
            onDismiss = { editingBoard = null },
            onConfirm = { name, _, _ ->
                onBoardsUpsert(listOf(board.copy(name = name))) {}
                editingBoard = null
            }
        )
    }
    contextBoard?.let { board ->
        ToshiakiLegacyChoiceDialog(
            onDismiss = { contextBoard = null },
            // Only an official board can be pinned (the pin is kept by its shared key); the tutorial board offered it and
            // nothing happened (audit L36).
            choices = toshiakiBoardContextChoices(
                board.key in pinnedBoardKeys,
                onBoardPinToggle != null && com.valoser.futacha.shared.site.siteCanonicalBoardUrlOf(board.originalUrl) != null
            ),
            onChoice = { choice ->
                contextBoard = null
                when (choice) {
                    "名前を変更" -> editingBoard = board
                    TOSHIAKI_BOARD_PIN_CHOICE, TOSHIAKI_BOARD_UNPIN_CHOICE -> onBoardPinToggle?.invoke(board)
                    else -> deletingBoard = board
                }
            }
        )
    }
    if (deletingSelected) {
        val targets = localBoards.filter { it.key in selectedForDelete }
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { deletingSelected = false },
            title = { Text("板の削除") },
            text = { Text("${targets.size}件の板を削除します。本当によろしいですか？\n" + targets.joinToString("、") { it.name }) },
            confirmButton = {
                TextButton(onClick = {
                    onBoardsDelete(targets) { boardOperationNotice = "${targets.size}件の板を削除しました\n" }
                    selectedForDelete = emptySet()
                    deletingSelected = false
                }, modifier = Modifier.testTag("compat-board-delete-selected-confirm")) { Text("削除する", color = Color.Red) }
            },
            dismissButton = { TextButton(onClick = { deletingSelected = false }) { Text("キャンセル") } }
        ) }
    }
    deletingBoard?.let { board ->
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { deletingBoard = null },
            title = { Text("板の削除") },
            text = { Text("本当によろしいですか？") },
            confirmButton = {
                TextButton(onClick = {
                    onBoardsDelete(listOf(board)) { boardOperationNotice = "${board.name}を削除しました\n" }
                    deletingBoard = null
                }) {
                    Text("削除する", color = Color.Red)
                }
            },
            dismissButton = { TextButton(onClick = { deletingBoard = null }) { Text("キャンセル") } }
        ) }
    }
}

@Composable
private fun ToshiakiMainOverflowPopup(
    onOpenMix: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onItem: (String) -> Unit
) {
    val palette = LocalCompatibilityPalette.current
    // The legacy PopupWindow starts 10 px below the status-bar edge. At the
    // emulator density this is the equivalent of a zero-dp Compose popup
    // offset; the previous negative offset made the menu touch the status bar.
    val topInset = with(LocalDensity.current) { 0.dp.roundToPx() }
    FutachaAppLockAwareWindow { Popup(
        alignment = Alignment.TopEnd,
        offset = IntOffset(0, topInset),
        properties = PopupProperties(focusable = true),
        onDismissRequest = onDismiss
    ) {
        Surface(
            modifier = Modifier.width(196.dp),
            shape = RoundedCornerShape(2.dp),
            color = toshiakiPopupSurface(palette),
            contentColor = toshiakiPopupContent(palette),
            tonalElevation = 0.dp,
            shadowElevation = 8.dp
        ) {
            // On a low window (landscape, a split screen) the last entries are reached by scrolling.
            Column(Modifier.verticalScroll(rememberScrollState())) {
            com.valoser.futacha.shared.ui.media.DeviceImageEditorMenuItem(onDismiss)
            com.valoser.futacha.shared.ui.media.DeviceVideoEditorMenuItem(onDismiss)
            // board_menu.xml in reference app labels the update action simply
            // "板一覧"; the action itself still refreshes the board list.
            toshiakiMainOverflowLabels().forEach { label ->
                TextButton(
                    onClick = { onItem(label) },
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Text(
                        label,
                        modifier = Modifier.fillMaxWidth(),
                        color = toshiakiPopupContent(palette)
                    )
                }
            }
            onOpenMix?.let { open ->
                TextButton(onClick = open, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Text("まとめカタログ", modifier = Modifier.fillMaxWidth(), color = toshiakiPopupContent(palette))
                }
            }
            }
        }
    } }
}

@Composable
private fun ToshiakiModeDialog(
    activeProfile: ExperienceProfile,
    onDismiss: () -> Unit,
    onSwitch: (ExperienceProfile) -> Unit
) {
    var selected by remember { mutableStateOf(activeProfile) }
    FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("モードの切り替え") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ExperienceProfile.selectableEntries.forEach { profile ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { selected = profile }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(if (selected == profile) "●" else "○", modifier = Modifier.width(32.dp))
                        Column {
                            Text(profile.displayName)
                            if (profile == ExperienceProfile.TOSHIAKI_COMPAT) {
                                Text("非公式の旧型タブ互換表示です。", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (selected == activeProfile) onDismiss() else onSwitch(selected) }) {
                Text("切り替える")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    ) }
}

/** The top-right menu of the board list (あいもげ boards are added through 「新規追加」's URL). */
internal fun toshiakiMainOverflowLabels(): List<String> =
    listOf("板一覧", "新規追加", "URLから開く", "並び替え", "削除", "保存済みスレッド", "設定", "ヘルプ")


internal fun toshiakiToggleSelection(selected: Set<String>, key: String): Set<String> =
    if (key in selected) selected - key else selected + key
