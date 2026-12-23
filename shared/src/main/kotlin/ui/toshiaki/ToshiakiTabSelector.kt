@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.FlowPreview::class,
    kotlin.time.ExperimentalTime::class
)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.ui.lazy.uniqueItems
import com.valoser.futacha.shared.ui.ScaledTabCell
import com.valoser.futacha.shared.ui.TabStripScale
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.widthIn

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
import androidx.compose.foundation.border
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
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
import com.valoser.futacha.shared.classic.unfinishedNotice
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
import com.valoser.futacha.shared.classic.filterCompatThreadPosts
import com.valoser.futacha.shared.classic.withoutNgChain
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

/**
 * Applies the active page's deleted-post presentation and NG filtering to the
 * adjacent tab, so a tab swipe never flashes posts the thread itself hides.
 */
internal suspend fun toshiakiNeighborPreviewVisiblePosts(
    posts: List<ClassicPostSnapshot>,
    tabKey: String,
    boardKey: String,
    showDeletedPosts: Boolean,
    ngEnabled: Boolean,
    ngChain: Boolean,
    ngRules: List<ClassicNgRule>,
    hiddenPostNos: Set<String> = emptySet(),
    imagePhashes: Map<String, List<String>> = emptyMap(),
    imageNgPhashThreshold: Int = ClassicImagePhash.DEFAULT_THRESHOLD
): List<ClassicPostSnapshot> {
    val presented = presentCompatPostsForDeletedVisibilityOffMain(
        posts = posts,
        showDeletedContent = showDeletedPosts
    )
    if (!ngEnabled) return presented
    val index = buildCompatThreadNgRuleIndex(ngRules, scopeKey = tabKey, boardKey = boardKey)
    val filter = {
        // What the AI hides is taken away after the chain, as the thread itself does: it starts no chain.
        withoutNgChain(presented, filterCompatThreadPosts(
            posts = presented,
            ngEnabled = true,
            index = index,
            imagePhashes = imagePhashes,
            imagePhashThreshold = imageNgPhashThreshold
        ), ngChain).filter { it.postNo !in hiddenPostNos }
    }
    return try {
        if (presented.size <= TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT && !index.hasRegex) {
            filter()
        } else {
            withContext(AppDispatchers.parsing) { filter() }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        // Same fallback as the active page: keep the readable body.
        Logger.e("CompatibilityThread", "Failed to filter neighbor preview posts", failure)
        presented
    }
}

/** Identity holder so list-state keys do not compare whole post lists. */
/**
 * What the next tab's list is filtered with. A list is shown only with the conditions it was made for: when one changes
 * (an NG rule added, the AI hiding more posts, deleted posts turned off) the older list, which may show posts now hidden,
 * is not drawn while the new one is made (re-audit: it stayed on screen until the new list was ready).
 */
internal data class ToshiakiNeighborFilter(
    val tabKey: String,
    val revision: Long?,
    val showDeletedPosts: Boolean,
    val ngEnabled: Boolean,
    val ngChain: Boolean,
    val ngRules: List<ClassicNgRule>,
    val imagePhashes: Map<String, List<String>>?,
    val aiHiddenPostNos: Set<String>,
    val imageNgPhashThreshold: Int,
)

/** The next tab's filtered list and the conditions it was made with. */
internal class ToshiakiNeighborVisiblePosts(private val filter: ToshiakiNeighborFilter, private val posts: List<ClassicPostSnapshot>) {
    /** The list when it was made with [now], else null (shown as loading). */
    fun postsFor(now: ToshiakiNeighborFilter): List<ClassicPostSnapshot>? = posts.takeIf { filter == now }
}

/**
 * Adjacent-page surface used while the pager is being dragged.  It must use
 * the same post renderer as the active page: the old lightweight text-only
 * preview hid attachments and always started at No.0, which was exactly the
 * misleading intermediate screen reported for tab swipes.
 */
@Composable
internal fun ToshiakiThreadPagerNeighborPreview(
    tab: ClassicTab,
    snapshot: ClassicThreadSnapshot?,
    fontSize: Int,
    thumbnailSize: Int,
    upsThumbnailSize: Int,
    upsThumbnailMethod: String,
    wifiConnected: Boolean,
    privacyAlpha: Float,
    hideDefaultNameAndSubject: Boolean,
    simpleQuoteCount: Boolean,
    saidaneDisplayMode: String,
    saidaneThreshold: Int,
    modifier: Modifier = Modifier,
    showDeletedPosts: Boolean = true,
    ngEnabled: Boolean = false,
    ngChain: Boolean = false,
    ngRules: List<ClassicNgRule> = emptyList(),
    imagePhashes: Map<String, List<String>>? = emptyMap(),
    imageNgPhashThreshold: Int = ClassicImagePhash.DEFAULT_THRESHOLD,
    aiHiddenPostNos: Set<String> = emptySet()
) {
    val palette = LocalCompatibilityPalette.current
    // Null until the deleted/NG presentation for this revision is ready; the
    // raw snapshot is never rendered, otherwise hidden posts flash mid-swipe.
    var visiblePosts by remember(tab.key, snapshot?.revision) {
        mutableStateOf<ToshiakiNeighborVisiblePosts?>(null)
    }
    val filter = ToshiakiNeighborFilter(
        tab.key, snapshot?.revision, showDeletedPosts, ngEnabled, ngChain, ngRules, imagePhashes, aiHiddenPostNos, imageNgPhashThreshold
    )
    LaunchedEffect(filter) {
        val posts = snapshot?.posts ?: return@LaunchedEffect
        val readyHashes = imagePhashes ?: return@LaunchedEffect
        visiblePosts = ToshiakiNeighborVisiblePosts(
            filter,
            toshiakiNeighborPreviewVisiblePosts(
                posts = posts,
                tabKey = tab.key,
                boardKey = tab.boardKey,
                showDeletedPosts = showDeletedPosts,
                ngEnabled = ngEnabled,
                ngChain = ngChain,
                ngRules = ngRules,
                imagePhashes = readyHashes,
                hiddenPostNos = aiHiddenPostNos,
                imageNgPhashThreshold = imageNgPhashThreshold
            )
        )
    }
    var neighborPosterIdentityProgress by remember(tab.key, snapshot?.revision) {
        mutableStateOf<Map<String, List<ClassicPosterIdentityProgress>>>(emptyMap())
    }
    LaunchedEffect(tab.key, snapshot?.revision) {
        val posts = snapshot?.posts.orEmpty()
        neighborPosterIdentityProgress = if (posts.size <= TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT * 4) {
            classicPosterIdentityProgressByPost(posts)
        } else {
            withContext(AppDispatchers.parsing) { classicPosterIdentityProgressByPost(posts) }
        }
    }
    Column(modifier = modifier.background(palette.background)) {
        val visible = visiblePosts?.postsFor(filter)
        if (snapshot == null || visible == null || imagePhashes == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("読み込み中…", color = palette.uiPrimaryText)
            }
        } else {
            // Resolve the anchor against the filtered list (the active page
            // does the same), so hidden posts do not shift the restored row.
            // Key the list state by the loaded list: if it were created while
            // the posts were still loading, Compose would retain (0, 0) and
            // expose the thread top during the swipe.
            val listState = key(
                tab.key,
                visible,
                tab.scrollAnchor.postNo,
                tab.scrollAnchor.offsetPx,
                tab.scrollAnchor.fallbackIndex
            ) {
                val scrollPosition = resolveCompatScrollPosition(
                    snapshot.copy(posts = visible),
                    tab.scrollAnchor
                )
                rememberLazyListState(
                    initialFirstVisibleItemIndex = scrollPosition.index,
                    initialFirstVisibleItemScrollOffset = scrollPosition.offsetPx
                )
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                // Archive/cache merges and malformed live responses can carry
                // duplicate or blank post numbers. A LazyColumn key made only
                // from postNo crashes during the catalog -> thread transition
                // (#29); position keeps each rendered row unique while the
                // post number remains the semantic identity everywhere else.
                uniqueItems(visible, key = { "${it.postNo}:${it.position}" }) { post ->
                    ToshiakiPostRow(
                        post = post,
                        fontSize = fontSize,
                        thumbnailSize = thumbnailSize,
                        upsThumbnailSize = upsThumbnailSize,
                        upsThumbnailMethod = upsThumbnailMethod,
                        wifiConnected = wifiConnected,
                        privacyAlpha = privacyAlpha,
                        hideDefaultNameAndSubject = hideDefaultNameAndSubject,
                        simpleQuoteCount = simpleQuoteCount,
                        saidaneDisplayMode = saidaneDisplayMode,
                        saidaneThreshold = saidaneThreshold,
                        posterIdentityProgress = neighborPosterIdentityProgress[post.postNo].orEmpty()
                    )
                }
            }
        }
    }
}

