@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.image.LocalThumbnailGifAnimation
import com.valoser.futacha.shared.ui.image.stillPicture
import com.valoser.futacha.shared.ui.image.thumbnailStaysStill
import com.valoser.futacha.shared.ui.image.failureOf
import com.valoser.futacha.shared.util.cutText
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.compositeOver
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

@Composable
internal fun ToshiakiCatalogGridItem(
    item: CatalogItem,
    imageRetryGeneration: Int,
    thumbnailRequestSizePx: Int,
    lowQuality: Boolean,
    replyIndicator: ClassicCatalogReplyIndicator?,
    isOld: Boolean,
    droppedClass: ClassicCatalogDroppedClass? = null,
    titleLength: Int,
    fontSize: Int,
    cropThumbnail: Boolean,
    showReplyCount: Boolean,
    privacyAlpha: Float,
    matchedWatchWords: List<String> = emptyList(),
    /** may 1447457420: the thread of the tab open now is tinted so it can be found again in the catalog. */
    isOpen: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val palette = LocalCompatibilityPalette.current
    // CatalogFragment leaves the item container transparent: its 5dp top
    // spacer exposes the gray catalog surface, while the image/title surfaces
    // themselves are explicitly white (or black in the black theme).
    val catalogCardBackground = toshiakiCatalogSurface(palette)
    val imageLoader = LocalFutachaImageLoader.current
    val replyCountPlacement = toshiakiCatalogReplyCountPlacement(showReplyCount)
    val platformContext = LocalPlatformContext.current
    val imageCandidates = remember(item.threadUrl, item.thumbnailUrl, item.fullImageUrl, lowQuality) {
        toshiakiCatalogPreviewCandidates(item, lowQuality)
    }
    // A failed AsyncImagePainter retains Error while its model is unchanged.
    // Reset the candidate and painter identity after a completed catalog
    // refresh; successful URLs are still served by Coil's stable URL caches.
    var imageCandidateIndex by remember(imageCandidates, imageRetryGeneration) {
        mutableIntStateOf(0)
    }
    val imageUrl = imageCandidates.getOrNull(imageCandidateIndex)
    val still = thumbnailStaysStill(imageUrl, LocalThumbnailGifAnimation.current)
    val imagePainter = key(imageRetryGeneration) {
        rememberAsyncImagePainter(
            model = remember(
                platformContext,
                still,
                imageUrl,
                imageRetryGeneration,
                thumbnailRequestSizePx,
                cropThumbnail
            ) {
                ImageRequest.Builder(platformContext)
                    .data(imageUrl)
                    .toshiakiImageFallbackPolicy()
                    .videoThumbnailRequestPriority(VideoThumbnailRequestPriority.PREFETCH)
                    .size(thumbnailRequestSizePx, thumbnailRequestSizePx)
                    .scale(if (cropThumbnail) coil3.size.Scale.FILL else coil3.size.Scale.FIT)
                    .precision(coil3.size.Precision.INEXACT)
                    .crossfade(false)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .stillPicture(still)
                    .build()
            },
            imageLoader = imageLoader
        )
    }
    val imageState by imagePainter.state.collectAsStateWithLifecycle()
    val highQualityPainter = rememberCompatCatalogHighQualityPainter(
        item = item,
        imageUrl = imageUrl,
        imageState = imageState,
        intrinsicSize = imagePainter.intrinsicSize,
        slotWidthPx = thumbnailRequestSizePx,
        slotHeightPx = thumbnailRequestSizePx,
        lowQuality = lowQuality,
        crop = cropThumbnail,
        imageLoader = imageLoader
    )
    val promptMetadata = rememberGenerationMetadata(item.fullImageUrl, imageState, visible = privacyAlpha >= 1f)
    LaunchedEffect(imageState, imageCandidateIndex, imageCandidates.size) {
        // Only the error of the candidate shown (see failureOf).
        val failure = imageState.failureOf(imageUrl)
        if (failure != null &&
            imageCandidateIndex < imageCandidates.lastIndex &&
            shouldAdvanceCompatCatalogPreviewCandidate(imageUrl, failure)
        ) {
            imageCandidateIndex += 1
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("compat-catalog-item-${item.id}")
            .then(if (isOpen) Modifier.drawWithContent { drawContent(); drawRect(TOSHIAKI_CATALOG_OPEN_THREAD_TINT) } else Modifier)
            .toshiakiCatalogOpenMark(isOpen)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            // The legacy GridView starts the image at the card edge and leaves
            // a 5dp (about 13px on the reference device) top spacer.  A 1dp
            // horizontal inset made every thumbnail visibly narrower than the
            // reference app, so keep the card edge flush and match the measured 216px
            // media area at density 420.
            .padding(
                start = 0.dp,
                end = 0.dp,
                top = ToshiakiCatalogVisualContract.itemTopSpacerDp.dp,
                bottom = 0.dp
            ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                // CatalogAdapter assigns the thumbnail a square size of
                // screenWidth / gridColumns.  A fixed height leaves the
                // top/bottom crop different from reference app.
                .aspectRatio(ToshiakiCatalogVisualContract.thumbnailAspectRatio)
                // CatalogFragment's ImageView explicitly uses white as its
                // light-theme background and black only for the black theme.
                .background(catalogCardBackground)
        ) {
            if (imageUrl != null && imageState !is coil3.compose.AsyncImagePainter.State.Error) {
                Image(
                    painter = highQualityPainter ?: imagePainter,
                    contentDescription = item.title,
                    contentScale = if (cropThumbnail) ContentScale.Crop else ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("compat-catalog-image-${item.id}")
                        .toshiakiPrivacyImageEffect(privacyAlpha)
                )
            } else {
                // Keep a title-bearing accessibility node even when a cached
                // catalog row has no OP image. This also makes placeholder
                // cards behave like image cards for test/accessibility users.
                Box(
                    modifier = Modifier.fillMaxSize().semantics {
                        contentDescription = item.title.orEmpty()
                    }
                )
            }
            if (replyCountPlacement == ToshiakiCatalogReplyCountPlacement.ON_THUMBNAIL) {
                // seq29 (aimg 01a1ec77): on small 5-column cells the opaque
                // strips hid much of the picture.  Keep them translucent and
                // only as tall as the digits.
                Row(
                    modifier = Modifier.align(Alignment.TopEnd)
                        .background(catalogCardBackground.copy(alpha = TOSHIAKI_CATALOG_OVERLAY_ALPHA)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isOld) Text("古", color = Color(0xFFFF8000), fontSize = 12.sp, lineHeight = 13.sp)
                    Text(item.replyCount.toString(), fontSize = 12.sp, lineHeight = 13.sp, color = palette.text)
                    replyIndicator?.let { indicator ->
                        ToshiakiNewRepliesBadge(indicator.count)
                    }
                }
            }
            droppedClass?.let { classification ->
                Text(
                    text = classification.toshiakiCatalogDroppedLabel,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .background(classification.toshiakiCatalogDroppedColor)
                        .padding(horizontal = 3.dp, vertical = 1.dp),
                    color = Color.White,
                    fontSize = 11.sp
                )
            }
            PromptAiBadge(promptMetadata, Modifier.align(Alignment.BottomEnd))
            if (matchedWatchWords.isNotEmpty()) {
                Text(
                    text = matchedWatchWords.joinToString("・"),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .background(palette.searchResultBackground.copy(alpha = TOSHIAKI_CATALOG_OVERLAY_ALPHA))
                        .padding(horizontal = 3.dp),
                    color = palette.text,
                    fontSize = 11.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text(
            item.title.orEmpty().cutText(titleLength),
            maxLines = 1,
            fontSize = fontSize.sp,
            lineHeight = 18.sp,
            color = palette.text,
            // catalog_gridview_item.xml uses match_parent here.  Keeping the
            // Text composable at intrinsic width leaves a gray strip beside
            // short titles, so its white surface is shorter than the image.
            modifier = Modifier
                .fillMaxWidth()
                .background(catalogCardBackground)
                .padding(horizontal = ToshiakiCatalogVisualContract.titleHorizontalPaddingDp.dp)
        )
        if (replyCountPlacement == ToshiakiCatalogReplyCountPlacement.BELOW_TITLE) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(catalogCardBackground)
                    .padding(horizontal = ToshiakiCatalogVisualContract.titleHorizontalPaddingDp.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isOld) Text("古", color = Color(0xFFFF8000), fontSize = 12.sp)
                Text(item.replyCount.toString(), fontSize = 12.sp, color = palette.text)
                replyIndicator?.let { indicator ->
                    ToshiakiNewRepliesBadge(indicator.count)
                }
            }
        }
    }
}

@Composable
internal fun ToshiakiCatalogListItem(
    item: CatalogItem,
    imageRetryGeneration: Int,
    thumbnailRequestSizePx: Int,
    lowQuality: Boolean,
    replyIndicator: ClassicCatalogReplyIndicator?,
    isOld: Boolean,
    droppedClass: ClassicCatalogDroppedClass? = null,
    titleLength: Int,
    fontSize: Int,
    cropThumbnail: Boolean,
    rowHeight: Dp,
    thumbnailSize: Dp,
    privacyAlpha: Float,
    matchedWatchWords: List<String> = emptyList(),
    /** may 1447457420: the thread of the tab open now is tinted so it can be found again in the catalog. */
    isOpen: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val palette = LocalCompatibilityPalette.current
    // The old list item has a transparent row container.  Only its thumbnail
    // is given the explicit light/black surface; the catalog gray remains
    // visible around and between rows.
    val catalogCardBackground = toshiakiCatalogSurface(palette)
    val imageLoader = LocalFutachaImageLoader.current
    val platformContext = LocalPlatformContext.current
    val imageCandidates = remember(item.threadUrl, item.thumbnailUrl, item.fullImageUrl, lowQuality) {
        toshiakiCatalogPreviewCandidates(item, lowQuality)
    }
    var imageCandidateIndex by remember(imageCandidates, imageRetryGeneration) {
        mutableIntStateOf(0)
    }
    val imageUrl = imageCandidates.getOrNull(imageCandidateIndex)
    val still = thumbnailStaysStill(imageUrl, LocalThumbnailGifAnimation.current)
    val imagePainter = key(imageRetryGeneration) {
        rememberAsyncImagePainter(
            model = remember(
                platformContext,
                still,
                imageUrl,
                imageRetryGeneration,
                thumbnailRequestSizePx,
                cropThumbnail
            ) {
                ImageRequest.Builder(platformContext)
                    .data(imageUrl)
                    .toshiakiImageFallbackPolicy()
                    .videoThumbnailRequestPriority(VideoThumbnailRequestPriority.PREFETCH)
                    .size(thumbnailRequestSizePx, thumbnailRequestSizePx)
                    .scale(if (cropThumbnail) coil3.size.Scale.FILL else coil3.size.Scale.FIT)
                    .precision(coil3.size.Precision.INEXACT)
                    .crossfade(false)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .stillPicture(still)
                    .build()
            },
            imageLoader = imageLoader
        )
    }
    val imageState by imagePainter.state.collectAsStateWithLifecycle()
    val highQualityPainter = rememberCompatCatalogHighQualityPainter(
        item = item,
        imageUrl = imageUrl,
        imageState = imageState,
        intrinsicSize = imagePainter.intrinsicSize,
        slotWidthPx = thumbnailRequestSizePx,
        slotHeightPx = thumbnailRequestSizePx,
        lowQuality = lowQuality,
        crop = cropThumbnail,
        imageLoader = imageLoader
    )
    val promptMetadata = rememberGenerationMetadata(item.fullImageUrl, imageState, visible = privacyAlpha >= 1f)
    LaunchedEffect(imageState, imageCandidateIndex, imageCandidates.size) {
        // Only the error of the candidate shown (see failureOf).
        val failure = imageState.failureOf(imageUrl)
        if (failure != null &&
            imageCandidateIndex < imageCandidates.lastIndex &&
            shouldAdvanceCompatCatalogPreviewCandidate(imageUrl, failure)
        ) {
            imageCandidateIndex += 1
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().height(rowHeight)
            .testTag("compat-catalog-item-${item.id}")
            .background(if (isOpen) TOSHIAKI_CATALOG_OPEN_THREAD_TINT.compositeOver(palette.background) else if (matchedWatchWords.isNotEmpty()) palette.searchResultBackground else palette.background)
            .toshiakiCatalogOpenMark(isOpen)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(thumbnailSize)
                .background(catalogCardBackground)
        ) {
            if (imageUrl != null && imageState !is coil3.compose.AsyncImagePainter.State.Error) {
                Image(
                    painter = highQualityPainter ?: imagePainter,
                    contentDescription = item.title,
                    contentScale = if (cropThumbnail) ContentScale.Crop else ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("compat-catalog-image-${item.id}")
                        .toshiakiPrivacyImageEffect(privacyAlpha)
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize().semantics {
                        contentDescription = item.title.orEmpty()
                    }
                )
            }
            PromptAiBadge(promptMetadata, Modifier.align(Alignment.BottomEnd))
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
            if (matchedWatchWords.isNotEmpty()) {
                Text(
                    matchedWatchWords.joinToString("・"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = (fontSize - 2).coerceAtLeast(8).sp,
                    color = ToshiakiTeal
                )
            }
            Text(
                item.title.orEmpty().cutText(titleLength),
                maxLines = 2,
                fontSize = fontSize.sp,
                color = palette.text
            )
        }
        droppedClass?.let { classification ->
            Text(
                classification.toshiakiCatalogDroppedLabel,
                color = classification.toshiakiCatalogDroppedColor,
                fontSize = fontSize.sp
            )
        }
        if (isOld) Text("古", color = Color(0xFFFF8000), fontSize = fontSize.sp)
        Column(horizontalAlignment = Alignment.End) {
            Text(item.replyCount.toString(), fontSize = fontSize.sp, color = palette.text)
            replyIndicator?.let { indicator ->
                ToshiakiNewRepliesBadge(indicator.count)
            }
        }
    }
    HorizontalDivider(color = ToshiakiDivider)
}

private val ClassicCatalogDroppedClass.toshiakiCatalogDroppedLabel: String
    get() = when (this) {
        ClassicCatalogDroppedClass.ISOLATED -> "隔離"
        ClassicCatalogDroppedClass.DELETED -> "削除"
        ClassicCatalogDroppedClass.DIE -> "落ち"
    }

private val ClassicCatalogDroppedClass.toshiakiCatalogDroppedColor: Color
    get() = when (this) {
        ClassicCatalogDroppedClass.ISOLATED -> Color(0xFF1565C0)
        ClassicCatalogDroppedClass.DELETED -> Color(0xFFB71C1C)
        ClassicCatalogDroppedClass.DIE -> Color(0xFF558B2F)
    }

/**
 * Catalog slots may play an animated original; the user accepted motion in
 * the catalog. Catalog pages state no file size, so only cached originals are used.
 */
@Composable
private fun rememberCompatCatalogHighQualityPainter(
    item: CatalogItem,
    imageUrl: String?,
    imageState: coil3.compose.AsyncImagePainter.State,
    intrinsicSize: androidx.compose.ui.geometry.Size,
    slotWidthPx: Int,
    slotHeightPx: Int,
    lowQuality: Boolean,
    crop: Boolean,
    imageLoader: coil3.ImageLoader
): androidx.compose.ui.graphics.painter.Painter? {
    val mode = com.valoser.futacha.shared.ui.image.LocalHighQualityThumbnailMode.current
    // The catalog tag's width/height describe the 50px /cat/ image, not the
    // /thumb/ image shown here, so only the decoded thumbnail's size is used.
    val thumbnailWidth = intrinsicSize.width.takeIf { it.isFinite() }?.toInt()
    val thumbnailHeight = intrinsicSize.height.takeIf { it.isFinite() }?.toInt()
    val plan = remember(mode, item.fullImageUrl, imageUrl, thumbnailWidth, thumbnailHeight, slotWidthPx, slotHeightPx, lowQuality, crop) {
        if (lowQuality || imageUrl != item.thumbnailUrl) null
        else com.valoser.futacha.shared.ui.image.planHighQualityThumbnail(
            mode = mode,
            originalUrl = item.fullImageUrl,
            thumbnailUrl = imageUrl,
            thumbnailWidthPx = thumbnailWidth,
            thumbnailHeightPx = thumbnailHeight,
            boxWidthPx = slotWidthPx,
            boxHeightPx = slotHeightPx,
            originalSize = com.valoser.futacha.shared.ui.image.OriginalSize.Unknown,
            allowAnimation = true,
            crop = crop
        )
    }
    return com.valoser.futacha.shared.ui.image.rememberHighQualityThumbnailOverride(
        plan = plan,
        thumbnailReady = imageState is coil3.compose.AsyncImagePainter.State.Success,
        imageLoader = imageLoader
    )
}

internal val TOSHIAKI_NEW_REPLIES_BADGE_COLOR = Color(0xFF9C2020)

@Composable
internal fun ToshiakiNewRepliesBadge(count: Int, label: Boolean = false) {
    if (count <= 0) return
    Text(if (label) "新着 $count" else "+$count",
        color = Color.White, fontSize = 12.sp, maxLines = 1,
        modifier = Modifier.background(TOSHIAKI_NEW_REPLIES_BADGE_COLOR, androidx.compose.foundation.shape.RoundedCornerShape(3.dp))
            .padding(horizontal = 3.dp, vertical = 1.dp)
            .semantics { contentDescription = "新着レス${count}件" })
}

/** A light blue over the cell; the text keeps its colour on it in both light and black themes. */
internal val TOSHIAKI_CATALOG_OPEN_THREAD_TINT = androidx.compose.ui.graphics.Color(0x403C8CFF)

/** The thread number of the open tab when it belongs to [boardKey]; null otherwise. */
internal fun toshiakiCatalogOpenThreadNo(tabs: List<ClassicTab>, activeTabKey: String?, boardKey: String): String? =
    tabs.firstOrNull { it.key == activeTabKey }?.takeIf { it.boardKey == boardKey }?.threadNo

private fun Modifier.toshiakiCatalogOpenMark(isOpen: Boolean): Modifier =
    if (isOpen) semantics { stateDescription = TOSHIAKI_CATALOG_OPEN_THREAD_STATE } else this

internal const val TOSHIAKI_CATALOG_OPEN_THREAD_STATE = "開いているスレ"

/**
 * The state a thread is known to be in: the tab's own flags first (from the thread page), then what the catalog
 * found when the thread left it. Null for a thread with nothing known.
 */
internal fun toshiakiThreadCatalogStatus(tab: ClassicTab, dropped: List<ClassicDroppedCatalogItem>): ClassicCatalogDroppedClass? =
    when {
        tab.isIsolated -> ClassicCatalogDroppedClass.ISOLATED
        tab.isDeleted || tab.isExploded -> ClassicCatalogDroppedClass.DELETED
        tab.isDead -> ClassicCatalogDroppedClass.DIE
        else -> dropped.firstOrNull { it.item.id == tab.threadNo }?.classification
    }

/** A 4dp band in the catalog's colour for the state, with its word at the right so the colour is not the only sign. */
@Composable
internal fun ToshiakiThreadStatusBand(status: ClassicCatalogDroppedClass, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().testTag("compat-thread-status-band")) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(status.toshiakiCatalogDroppedColor))
        Text(
            status.toshiakiCatalogDroppedLabel,
            color = Color.White, fontSize = 10.sp, lineHeight = 12.sp,
            modifier = Modifier.align(Alignment.TopEnd).padding(end = 8.dp)
                .background(status.toshiakiCatalogDroppedColor, androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp))
                .padding(horizontal = 4.dp)
        )
    }
}

/** How opaque the labels drawn over a grid thumbnail are (seq29). */
internal const val TOSHIAKI_CATALOG_OVERLAY_ALPHA = 0.72f
