@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.launchAlwaysCleaning
import com.valoser.futacha.shared.ui.EndsAfter
import kotlinx.datetime.format
import com.valoser.futacha.shared.util.DateText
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
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import com.valoser.futacha.shared.ui.image.refreshImageOnce
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.res.painterResource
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
import com.valoser.futacha.shared.util.takeCharacters

internal fun formatCompatDroppedLastSeen(epochMillis: Long): String {
    val local = Instant.fromEpochMilliseconds(epochMillis)
        .toLocalDateTime(TimeZone.currentSystemDefault())
    return local.format(DateText.SLASH_DATE_MINUTE)
}

/** カタログの表示順の並びの最後に出す項目：隔離されたスレの一覧を開く（表示順は変えない）。 */
internal const val TOSHIAKI_ISOLATED_LIST_LABEL = "隔離"

/** 「スレ落ち・隔離判定を行う」の保存の名前。 */
internal val TOSHIAKI_DROPPED_TRACKING_STORAGE_KEY: String =
    com.valoser.futacha.shared.classic.classicPreferenceStorageKey("catalog", "catalogFindThreadDeleted")

@Composable
fun ToshiakiDroppedCatalogScreen(
    boardName: String,
    entries: List<ClassicDroppedCatalogItem>,
    onBack: () -> Unit,
    onOpenThread: (CatalogItem) -> Unit,
    @com.valoser.futacha.shared.util.OutlivesTheScreen onDeleteDieEntries: suspend () -> Unit,
    /** 参考アプリ 18-20 「新しいタブに追加」; null leaves it out. */
    onAddTab: ((item: CatalogItem, onAdded: () -> Unit) -> Unit)? = null,
    isTabOpen: (CatalogItem) -> Boolean = { false },
    /** reference app 18-20 「del」 (reason 110); null leaves it out. Asked for first, like the catalog's del. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen onSendDel: (suspend (CatalogItem) -> Unit)? = null,
    /** 表示順の「隔離」から開いた時：隔離されたスレだけを並べる。 */
    isolatedOnly: Boolean = false,
    /** 「スレ落ち・隔離判定を行う」がOFFの間は何も記録されない。その事と、ONにするボタンを出す。null なら出さない（ONの時）。 */
    onEnableTracking: (() -> Unit)? = null
) {
    @Suppress("NAME_SHADOWING")
    val entries = remember(entries, isolatedOnly) {
        if (isolatedOnly) entries.filter { it.classification == ClassicCatalogDroppedClass.ISOLATED } else entries
    }
    val listName = if (isolatedOnly) TOSHIAKI_ISOLATED_LIST_LABEL else "消えたスレ"
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val palette = LocalCompatibilityPalette.current
    val messageState = remember { com.valoser.futacha.shared.ui.TimedShowState<String>() }
    val messages = com.valoser.futacha.shared.ui.rememberScreenMessage(messageState) { messageState }
    var message by messageState
    var pendingDel by remember { mutableStateOf<CatalogItem?>(null) }
    var sendingDel by remember { mutableStateOf(false) }
    pendingDel?.let { item ->
        val send = onSendDel
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { if (!sendingDel) pendingDel = null },
            title = { Text("削除依頼 ${item.title.orEmpty()}") },
            confirmButton = {
                TextButton(
                    enabled = !sendingDel && send != null,
                    modifier = Modifier.testTag("compat-dropped-del-confirm"),
                    onClick = {
                        if (send == null) return@TextButton
                        sendingDel = true
                        // Closes however it ended: the words of a failure are told by the screen, behind this window.
                        lastingWork.asScope.launchAlwaysCleaning(cleanUp = { sendingDel = false; pendingDel = null }) {
                            try {
                                onSendDel(item)
                                messages.tell("送信しました")
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Throwable) {
                                Logger.e("CompatibilityCatalog", "Failed to send del for a dropped thread", failure)
                                messages.tell(failure.toCompatUserMessage("delを送信できませんでした"))
                            }
                        }
                    }
                ) { Text(if (sendingDel) "送信中" else "送信する") }
            },
            dismissButton = { TextButton(enabled = !sendingDel, onClick = { pendingDel = null }) { Text("キャンセル") } }
        ) }
    }
    with(messageState) { EndsAfter { 2_000 } }
    Scaffold(
        containerColor = palette.background,
        topBar = {
            TopAppBar(
                expandedHeight = 56.dp,
                title = {
                    Text(
                        if (boardName.isBlank()) listName else "$boardName / $listName",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = palette.chrome,
                    titleContentColor = palette.chromeContent,
                    navigationIconContentColor = palette.chromeContent
                )
            )
        },
        snackbarHost = {
            // TalkBack (owner 2026-12-09): read when it appears.
            message?.let { text -> Snackbar(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { Text(text) } }
        }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).testTag("compat-dropped-list")
        ) {
            onEnableTracking?.let { enable ->
                item("tracking-off") {
                    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("compat-dropped-tracking-off")) {
                        Text("「スレ落ち・隔離判定を行う」がOFFなので、消えたスレを調べていません。ONにすると、次のカタログの更新から調べます。",
                            color = palette.text)
                        TextButton(onClick = enable, modifier = Modifier.testTag("compat-dropped-tracking-on")) { Text("ONにする") }
                    }
                }
            }
            if (entries.isEmpty()) {
                item("empty") {
                    Text(
                        if (isolatedOnly) "隔離されたスレはありません" else "消えたスレはありません",
                        color = palette.text,
                        modifier = Modifier.fillMaxWidth().padding(16.dp).testTag("compat-dropped-empty")
                    )
                }
            } else {
                entries.groupBy(ClassicDroppedCatalogItem::lastSeenAtEpochMillis).forEach { (lastSeenAt, group) ->
                    item("header-$lastSeenAt") {
                        Text(
                            "${formatCompatDroppedLastSeen(lastSeenAt)} 頃まで存在",
                            color = palette.text,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("compat-dropped-header-$lastSeenAt"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    itemsIndexed(group, key = { index, entry -> "dropped-${entry.item.id}:$index" }) { _, entry ->
                        var menuOpen by remember(entry.item.id) { mutableStateOf(false) }
                        Box {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { onOpenThread(entry.item) },
                                        onLongClick = { menuOpen = true }
                                    )
                                    .testTag("compat-dropped-row-${entry.item.id}")
                                    .padding(5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (entry.item.thumbnailUrl != null) {
                                    AsyncImage(
                                        model = entry.item.thumbnailUrl,
                                        imageLoader = LocalFutachaImageLoader.current,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(60.dp)
                                            .testTag("compat-dropped-thumb-${entry.item.id}"),
                                        contentScale = ContentScale.Fit
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(60.dp)
                                            // reference app's cmn_no_thumb is an intentionally blank white bitmap.
                                            .background(Color.White)
                                            .testTag("compat-dropped-thumb-${entry.item.id}")
                                    )
                                }
                                Spacer(Modifier.width(5.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        entry.item.title.orEmpty(),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 13.sp,
                                        color = palette.text,
                                        modifier = Modifier.testTag("compat-dropped-title-${entry.item.id}")
                                    )
                                    Row(
                                        modifier = Modifier.padding(top = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val (label, badgeColor) = when (entry.classification) {
                                            ClassicCatalogDroppedClass.ISOLATED -> "隔離" to Color(0xFF1565C0)
                                            ClassicCatalogDroppedClass.DELETED -> "削除" to Color(0xFFB71C1C)
                                            ClassicCatalogDroppedClass.DIE -> "落ち" to Color(0xFF558B2F)
                                        }
                                        Text(
                                            label,
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            modifier = Modifier
                                                .background(badgeColor)
                                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                                .testTag("compat-dropped-badge-${entry.item.id}")
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            "${entry.item.replyCount}res",
                                            fontSize = 11.sp,
                                            color = palette.text,
                                            modifier = Modifier.testTag("compat-dropped-replies-${entry.item.id}")
                                        )
                                    }
                                }
                            }
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                                shape = RoundedCornerShape(2.dp),
                                containerColor = toshiakiPopupSurface(LocalCompatibilityPalette.current),
                                tonalElevation = 0.dp,
                                shadowElevation = 8.dp
                            ) {
                                if (onAddTab != null && entry.item.threadUrl.isNotBlank()) {
                                    DropdownMenuItem(
                                        text = { Text("新しいタブに追加") },
                                        colors = toshiakiMenuItemColors(),
                                        modifier = Modifier.testTag("compat-dropped-add-tab"),
                                        onClick = {
                                            menuOpen = false
                                            if (isTabOpen(entry.item)) {
                                                message = "既に追加されています"
                                            } else {
                                                onAddTab(entry.item) { message = "${takeCharacters(entry.item.title, 4)} をタブに追加しました" }
                                            }
                                        }
                                    )
                                }
                                if (onSendDel != null && entry.item.threadUrl.isNotBlank() &&
                                    (entry.item.id.toLongOrNull() ?: 0L) > 0L
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("del") },
                                        colors = toshiakiMenuItemColors(),
                                        modifier = Modifier.testTag("compat-dropped-del"),
                                        onClick = {
                                            menuOpen = false
                                            pendingDel = entry.item
                                        }
                                    )
                                }
                                if (!isolatedOnly) DropdownMenuItem(
                                    text = { Text("落ちスレを履歴から削除") },
                                    colors = toshiakiMenuItemColors(),
                                    onClick = {
                                        menuOpen = false
                                        lastingWork.launch {
                                            try {
                                                onDeleteDieEntries()
                                                messages.tell("落ちスレを削除しました")
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (failure: Throwable) {
                                                Logger.e("CompatibilityCatalog", "Failed to delete dropped entries", failure)
                                                messages.tell(failure.toCompatUserMessage("落ちスレを削除できませんでした"))
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