@Composable
internal fun ToshiakiTabSelector(
    tabs: List<ClassicTab>,
    currentTabKey: String?,
    threadContext: Boolean,
    onSelect: (ClassicTab) -> Unit,
    onClose: (ClassicTab) -> Unit,
    /** タブの大きさ (design/designTabSelectorScale, shared by futacha and toshiaki); standard is the 60x40dp cell. */
    scale: TabStripScale,
    modifier: Modifier = Modifier,
    onReply: () -> Unit = {},
    onCheckUpdates: () -> Unit = {},
    onReload: () -> Unit = {},
    longTapAction: String = "選択メニュー",
    /** プライバシーモードの画像の見え方（カタログ・スレッドの画像と同じ）。1 = そのまま。 */
    privacyAlpha: Float
) {
    // State can briefly contain a tab restored by Undo while a concurrent
    // history/catalog open is being committed. LazyRow keys must still be
    // unique for that frame; using the stable-key projection here prevents a
    // crash without falling back to positional keys (which would break tab
    // state retention and close animations).
    val uniqueTabs = distinctCompatTabs(tabs)
    var menuTab by remember { mutableStateOf<ClassicTab?>(null) }
    var dragState by remember { mutableStateOf<ToshiakiSelectorDragState?>(null) }
    var closingTabKey by remember { mutableStateOf<String?>(null) }
    var selectorWidthPx by remember { mutableFloatStateOf(0f) }
    val closeTab by rememberUpdatedState(onClose)
    val palette = LocalCompatibilityPalette.current
    val windowSize = LocalWindowInfo.current.containerSize
    val previewWidthPx = with(LocalDensity.current) { scale.dp(TOSHIAKI_TAB_CELL_WIDTH_DP).roundToPx() }
    val previewHeightPx = with(LocalDensity.current) { scale.dp(TOSHIAKI_TAB_CELL_HEIGHT_DP).roundToPx() }

    fun dispatchSelectorEffect(effect: ClassicSelectorActionEffect, tab: ClassicTab) {
        when (effect) {
            ClassicSelectorActionEffect.NONE -> Unit
            ClassicSelectorActionEffect.CHECK_UPDATES -> onCheckUpdates()
            ClassicSelectorActionEffect.RELOAD_CURRENT -> onReload()
            ClassicSelectorActionEffect.SELECT_TAB -> onSelect(tab)
            ClassicSelectorActionEffect.REPLY_CURRENT -> onReply()
            ClassicSelectorActionEffect.CLOSE_TAB -> onClose(tab)
            ClassicSelectorActionEffect.OPEN_MENU -> menuTab = tab
        }
    }

    fun runLongTapAction(tab: ClassicTab) = dispatchSelectorEffect(
        effect = resolveCompatSelectorLongTapEffect(
            configuredAction = longTapAction,
            threadContext = threadContext,
            isCurrentTab = tab.key == currentTabKey
        ),
        tab = tab
    )
    // A gesture outlives a composition: it calls the newest runLongTapAction, not the one of its first composition.
    val latestRunLongTapAction by androidx.compose.runtime.rememberUpdatedState { tab: ClassicTab -> runLongTapAction(tab) }

    // aimg seq45: coming back from another screen recreated the row at the first tab, so the thread being read
    // could sit off screen. Bring the current tab into view whenever it is not (and only then).
    val selectorListState = rememberLazyListState()
    val currentTabIndex = uniqueTabs.indexOfFirst { it.key == currentTabKey }
    LaunchedEffect(currentTabKey, currentTabIndex, uniqueTabs.size) {
        if (currentTabIndex < 0) return@LaunchedEffect
        val target = toshiakiSelectorScrollTarget(
            currentIndex = currentTabIndex,
            visibleIndexes = selectorListState.layoutInfo.visibleItemsInfo
                .filter { item ->
                    item.offset >= selectorListState.layoutInfo.viewportStartOffset &&
                        item.offset + item.size <= selectorListState.layoutInfo.viewportEndOffset
                }
                .map { it.index },
            visibleCount = selectorListState.layoutInfo.visibleItemsInfo.size
        ) ?: return@LaunchedEffect
        selectorListState.scrollToItem(target)
    }
    LazyRow(
        state = selectorListState,
        modifier = modifier
            .fillMaxWidth()
            .height(scale.dp(TOSHIAKI_TAB_CELL_HEIGHT_DP))
            .background(palette.chrome)
            // OVER selectors sit on top of the thread's media. Keep the
            // selector in the hit-test front as well as the draw front;
            // otherwise a tap/swipe can be delivered to the image underneath.
            .zIndex(20f)
            .onGloballyPositioned { selectorWidthPx = it.size.width.toFloat() }
            .testTag("compat-tab-selector")
    ) {
        uniqueItems(uniqueTabs, key = { it.key }) { tab ->
            var itemRootOffset by remember(tab.key) { mutableStateOf(Offset.Zero) }
            val closing = closingTabKey == tab.key
            val closeProgress by animateFloatAsState(
                targetValue = if (closing) 1f else 0f,
                animationSpec = tween(
                    durationMillis = TOSHIAKI_SELECTOR_CLOSE_DURATION_MILLIS,
                    easing = ToshiakiAccelerateDecelerateEasing
                ),
                finishedListener = { progress ->
                    if (progress == 1f && closingTabKey == tab.key) {
                        closingTabKey = null
                        closeTab(tab)
                    }
                },
                label = "compat selector close"
            )
            val transform = toshiakiSelectorCloseTransform(closeProgress)
            Box(
                modifier = Modifier
                    .width(scale.dp(TOSHIAKI_TAB_CELL_WIDTH_DP))
                    .height(scale.dp(TOSHIAKI_TAB_CELL_HEIGHT_DP))
                    .zIndex(if (closing) 1f else 0f)
                    .graphicsLayer {
                        scaleX = if (closing) transform.scale else 1f
                        scaleY = if (closing) transform.scale else 1f
                        rotationZ = if (closing) transform.rotationDegrees else 0f
                    }
                    .onGloballyPositioned { itemRootOffset = it.positionInRoot() }
                    // A regular horizontal drag belongs to LazyRow so an
                    // overflowing selector can scroll (#60). Closing remains
                    // available through the deliberate long-press drag below.
                    .pointerInput(
                        tab.key,
                        longTapAction,
                        currentTabKey,
                        selectorWidthPx
                    ) {
                        var lastScreenX = 0f
                        var lastScreenY = 0f
                        var armed = false
                        detectDragGesturesAfterLongPress(
                            onDragStart = { local ->
                                lastScreenX = itemRootOffset.x + local.x
                                lastScreenY = itemRootOffset.y + local.y
                                armed = false
                                dragState = ToshiakiSelectorDragState(
                                    tab = tab,
                                    itemLeft = itemRootOffset.x,
                                    itemTop = itemRootOffset.y,
                                    pointerX = lastScreenX,
                                    pointerY = lastScreenY,
                                    closeArmed = false,
                                    shadowAlphaAdd = toshiakiSelectorShadowAlphaAdd(lastScreenY, itemRootOffset.y),
                                    holdLabel = longTapAction
                                )
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                lastScreenX = itemRootOffset.x + change.position.x
                                lastScreenY = itemRootOffset.y + change.position.y
                                armed = isCompatSelectorCloseDrop(
                                    screenX = lastScreenX,
                                    screenY = lastScreenY,
                                    itemTopOnScreen = itemRootOffset.y,
                                    displayWidth = selectorWidthPx
                                )
                                dragState = ToshiakiSelectorDragState(
                                    tab = tab,
                                    itemLeft = itemRootOffset.x,
                                    itemTop = itemRootOffset.y,
                                    pointerX = lastScreenX,
                                    pointerY = lastScreenY,
                                    closeArmed = armed,
                                    shadowAlphaAdd = toshiakiSelectorShadowAlphaAdd(lastScreenY, itemRootOffset.y),
                                    holdLabel = if (armed) "スレを閉じる" else ""
                                )
                            },
                            onDragEnd = {
                                val endedInsideItem = lastScreenX in itemRootOffset.x..(itemRootOffset.x + size.width) &&
                                    lastScreenY in itemRootOffset.y..(itemRootOffset.y + size.height)
                                dragState = null
                                when {
                                    armed -> closingTabKey = tab.key
                                    endedInsideItem -> latestRunLongTapAction(tab)
                                }
                            },
                            onDragCancel = { dragState = null }
                        )
                    }
                    .clickable(enabled = !closing) { onSelect(tab) }
                    // TalkBack (owner 2026-12-09): the long press and the drag to close, which only a finger could reach.
                    .semantics {
                        if (!closing) {
                            onLongClick(label = longTapAction) { runLongTapAction(tab); true }
                            customActions = listOf(CustomAccessibilityAction("スレを閉じる") { closingTabKey = tab.key; true })
                        }
                    }
                    .testTag("compat-selector-tab-${tab.key}")
            ) {
                ToshiakiTabSelectorCell(tab, tab.key == currentTabKey, threadContext, scale, privacyAlpha)
            }
        }
    }
    dragState?.let { drag ->
        val previewOffset = toshiakiSelectorPreviewOffset(
            itemLeftInRoot = drag.itemLeft,
            pointerYInRoot = drag.pointerY,
            viewportWidth = windowSize.width,
            viewportHeight = windowSize.height,
            previewWidth = previewWidthPx,
            previewHeight = previewHeightPx
        )
        FutachaAppLockAwareWindow { Popup(
            popupPositionProvider = ToshiakiSelectorWindowPositionProvider,
            properties = PopupProperties(
                focusable = false,
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                clippingEnabled = false
            )
        ) {
            val blackAlpha = ((120f + (80f * drag.shadowAlphaAdd)) / 255f).coerceIn(0f, 1f)
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = blackAlpha))
                    .testTag("compat-selector-drag-shadow")
            ) {
                if (drag.holdLabel.isNotBlank()) {
                    Text(
                        drag.holdLabel,
                        color = Color(0x80FFFFFF),
                        fontSize = 42.sp,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                Box(
                    Modifier.offset {
                        IntOffset(previewOffset.x, previewOffset.y)
                    }.size(scale.dp(TOSHIAKI_TAB_CELL_WIDTH_DP), scale.dp(TOSHIAKI_TAB_CELL_HEIGHT_DP))
                        .testTag("compat-selector-drag-preview")
                ) {
                    ToshiakiTabSelectorCell(drag.tab, drag.tab.key == currentTabKey, threadContext, scale, privacyAlpha)
                }
            }
        } }
    }
    menuTab?.let { selected ->
        ToshiakiLegacyChoiceDialog(
            onDismiss = { menuTab = null },
            choices = classicSelectorContextChoices(threadContext, selected.key == currentTabKey),
            alignment = if (threadContext) Alignment.BottomCenter else Alignment.Center,
            onChoice = { choice ->
                dispatchSelectorEffect(resolveCompatSelectorMenuEffect(choice), selected)
            }
        )
    }
}

