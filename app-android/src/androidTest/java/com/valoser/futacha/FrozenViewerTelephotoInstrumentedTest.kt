package com.valoser.futacha

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import coil3.ColorImage
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.ui.ftutter.*
import com.valoser.futacha.shared.ui.futaber.*
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.util.createFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The frozen modes' viewer on Telephoto (owner 2026-12-09): ふたばー風 and ふたったー風 turn a page once with the pager's own
 * drag (a slow drag released between 25% and 50% no longer bounces, A2), pinch and double tap zoom with Telephoto, a
 * zoomed image neither pages nor closes, and the swipe down still closes an unzoomed one.
 */
class FrozenViewerTelephotoInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val database = "frozen_viewer_telephoto.db"
    private lateinit var store: AndroidCompatibilityStore
    private lateinit var loader: ImageLoader
    @Volatile private var closed = false

    @Before fun prepare() {
        rule.activity.deleteDatabase(database)
        store = AndroidCompatibilityStore(rule.activity, databaseName = database)
        runBlocking { store.initialize() }
        loader = ImageLoader.Builder(rule.activity).memoryCache(null).diskCache(null).components {
            add(Interceptor { chain -> SuccessResult(ColorImage(android.graphics.Color.BLUE, 128, 128), chain.request) })
        }.build()
    }

    @After fun cleanup() {
        rule.runOnUiThread { rule.activity.setContent {} }
        if (::loader.isInitialized) loader.shutdown()
        if (::store.isInitialized) runBlocking { store.closeForTest() }
        rule.activity.deleteDatabase(database)
    }

    // --- ふたばー風 ---

    private fun futaber(swipeClose: Boolean = false) {
        if (swipeClose) runBlocking { store.savePreference(FutaberSettingKeys.VIEWER_SWIPE_CLOSE, "ON") }
        val board = BoardSummary("tp", "模擬板", "", "https://may.2chan.net/b/futaba.php", "")
        val posts = (1..3).map { n ->
            val url = "https://may.2chan.net/b/src/10$n.jpg"
            Post("10$n", author = null, subject = null, timestamp = "", messageHtml = "image $n", imageUrl = url, thumbnailUrl = url)
        }
        val page = ThreadPage("101", "模擬板", null, null, posts)
        val services = FutaberMediaServices(store, null, createFileSystem(rule.activity), null)
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                FutaberTheme(FutaberThemeMode.Light) {
                    FutaberMediaOverlay(board, FutaberThreadRef("tp", "101", "TP", posts[0].imageUrl!!, 3), page, services,
                        onShowPost = {}, onClose = { closed = true })
                }
            }
        }
        waitTag("futaber-gallery-item")
        rule.onAllNodesWithTag("futaber-gallery-item")[0].performClick()
        waitCurrent("No.101の画像")
        rule.onNodeWithTag("futaber-viewer-counter").assertTextEquals("1 of 3")
    }

    @Test fun futaberSlowDragBetweenAQuarterAndHalfTurnsOnePageWithoutBouncingBack() {
        futaber()
        slowDrag(fraction = -0.35f)
        waitCurrent("No.102の画像")
        rule.onNodeWithTag("futaber-viewer-counter").assertTextEquals("2 of 3")
        // Settled: it stays on the second picture (the second turn that bounced it is gone).
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        rule.onNodeWithTag("futaber-viewer-counter").assertTextEquals("2 of 3")
        slowDrag(fraction = 0.35f)
        waitCurrent("No.101の画像")
        rule.onNodeWithTag("futaber-viewer-counter").assertTextEquals("1 of 3")
    }

    @Test fun futaberShortDragStaysOnThePage() {
        futaber()
        slowDrag(fraction = -0.15f)
        rule.waitForIdle()
        rule.onNodeWithTag("futaber-viewer-counter").assertTextEquals("1 of 3")
    }

    @Test fun futaberPinchAndDoubleTapZoomWithTelephotoAndAZoomedImageDoesNotPage() {
        futaber()
        pinchOut()
        assertZoom("拡大率 600%")
        image().performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithTag("futaber-viewer-counter").assertTextEquals("1 of 3")
        // Back to the whole picture with a double tap, then a double tap zooms twice around the tap.
        image().performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        assertZoom("拡大率 100%")
        image().performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        assertZoom("拡大率 200%")
    }

    @Test fun futaberOneFingerZoomSlidesUpToZoomIn() {
        futaber()
        image().performTouchInput {
            click(center); advanceEventTime(80)
            down(center); repeat(20) { moveBy(Offset(0f, -15f)) }; up()
        }
        rule.waitForIdle()
        val zoom = zoomDescription()
        assertTrue("one-finger zoom did not zoom in: $zoom", zoom.startsWith("拡大率") && !zoom.startsWith("拡大率 100%"))
    }

    @Test fun futaberSwipeDownClosesUnzoomedButNotZoomed() {
        futaber(swipeClose = true)
        pinchOut()
        assertZoom("拡大率 600%")
        image().performTouchInput { swipeDown(startY = top + height * 0.2f, endY = top + height * 0.8f, durationMillis = 300) }
        rule.waitForIdle()
        assertFalse("a zoomed picture pans instead of closing", closed)
        image().performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        assertZoom("拡大率 100%")
        rule.onNodeWithTag("futaber-viewer").performTouchInput {
            swipeDown(startY = top + height * 0.3f, endY = top + height * 0.8f, durationMillis = 300)
        }
        rule.waitUntil(3_000) { closed }
    }

    // --- ふたったー風 ---

    private fun ftutter() {
        val media = (1..3).map { n ->
            ClassicPostSnapshot(position = n, postNo = "6$n", timestamp = "", messageHtml = "image $n",
                imageUrl = "https://may.2chan.net/b/src/6$n.jpg", thumbnailUrl = "https://may.2chan.net/b/thumb/6${n}s.jpg")
        }
        rule.setContent {
            FtutterTheme(null, FtutterBrightness.DARK) {
                CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                    FtutterViewerScreen(media = media, initialIndex = 0,
                        settings = FtutterMediaSettings(showStrip = false, videoAutoPlay = false, videoLoop = false), privacyAlpha = 1f,
                        tools = FtutterMediaSaveTools("test", {}, {}, { _, _, _ -> FtutterBatchSaveResult(0, emptyList()) }, false), posts = emptyList(),
                        hiddenPosts = FtutterHiddenIds(emptySet(), emptySet()), design = FtutterDesignSettings(),
                        conversationOf = { emptyList() }, onToggleStrip = {}, onSearch = {},
                        onOpenBrowser = {}, onBackToPost = {}, onClose = { closed = true }, onSaveNotice = {})
                }
            }
        }
        waitCurrent("No.61の画像")
    }

    @Test fun ftutterSlowDragBetweenAQuarterAndHalfTurnsOnePageWithoutBouncingBack() {
        ftutter()
        slowDrag(fraction = -0.35f)
        waitCurrent("No.62の画像")
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertCurrent("No.62の画像")
        slowDrag(fraction = 0.35f)
        waitCurrent("No.61の画像")
        slowDrag(fraction = -0.15f)
        rule.waitForIdle()
        assertCurrent("No.61の画像")
    }

    @Test fun ftutterPinchZoomsWithTelephotoAndAZoomedImageNeitherPagesNorCloses() {
        ftutter()
        pinchOut()
        assertZoom("拡大率 600%")
        image().performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertCurrent("No.61の画像")
        image().performTouchInput { swipeDown(startY = top + height * 0.2f, endY = top + height * 0.8f, durationMillis = 200) }
        rule.waitForIdle()
        assertFalse("a zoomed picture pans instead of closing", closed)
    }

    @Test fun ftutterDoubleTapStillChangesTheDisplayModeAndTheSwipeDownCloses() {
        ftutter()
        // ふたったー風 has no double-tap zoom: a double tap changes fit / width / original and leaves the zoom alone.
        image().performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        assertZoom("拡大率 100%")
        rule.onNodeWithTag("ftutter-viewer").performTouchInput {
            swipeDown(startY = top + height * 0.2f, endY = top + height * 0.8f, durationMillis = 200)
        }
        rule.waitUntil(3_000) { closed }
    }

    // --- the post form's attachment preview (としあき, ふたったー風) ---

    @Test fun attachmentPreviewZoomsWithADoubleTapAndATapClosesItOnlyUnzoomed() {
        val png = java.io.ByteArrayOutputStream().also { out ->
            android.graphics.Bitmap.createBitmap(200, 300, android.graphics.Bitmap.Config.ARGB_8888)
                .apply { eraseColor(android.graphics.Color.RED) }
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        // The double tap waits for the picture: before it is decoded there is nothing to zoom, the tap after it closed the
        // preview, and on a busy machine the test failed.
        val shown = java.util.concurrent.atomic.AtomicBoolean()
        val decoder = ImageLoader.Builder(rule.activity).memoryCache(null).diskCache(null)
            .eventListener(object : coil3.EventListener() {
                override fun onSuccess(request: coil3.request.ImageRequest, result: coil3.request.SuccessResult) = shown.set(true)
            }).build()
        rule.setContent {
            CompositionLocalProvider(LocalFutachaImageLoader provides decoder) {
                if (!closed) com.valoser.futacha.shared.ui.board.ZoomableAttachmentPreviewDialog(png, "添付画像プレビュー") { closed = true }
            }
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithContentDescription("添付画像プレビュー").fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(20_000) { shown.get() }
        rule.waitForIdle()
        val preview = rule.onNodeWithTag("attachment-zoom-preview")
        preview.performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        // Zoomed: a tap does not close it.
        preview.performTouchInput { click(center) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertFalse("a tap on the zoomed picture must not close it", closed)
        preview.performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        preview.performTouchInput { click(center) }
        rule.waitUntil(3_000) { closed }
        decoder.shutdown()
    }

    // --- helpers ---

    private fun waitTag(tag: String) = rule.waitUntil(5_000) {
        rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun current(description: String) =
        hasTestTag("compat-viewer-image-page") and hasContentDescription(description)

    private fun waitCurrent(description: String) = rule.waitUntil(5_000) {
        rule.onAllNodes(current(description)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun assertCurrent(description: String) {
        assertTrue("the current page is not $description", rule.onAllNodes(current(description)).fetchSemanticsNodes().size == 1)
    }

    /** The current page's image node (it carries the zoom state). */
    private fun image() = rule.onNode(hasTestTag("compat-viewer-image-page") and hasStateDescriptionStartingWith())

    private fun hasStateDescriptionStartingWith() = SemanticsMatcher("has a zoom state") {
        it.config.getOrNull(SemanticsProperties.StateDescription)?.startsWith("拡大率") == true
    }

    private fun zoomDescription(): String = image().fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun assertZoom(prefix: String) {
        val zoom = zoomDescription()
        assertTrue("expected $prefix, got $zoom", zoom.startsWith(prefix))
    }

    private fun pinchOut() {
        image().performTouchInput {
            val c = center
            pinch(start0 = c + Offset(-20f, 0f), end0 = c + Offset(-300f, 0f), start1 = c + Offset(20f, 0f), end1 = c + Offset(300f, 0f))
        }
        rule.waitForIdle()
    }

    /** A slow one-finger drag of [fraction] of the page's width (negative: to the left), too slow to be a fling. */
    private fun slowDrag(fraction: Float) {
        rule.onNode(hasTestTag("compat-viewer-image-page")).performTouchInput {
            val steps = 24
            val step = width * fraction / steps
            down(center)
            repeat(steps) { moveBy(Offset(step, 0f), delayMillis = 50) }
            up()
        }
        rule.waitForIdle()
    }
}