private data class ToshiakiSelectorDragState(
    val tab: ClassicTab,
    val itemLeft: Float,
    val itemTop: Float,
    val pointerX: Float,
    val pointerY: Float,
    val closeArmed: Boolean,
    val shadowAlphaAdd: Float,
    val holdLabel: String
)

private val ToshiakiAccelerateDecelerateEasing = Easing { fraction ->
    ((cos((fraction + 1f) * PI) / 2.0) + 0.5).toFloat()
}

@Composable
private fun ToshiakiTabSelectorCell(
    tab: ClassicTab, active: Boolean, threadContext: Boolean, scale: TabStripScale, privacyAlpha: Float
) {
    // The cell is a 60x40dp picture with a 16dp title band, drawn at the chosen tab size as a whole.  With the
    // system text size at its largest the labels outgrew the band and were
    // cut off (aimg 01a1ec77 seq16).  The title stays readable through the
    // semantics below, so the drawn labels keep their own size here.
    ScaledTabCell(scale, systemFontScale = false) {
        ToshiakiTabSelectorCellContent(tab, active, threadContext, privacyAlpha)
    }
}

/** The tab cell at the standard size (reference app's selector). */
internal const val TOSHIAKI_TAB_CELL_WIDTH_DP = 60f
internal const val TOSHIAKI_TAB_CELL_HEIGHT_DP = 40f

/** タブの大きさ: design/designTabSelectorScale. */
internal const val TOSHIAKI_TAB_SELECTOR_SCALE_KEY = "designTabSelectorScale"

@Composable
private fun ToshiakiTabSelectorCellContent(tab: ClassicTab, active: Boolean, threadContext: Boolean, privacyAlpha: Float) {
    val palette = LocalCompatibilityPalette.current
    val status = com.valoser.futacha.shared.ui.board.threadStatusText(
        com.valoser.futacha.shared.model.ThreadStatus(tab.isDead, tab.isIsolated, tab.isDeleted, tab.isExploded))
    Box(Modifier.fillMaxSize().semantics {
        contentDescription = "${tab.title}、未読${tab.unreadCount}件" + if (status.isEmpty()) "" else "、$status"
    }) {
        AsyncImage(
            model = tab.thumbnailUrl,
            imageLoader = LocalFutachaImageLoader.current,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.align(Alignment.Center).width(58.dp).height(40.dp)
                .toshiakiPrivacyImageEffect(privacyAlpha)
                .graphicsLayer { alpha = if (tab.isDead) 0.5f else 1f }
                .testTag("compat-tab-image-${tab.key}")
        )
        Box(
            Modifier.fillMaxWidth().height(16.dp).align(Alignment.BottomCenter)
                .background(
                    if (threadContext && active) palette.chrome.copy(alpha = 0.9f)
                    else Color.Black.copy(alpha = 0.46f)
                )
                .testTag("compat-tab-title-scrim-${tab.key}"),
            contentAlignment = Alignment.Center
        ) {
            Text(
                takeCharacters(tab.title, 4),
                color = Color.White,
                fontSize = 12.sp,
                // The selector label must not inherit the screen's 24sp body
                // line height: that lifts its glyphs above the 16dp title band.
                lineHeight = 16.sp,
                maxLines = 1,
                softWrap = false,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.testTag("compat-tab-title-${tab.key}")
            )
        }
        // The thread being read gets a frame so it can be found in the list (may 1448734840).
        if (threadContext && active) Box(
            Modifier.matchParentSize()
                .border(2.dp, Color(0xFFFF9800), androidx.compose.foundation.shape.RoundedCornerShape(3.dp))
                .testTag("compat-tab-current-frame-${tab.key}")
        )
        if (status.isNotEmpty()) Text(
            com.valoser.futacha.shared.ui.board.threadStatusBadgeText(
                com.valoser.futacha.shared.model.ThreadStatus(tab.isDead, tab.isIsolated, tab.isDeleted, tab.isExploded)),
            color = Color.White, fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopStart).widthIn(max = if (tab.unreadCount > 0) 30.dp else 56.dp)
                .background(Color.Black.copy(alpha = 0.85f))
                .testTag("compat-tab-status-${tab.key}")
        )
        if (tab.unreadCount > 0) {
            // may 1447461140: red text straight on the picture was hard to read; the catalog's white-on-red badge is used.
            Box(Modifier.align(Alignment.TopEnd).padding(1.dp).testTag("compat-tab-unread-${tab.key}")) {
                ToshiakiNewRepliesBadge(tab.unreadCount)
            }
        }
    }
}

internal const val TOSHIAKI_REFRESH_ALL_TABS_BUSY_NOTICE = "全タブの更新確認中です"

/** What "全タブ更新確認" tells when it is over (re-audit L17), with what the time left unchecked (re-audit L81). */
internal fun toshiakiRefreshAllTabsDoneNotice(result: com.valoser.futacha.shared.classic.ClassicBackgroundRefreshResult): String =
    buildString {
        append("全タブの更新確認が終わりました（更新 ${result.updatedTabs}件、終了 ${result.deadTabs}件")
        if (result.failures > 0) append("、失敗 ${result.failures}件")
        append("）")
        append(result.unfinishedNotice)
    }

/**
 * aimg seq45: the first item to scroll to so the current tab is fully in view, or null when it already is. The current
 * tab goes near the middle so its neighbours stay visible.
 */
internal fun toshiakiSelectorScrollTarget(currentIndex: Int, visibleIndexes: List<Int>, visibleCount: Int): Int? {
    if (currentIndex < 0 || currentIndex in visibleIndexes) return null
    return (currentIndex - (visibleCount.coerceAtLeast(1) / 2)).coerceAtLeast(0)
}
