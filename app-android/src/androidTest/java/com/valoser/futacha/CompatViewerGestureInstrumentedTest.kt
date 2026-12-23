package com.valoser.futacha

import com.valoser.futacha.shared.testing.letTimePass
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.size.Size
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.click
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

class CompatViewerGestureInstrumentedTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "compat_viewer_gesture_${System.currentTimeMillis()}.db"
    private lateinit var store: AndroidCompatibilityStore
    private var testImageLoader: ImageLoader? = null
    private var testHttpClient: FakeHttp? = null
    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "https://may.2chan.net/b/res/1234567890.htm"

    @Before
    fun prepareStore() {
        runBlocking {
            val canonicalThread = canonicalizeThreadUrl(threadUrl) ?: error("canonical thread")
            val boardKey = compatBoardKey(boardUrl)
            val tabKey = compatTabKey(canonicalThread.canonicalUrl)
            store = AndroidCompatibilityStore(context, databaseName = databaseName)
            store.initialize()
            store.savePreference("compat.commonUsedVersion", "1.0")
            // The mock threads use an official board address: no report to the external archive (the test database
            // is deleted afterwards, so nothing has to be restored).
            store.savePreference("compat.archive_report.enabled", "OFF")
            store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
            store.openTab(
                ClassicTab(
                    key = tabKey,
                    canonicalUrl = canonicalThread.canonicalUrl,
                    originalUrl = threadUrl,
                    boardKey = boardKey,
                    boardName = "may/b",
                    threadNo = "1234567890",
                    title = "Viewer gesture",
                    replyCount = 2,
                    insertedAtEpochMillis = 1L,
                    contentUpdatedAtEpochMillis = 1L,
                    snapshotRevision = 1L
                )
            )
            store.saveThreadSnapshotCountingPosts(
                ClassicThreadSnapshot(
                    tabKey = tabKey,
                    revision = 1L,
                    fetchedAtEpochMillis = 1L,
                    posts = listOf(
                        post(0, "1", "https://example.invalid/1.jpg"),
                        post(1, "2", "https://example.invalid/2.jpg")
                    )
                )
            )
        }
    }

    @After
    fun closeStore() {
        testHttpClient?.close()
        testImageLoader?.shutdown()
        if (::store.isInitialized) runBlocking { store.closeForTest() }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun catalogReloadRetriesAVisibleImageThatPreviouslyFailed() {
        val imageUrl = "test://compat-catalog/retry"
        val imageRequests = AtomicInteger(0)
        val interceptor = object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                if (chain.request.data.toString() != imageUrl) return chain.proceed()
                return if (imageRequests.incrementAndGet() == 1) {
                    ErrorResult(
                        image = null,
                        request = chain.request,
                        throwable = IllegalStateException("intentional first request failure")
                    )
                } else {
                    SuccessResult(
                        image = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).apply {
                            eraseColor(android.graphics.Color.GREEN)
                        }.asImage(),
                        request = chain.request,
                        dataSource = DataSource.MEMORY
                    )
                }
            }
        }
        testImageLoader = ImageLoader.Builder(context).components { add(interceptor) }.build()
        val catalogRequests = AtomicInteger(0)
        val repository = object : BoardRepository by FakeBoardRepository() {
            override suspend fun getCatalogWithSettings(
                board: String,
                mode: CatalogMode,
                settings: CatalogFetchSettings
            ): List<CatalogItem> {
                catalogRequests.incrementAndGet()
                return listOf(
                    CatalogItem(
                        id = "retry-image",
                        threadUrl = "${boardUrl}res/987.htm",
                        title = "RETRY-IMAGE",
                        thumbnailUrl = imageUrl,
                        fullImageUrl = null,
                        replyCount = 1
                    )
                )
            }
        }
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = repository,
                    imageLoader = testImageLoader,
                    catalogImageLoader = testImageLoader,
                    onExitApplication = {}
                )
            }
        }

        rule.onNodeWithText(boardUrl).performClick()
        rule.waitUntil(5_000) { imageRequests.get() == 1 }

        rule.onNodeWithContentDescription("リロード").performClick()
        rule.waitUntil(5_000) { catalogRequests.get() >= 2 && imageRequests.get() >= 2 }
        rule.onNodeWithTag("compat-catalog-image-retry-image", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun threadThumbnailDoesNotMultiplyExhaustedTransportRetries() {
        val sourceUrl = "test://compat-thread/source"
        val thumbnailUrl = "test://compat-thread/thumbnail"
        runBlocking {
            val tabKey = compatTabKey(canonicalizeThreadUrl(threadUrl)!!.canonicalUrl)
            store.saveThreadSnapshotCountingPosts(
                ClassicThreadSnapshot(
                    tabKey = tabKey,
                    revision = 2L,
                    fetchedAtEpochMillis = 2L,
                    posts = listOf(postWithThumbnail(0, "1", sourceUrl, thumbnailUrl))
                )
            )
        }
        val thumbnailRequests = AtomicInteger(0)
        val sourceRequests = AtomicInteger(0)
        val interceptor = object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                return when (chain.request.data.toString()) {
                    thumbnailUrl -> if (thumbnailRequests.incrementAndGet() < 3) {
                        ErrorResult(
                            image = null,
                            request = chain.request,
                            throwable = IllegalStateException("intentional transient thumbnail failure")
                        )
                    } else {
                        SuccessResult(
                            image = bitmap(android.graphics.Color.GREEN, 24, 24).asImage(),
                            request = chain.request,
                            dataSource = DataSource.MEMORY
                        )
                    }

                    sourceUrl -> {
                        sourceRequests.incrementAndGet()
                        SuccessResult(
                            image = bitmap(android.graphics.Color.YELLOW, 48, 48).asImage(),
                            request = chain.request,
                            dataSource = DataSource.MEMORY
                        )
                    }

                    else -> chain.proceed()
                }
            }
        }
        testImageLoader = ImageLoader.Builder(context).components { add(interceptor) }.build()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }

        rule.waitUntil(5_000) {
            rule.onAllNodesWithTag("compat-thread-thumbnail-1-terminal-error", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        check(thumbnailRequests.get() == 1) { "UI repeated a transport failure" }
        check(sourceRequests.get() == 0) { "Transport failure triggered an original image download" }
    }

    /** The closed drawer's tab thumbnails wait for the drawer, and load once it is opened. */
    @Test
    fun drawerTabThumbnailLoadsOnlyOnceTheDrawerIsOpened() {
        val tabThumbnailUrl = "test://compat-drawer/tab-thumbnail"
        val tabUrl = "https://may.2chan.net/b/res/9.htm"
        val tabKey = compatTabKey(tabUrl)
        runBlocking {
            store.openTab(ClassicTab(tabKey, tabUrl, tabUrl, compatBoardKey(boardUrl), "may/b", "9", "ドロワーのタブ",
                thumbnailUrl = tabThumbnailUrl, insertedAtEpochMillis = 1, contentUpdatedAtEpochMillis = 1))
        }
        val tabThumbnailRequests = AtomicInteger(0)
        val interceptor = object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): ImageResult =
                if (chain.request.data.toString() == tabThumbnailUrl) {
                    tabThumbnailRequests.incrementAndGet()
                    SuccessResult(image = bitmap(android.graphics.Color.GREEN, 24, 24).asImage(),
                        request = chain.request, dataSource = DataSource.MEMORY)
                } else chain.proceed()
        }
        testImageLoader = ImageLoader.Builder(context).components { add(interceptor) }.build()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(store = store, repository = null, imageLoader = testImageLoader, onExitApplication = {})
            }
        }
        rule.letTimePass(1_000)
        org.junit.Assert.assertEquals("The closed drawer must not load its tab thumbnails", 0, tabThumbnailRequests.get())

        rule.onNodeWithContentDescription("ドロワー").performClick()
        rule.onNodeWithContentDescription("開いているタブ").performClick()
        rule.waitUntil(10_000) { tabThumbnailRequests.get() >= 1 }
        rule.waitForIdle()
        org.junit.Assert.assertEquals(1, tabThumbnailRequests.get())
    }

    @Test
    fun threadMissingThumbnailFallsBackOnce() {
        val sourceUrl = "test://compat-thread/source"
        val thumbnailUrl = "test://compat-thread/thumbnail"
        runBlocking {
            val tabKey = compatTabKey(canonicalizeThreadUrl(threadUrl)!!.canonicalUrl)
            store.saveThreadSnapshotCountingPosts(
                ClassicThreadSnapshot(
                    tabKey = tabKey,
                    revision = 2L,
                    fetchedAtEpochMillis = 2L,
                    posts = listOf(postWithThumbnail(0, "1", sourceUrl, thumbnailUrl))
                )
            )
        }
        val thumbnailRequests = AtomicInteger(0)
        val sourceRequests = AtomicInteger(0)
        val interceptor = object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                return when (chain.request.data.toString()) {
                    thumbnailUrl -> if (thumbnailRequests.incrementAndGet() < 3) {
                        ErrorResult(
                            image = null,
                            request = chain.request,
                            throwable = coil3.network.HttpException(coil3.network.NetworkResponse(code = 404))
                        )
                    } else {
                        SuccessResult(
                            image = bitmap(android.graphics.Color.GREEN, 24, 24).asImage(),
                            request = chain.request,
                            dataSource = DataSource.MEMORY
                        )
                    }

                    sourceUrl -> {
                        sourceRequests.incrementAndGet()
                        SuccessResult(
                            image = bitmap(android.graphics.Color.YELLOW, 48, 48).asImage(),
                            request = chain.request,
                            dataSource = DataSource.MEMORY
                        )
                    }

                    else -> chain.proceed()
                }
            }
        }
        testImageLoader = ImageLoader.Builder(context).components { add(interceptor) }.build()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }

        rule.waitUntil(5_000) {
            rule.onAllNodesWithTag("compat-thread-thumbnail-1-ready", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        check(thumbnailRequests.get() == 1) { "UI repeated a transport failure" }
        check(sourceRequests.get() == 1) { "Missing thumbnail must switch to the original once" }
    }

    @Test
    fun apuSmallImageUsesCachedSourceWithoutProbingDerivedThumbnail() {
        val sourceUrl = "https://dec.2chan.net/up2/src/fu7189334.png"
        val derivedThumbnailUrl = "https://dec.2chan.net/up2/thumb/fu7189334s.jpg"
        runBlocking {
            store.savePreference("compat.thread.threadUpsThumbMethod", "表示する")
            val tabKey = compatTabKey(canonicalizeThreadUrl(threadUrl)!!.canonicalUrl)
            store.saveThreadSnapshotCountingPosts(
                ClassicThreadSnapshot(
                    tabKey = tabKey,
                    revision = 2L,
                    fetchedAtEpochMillis = 2L,
                    posts = listOf(postWithThumbnail(0, "1", sourceUrl, derivedThumbnailUrl))
                )
            )
        }
        val sourceRequests = AtomicInteger(0)
        val derivedThumbnailRequests = AtomicInteger(0)
        val interceptor = object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                return when (chain.request.data.toString()) {
                    sourceUrl -> {
                        sourceRequests.incrementAndGet()
                        SuccessResult(
                            image = bitmap(android.graphics.Color.CYAN, 96, 48).asImage(),
                            request = chain.request,
                            dataSource = DataSource.MEMORY
                        )
                    }
                    derivedThumbnailUrl -> {
                        derivedThumbnailRequests.incrementAndGet()
                        ErrorResult(
                            image = null,
                            request = chain.request,
                            throwable = IllegalStateException("derived thumbnail must not be requested")
                        )
                    }
                    else -> chain.proceed()
                }
            }
        }
        testImageLoader = ImageLoader.Builder(context).components { add(interceptor) }.build()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }

        rule.waitUntil(10_000) {
            sourceRequests.get() == 1 &&
                rule.onAllNodesWithTag("compat-thread-thumbnail-1-ready", useUnmergedTree = true)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false)
                    .isNotEmpty()
        }
        check(derivedThumbnailRequests.get() == 0) {
            "Apu-small image probed a derived thumbnail before its cached source"
        }
    }

    @Test
    fun galleryReopenDoesNotRepeatStaticPngApngProbe() {
        val sourceUrl = "https://dec.2chan.net/up2/src/fu7189334.png"
        runBlocking {
            val tabKey = compatTabKey(canonicalizeThreadUrl(threadUrl)!!.canonicalUrl)
            store.saveThreadSnapshotCountingPosts(
                ClassicThreadSnapshot(
                    tabKey = tabKey,
                    revision = 2L,
                    fetchedAtEpochMillis = 2L,
                    posts = listOf(post(0, "1", sourceUrl))
                )
            )
        }
        val apngProbeRequests = AtomicInteger(0)
        val unexpectedSecondProbe = CompletableDeferred<Unit>()
        val staticPngPrefix = byteArrayOf(
            0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
            0, 0, 0, 0,
            'I'.code.toByte(), 'D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte(),
            0, 0, 0, 0
        )
        testHttpClient = FakeHttp(HttpStack.OkHttp) { request ->
            if (request.url == sourceUrl) {
                val count = apngProbeRequests.incrementAndGet()
                if (count > 1) unexpectedSecondProbe.complete(Unit)
                check(request.header("Range") == "bytes=0-1048575") {
                    "APNG marker request was not bounded: ${request.header("Range")}"
                }
                respond(
                    staticPngPrefix,
                    status = 206,
                    headers = mapOf("Content-Type" to "image/png")
                )
            } else {
                respond("", status = 404)
            }
        }
        val interceptor = object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                if (chain.request.data.toString() != sourceUrl) return chain.proceed()
                return SuccessResult(
                    image = bitmap(android.graphics.Color.CYAN, 96, 48).asImage(),
                    request = chain.request,
                    dataSource = DataSource.MEMORY
                )
            }
        }
        testImageLoader = ImageLoader.Builder(context).components { add(interceptor) }.build()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    httpClient = testHttpClient?.http,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }

        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription("画像一覧")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        rule.onNodeWithContentDescription("画像一覧").performClick()
        rule.waitUntil(5_000) { apngProbeRequests.get() == 1 }
        rule.onNodeWithTag("compat-gallery-item-1").assertIsDisplayed()

        androidx.test.espresso.Espresso.pressBack()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithContentDescription("画像一覧")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        rule.onNodeWithContentDescription("画像一覧").performClick()
        rule.onNodeWithTag("compat-gallery-item-1").assertIsDisplayed()
        rule.waitForIdle()

        val repeated = runBlocking {
            withTimeoutOrNull(750) { unexpectedSecondProbe.await() }
        }
        check(repeated == null && apngProbeRequests.get() == 1) {
            "Static PNG APNG probe repeated after gallery reopen: ${apngProbeRequests.get()} requests"
        }
    }

    @Test
    fun delayedThreadThumbnailShowsProgressInsteadOfBlankSpace() {
        val imageUrl = "test://compat-thread/delayed"
        runBlocking {
            val tabKey = compatTabKey(canonicalizeThreadUrl(threadUrl)!!.canonicalUrl)
            store.saveThreadSnapshotCountingPosts(
                ClassicThreadSnapshot(
                    tabKey = tabKey,
                    revision = 2L,
                    fetchedAtEpochMillis = 2L,
                    posts = listOf(postWithThumbnail(0, "1", imageUrl, imageUrl))
                )
            )
        }
        val requestStarted = CompletableDeferred<Unit>()
        val releaseRequest = CompletableDeferred<Unit>()
        val interceptor = object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                if (chain.request.data.toString() != imageUrl) return chain.proceed()
                requestStarted.complete(Unit)
                releaseRequest.await()
                return SuccessResult(
                    image = bitmap(android.graphics.Color.MAGENTA, 24, 24).asImage(),
                    request = chain.request,
                    dataSource = DataSource.MEMORY
                )
            }
        }
        testImageLoader = ImageLoader.Builder(context).components { add(interceptor) }.build()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }

        // Let the Compose clock advance while cached posts are restored. A
        // blocking await here can stop the test before the image enters UI.
        rule.waitUntil(10_000) { requestStarted.isCompleted }
        rule.waitUntil(5_000) {
            rule.onAllNodesWithTag(
                "compat-thread-thumbnail-1-placeholder",
                useUnmergedTree = true
            ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        rule.onNodeWithTag("compat-thread-thumbnail-1-placeholder", useUnmergedTree = true)
            .assertIsDisplayed()
        releaseRequest.complete(Unit)
        rule.waitUntil(5_000) {
            rule.onAllNodesWithTag("compat-thread-thumbnail-1-ready", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
    }

    @Test
    fun deepLinkIsAcknowledgedAfterThreadOpensAndDefersChangeLog() {
        runBlocking { store.savePreference("compat.commonUsedVersion", "0.9") }
        val consumed = AtomicBoolean(false)
        val activeDeepLink = mutableStateOf<String?>(threadUrl)
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    appVersion = "1.0",
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = activeDeepLink.value,
                    onThreadDeepLinkConsumed = {
                        consumed.set(true)
                        activeDeepLink.value = null
                    },
                    onExitApplication = {}
                )
            }
        }

        rule.waitUntil(10_000) {
            consumed.get() && rule.onAllNodesWithTag("compat-thread-post-1", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        rule.onAllNodesWithText("更新履歴")
            .assertCountEquals(0)

        androidx.test.espresso.Espresso.pressBack()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText("更新履歴")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        rule.onNodeWithText("更新履歴").assertIsDisplayed()
    }

    @Test
    fun profileSwitchApprovedDeepLinkAddsBoardWithoutASecondDialog() {
        val approvedUrl = "https://img.2chan.net/b/res/987654321.htm"
        val consumed = AtomicBoolean(false)
        val activeDeepLink = mutableStateOf<String?>(approvedUrl)
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = activeDeepLink.value,
                    initialThreadDeepLinkPreapprovedBoardRegistration = true,
                    onThreadDeepLinkConsumed = {
                        consumed.set(true)
                        activeDeepLink.value = null
                    },
                    onExitApplication = {}
                )
            }
        }

        rule.waitUntil(10_000) { consumed.get() }
        rule.onAllNodesWithText("未登録の板").assertCountEquals(0)
        check(
            runBlocking {
                store.boards.first().any { it.canonicalUrl == "https://img.2chan.net/b/" }
            }
        ) { "Preapproved deep link did not persist its board" }
    }

    /**
     * With "スレッドを開いた時に更新" OFF the cached body is shown as is (2026-10-04 spec):
     * neither opening the thread nor coming back from the viewer may fetch it.
     */
    @Test
    fun viewerBackRestoresCachedThreadWithoutNetworkRefresh() {
        runBlocking { store.savePreference("compat.catalog.catalogThreadOpenWithReload", "OFF") }
        val threadRequests = AtomicInteger(0)
        setThreadContent(countingRepository(threadRequests))
        waitForThreadImage()
        rule.waitForIdle()
        check(threadRequests.get() == 0) { "Cached thread unexpectedly fetched on entry with reopening OFF" }

        openViewerAndComeBack()
        check(threadRequests.get() == 0) { "Viewer return triggered an unnecessary thread fetch" }
    }

    /**
     * With the default ON, opening the thread fetches it once after the cached
     * body is shown. Coming back from the viewer is not opening the thread
     * again and must not fetch it a second time.
     *
     * The repository answers with the same two posts as the cache so the
     * refreshed screen still has the thumbnails this test taps. Fetches run
     * on the composition's dispatcher, so waitForIdle() covers a fetch started
     * by the thread screen's restart.
     */
    @Test
    fun viewerBackDoesNotRefetchWhenThreadOpenReloadIsOn() {
        val threadRequests = AtomicInteger(0)
        val completedRequests = AtomicInteger(0)
        setThreadContent(countingRepository(threadRequests, completedRequests))
        waitForThreadImage()
        rule.waitUntil(10_000) { completedRequests.get() >= 1 }
        rule.waitForIdle()
        check(threadRequests.get() == 1) { "Opening the thread should fetch exactly once: ${threadRequests.get()}" }

        openViewerAndComeBack()
        check(threadRequests.get() == 1) {
            "Viewer return triggered an unnecessary thread fetch (${threadRequests.get()} fetches in total)"
        }
    }

    private fun countingRepository(
        requests: AtomicInteger,
        completed: AtomicInteger = AtomicInteger(0)
    ): BoardRepository = object : BoardRepository by FakeBoardRepository() {
        override suspend fun getThreadByUrl(threadUrl: String): ThreadPage {
            requests.incrementAndGet()
            return try {
                cachedThreadPage()
            } finally {
                completed.incrementAndGet()
            }
        }
    }

    private fun setThreadContent(repository: BoardRepository) {
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = repository,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }
    }

    private fun waitForThreadImage() {
        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription("No.1の画像")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
    }

    private fun openViewerAndComeBack() {
        rule.onNodeWithContentDescription("No.1の画像").performClick()
        waitForViewerCounter("1/2")
        rule.onNodeWithTag("compat-viewer-toolbar-icon-back", useUnmergedTree = true).performClick()
        waitForThreadImage()
        rule.waitForIdle()
    }

    /** The same two posts as the cached snapshot prepared in [prepareStore]. */
    private fun cachedThreadPage() = ThreadPage(
        threadId = "1234567890",
        boardTitle = "may/b",
        expiresAtLabel = null,
        deletedNotice = null,
        posts = listOf("1", "2").map { postNo ->
            com.valoser.futacha.shared.model.Post(
                id = postNo,
                author = null,
                subject = null,
                timestamp = "26/08/05(水)22:00:00",
                messageHtml = "image $postNo",
                imageUrl = "https://example.invalid/$postNo.jpg",
                thumbnailUrl = "https://example.invalid/$postNo.jpg"
            )
        }
    )

    @Test
    fun thousandReplyThreadOnlyRequestsImagesNearTheVisibleViewport() {
        val imagePrefix = "test://compat-large/"
        runBlocking {
            val tabKey = compatTabKey(canonicalizeThreadUrl(threadUrl)!!.canonicalUrl)
            store.saveThreadSnapshotCountingPosts(
                ClassicThreadSnapshot(
                    tabKey = tabKey,
                    revision = 2L,
                    fetchedAtEpochMillis = 2L,
                    posts = (0..1_000).map { position ->
                        val imageUrl = if (position % 10 == 0) "$imagePrefix$position" else null
                        ClassicPostSnapshot(
                            position = position,
                            postNo = (position + 1).toString(),
                            timestamp = "26/08/05(水)22:00:00",
                            messageHtml = "large post $position",
                            imageUrl = imageUrl,
                            thumbnailUrl = imageUrl
                        )
                    }
                )
            )
        }
        val imageRequests = AtomicInteger(0)
        val interceptor = object : Interceptor {
            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                if (!chain.request.data.toString().startsWith(imagePrefix)) return chain.proceed()
                imageRequests.incrementAndGet()
                return SuccessResult(
                    image = bitmap(android.graphics.Color.CYAN, 24, 24).asImage(),
                    request = chain.request,
                    dataSource = DataSource.MEMORY
                )
            }
        }
        testImageLoader = ImageLoader.Builder(context).components { add(interceptor) }.build()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText("large post 0")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        rule.onNodeWithContentDescription("ページ最下部へ").performClick()
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText("large post 1000")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        rule.onNodeWithTag("compat-thread-thumbnail-1001-ready", useUnmergedTree = true)
            .assertIsDisplayed()
        check(imageRequests.get() < 25) {
            "Large thread eagerly requested too many images: ${imageRequests.get()}"
        }
    }

    @Test
    fun viewerDoesNotPaintThumbnailWhileSourceImageIsStillLoading() {
        // Use URLs that do not occur anywhere in the thread screen. The
        // thumbnail is returned immediately, while the source is held behind
        // a gate. This makes it impossible for the pre-view thread row to
        // warm the source request before the viewer is opened.
        val sourceUrl = "test://compat-viewer/source"
        val thumbnailUrl = "test://compat-viewer/thumbnail"
        runBlocking {
            val tabKey = compatTabKey(canonicalizeThreadUrl(threadUrl)!!.canonicalUrl)
            store.saveThreadSnapshotCountingPosts(
                ClassicThreadSnapshot(
                    tabKey = tabKey,
                    revision = 2L,
                    fetchedAtEpochMillis = 2L,
                    posts = listOf(postWithThumbnail(0, "1", sourceUrl, thumbnailUrl))
                )
            )
        }
        val interceptor = GatedViewerImageInterceptor(sourceUrl, thumbnailUrl)
        testImageLoader = ImageLoader.Builder(context)
            .components {
                add(interceptor)
            }
            .build()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription("No.1の画像")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        rule.onNodeWithContentDescription("No.1の画像").performClick()
        waitForViewerCounter("1/1")
        rule.waitUntil(10_000) { interceptor.sourceStarted }
        // The Image node can have no drawable bounds while Coil is still in
        // State.Empty on some Compose versions, so existence of this tagged
        // state node is the reliable assertion here.
        check(
            rule.onAllNodesWithTag("compat-viewer-source-loading", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        )
        check(
            rule.onAllNodesWithTag("compat-viewer-thumbnail-fallback", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isEmpty()
        )
        interceptor.releaseSource.complete(Unit)
        rule.waitUntil(10_000) {
            rule.onAllNodesWithTag("compat-viewer-source-ready", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        // Owner 2026-12-09: Telephoto asks for a frame about the viewer's size and reads tiles once zoomed, so the
        // source is no longer decoded at Size.ORIGINAL (the full-size redraw that froze ふたちゃ's zoom).
        check(interceptor.sourceSize != null && interceptor.sourceSize != Size.ORIGINAL) {
            "Viewer source request should be viewer-sized, not original: ${interceptor.sourceSize}"
        }
    }

    @Test
    fun pinchZoomOwnsPanAndPreventsPagerOrDismissUntilReset() {
        // Telephoto zooms a shown picture only (owner 2026-12-09), so the viewer gets real pictures here.
        testImageLoader = solidImageLoader()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription("No.1の画像")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        rule.onNodeWithContentDescription("No.1の画像").performClick()
        waitForViewerCounter("1/2")
        val image = rule.onNodeWithContentDescription("No.1の画像")
        image.assert(hasStateDescription("拡大率 100% 位置 0,0"))

        image.performTouchInput {
            val c = center
            pinch(
                start0 = c + Offset(-20f, 0f),
                end0 = c + Offset(-300f, 0f),
                start1 = c + Offset(20f, 0f),
                end1 = c + Offset(300f, 0f)
            )
        }
        image.assert(hasStateDescription("拡大率 600% 位置 0,0"))

        image.performTouchInput { swipeLeft() }
        rule.onNodeWithText("1/2").assertIsDisplayed()
        image.performTouchInput { swipeUp() }
        rule.onNodeWithText("1/2").assertIsDisplayed()
    }

    @Test
    fun theDoubleTapZoomSettingZoomsWithOneFingerAndBack() {
        // 1447421636 / 1447426180 / 1447426705: off by default (the display mode cycle stays).
        runBlocking { store.savePreference("compat.control.controlViewerDoubleTapZoom", "ON") }
        testImageLoader = solidImageLoader()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(store = store, repository = null, imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl, onExitApplication = {})
            }
        }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription("No.1の画像").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        rule.onNodeWithContentDescription("No.1の画像").performClick()
        waitForViewerCounter("1/2")
        val image = rule.onNodeWithContentDescription("No.1の画像")
        image.assert(hasStateDescription("拡大率 100% 位置 0,0"))
        image.performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        check(!image.fetchSemanticsNode().config[SemanticsProperties.StateDescription].startsWith("拡大率 100%")) { "double tap did not zoom" }
        image.performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        image.assert(hasStateDescription("拡大率 100% 位置 0,0"))
        // Tap, then touch again and slide down, as maps do: one-finger zoom in.
        image.performTouchInput {
            click(center); advanceEventTime(80)
            down(center); for (i in 1..20) moveBy(Offset(0f, 15f)); up()
        }
        rule.waitForIdle()
        val zoomed = image.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        check(zoomed.startsWith("拡大率") && !zoomed.startsWith("拡大率 100%")) { "one-finger zoom did not zoom: $zoomed" }
        rule.onNodeWithText("1/2").assertIsDisplayed()
    }

    @Test
    fun viewerKeepsPannedTransformWhenTheViewerRecomposes() {
        testImageLoader = solidImageLoader()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription("No.1の画像")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        var image = rule.onNodeWithContentDescription("No.1の画像")
        image.performClick()
        waitForViewerCounter("1/2")

        image = rule.onNodeWithContentDescription("No.1の画像")
        image.performTouchInput {
            val c = center
            pinch(
                start0 = c + Offset(-20f, 0f),
                end0 = c + Offset(-300f, 0f),
                start1 = c + Offset(20f, 0f),
                end1 = c + Offset(300f, 0f)
            )
        }
        rule.waitForIdle()
        val afterPinchDescription = image.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        check(afterPinchDescription.startsWith("拡大率 600%")) {
            "Pinch transform was not retained before pan: $afterPinchDescription"
        }
        // The left 24dp belong to the tab drawer's edge swipe (it consumes a rightward drag); the image pans from inside.
        image.performTouchInput { swipeRight(startX = left + width * 0.1f) }
        rule.waitForIdle()
        val beforeDescription = image.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        check(beforeDescription.contains("位置 ")) { "Pan was not reported: $beforeDescription" }
        check(!beforeDescription.endsWith("位置 0,0")) {
            "Pan unexpectedly returned to the centre: $beforeDescription"
        }

        // A chrome toggle forces the parent Scaffold/Pager to recompose. The
        // transform must remain attached to the media URL, not to the pager
        // item instance that happened to render it.
        image.performClick()
        image = rule.onNodeWithContentDescription("No.1の画像")
        val afterDescription = image.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        check(afterDescription == beforeDescription) {
            "Viewer transform changed during recomposition: before=$beforeDescription after=$afterDescription"
        }
    }

    @Test
    fun openingSecondImageNeverDrawsTheFirstViewerImage() = assertOpeningSecondImage(addEarlierImage = false)

    @Test
    fun openingByIdentityNeverDrawsAStaleIndexAfterSnapshotChanges() = assertOpeningSecondImage(addEarlierImage = true)

    private fun assertOpeningSecondImage(addEarlierImage: Boolean) {
        val viewerDraws = java.util.Collections.synchronizedList(mutableListOf<String>())
        val viewerOpening = AtomicBoolean(false)
        val delayedStore = object : com.valoser.futacha.shared.classic.ClassicStore by store {
            override suspend fun loadThreadSnapshot(tabKey: String): ClassicThreadSnapshot? {
                if (viewerOpening.get()) kotlinx.coroutines.delay(200)
                val snapshot = store.loadThreadSnapshot(tabKey)
                // The viewer loads its own media list. An intervening snapshot
                // update can shift indexes; the tapped media identity stays 2.
                return if (viewerOpening.get() && addEarlierImage) snapshot?.copy(
                    posts = listOf(post(0, "0", "test://newly-added")) + snapshot.posts
                ) else snapshot
            }
        }
        val firstUrl = "https://example.invalid/1.jpg"
        val secondUrl = "https://example.invalid/2.jpg"
        runBlocking {
            val tabKey = compatTabKey(canonicalizeThreadUrl(threadUrl)!!.canonicalUrl)
            store.saveThreadSnapshotCountingPosts(ClassicThreadSnapshot(tabKey = tabKey, revision = 2L,
                fetchedAtEpochMillis = 2L, posts = listOf(
                    post(0, "1", firstUrl).copy(thumbnailUrl = "test://thumb/1"),
                    post(1, "2", secondUrl).copy(thumbnailUrl = "test://thumb/2")
                )))
        }
        val interceptor = Interceptor { chain ->
            val url = chain.request.data.toString()
            if (url == firstUrl || url == secondUrl) return@Interceptor chain.proceed()
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(if (url == firstUrl) android.graphics.Color.RED else android.graphics.Color.BLUE)
            }.asImage()
            SuccessResult(image = bitmap, request = chain.request, dataSource = DataSource.MEMORY)
        }
        testImageLoader = ImageLoader.Builder(context).components { add(interceptor) }.build()
        listOf(firstUrl, secondUrl).forEach { url ->
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(if (url == firstUrl) android.graphics.Color.RED else android.graphics.Color.BLUE)
            }.asImage()
            val image = object : coil3.Image by bitmap {
                override fun draw(canvas: android.graphics.Canvas) {
                    // Record actual painting, not prefetch requests for adjacent pages.
                    if (!canvas.clipBounds.isEmpty) viewerDraws.add(url)
                    bitmap.draw(canvas)
                }
            }
            testImageLoader!!.memoryCache!![coil3.memory.MemoryCache.Key(url)] = coil3.memory.MemoryCache.Value(image)
        }
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(store = delayedStore, repository = null, imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl, onExitApplication = {})
            }
        }
        // The thread body is read from the store off the main thread, which the Compose
        // idling check does not wait for. Wait for the thumbnail before the precondition.
        rule.waitUntil(10_000) {
            runCatching { rule.onNodeWithContentDescription("No.2の画像").assertIsDisplayed() }.isSuccess
        }
        rule.onNodeWithContentDescription("No.2の画像").assertIsDisplayed()
        viewerDraws.clear()
        viewerOpening.set(true)
        rule.onNodeWithContentDescription("No.2の画像").performClick()
        waitForViewerCounter(if (addEarlierImage) "3/3" else "2/2")
        rule.waitUntil(10_000) { viewerDraws.isNotEmpty() }
        check(viewerDraws.toList().all { it == secondUrl }) {
            "Opening image 2 painted a different image first: ${viewerDraws.toList()}"
        }
    }

    @Test
    fun viewerSwipeMovesToNextAndPreviousImage() {
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(
                    store = store,
                    repository = null,
                    initialThreadDeepLink = threadUrl,
                    onExitApplication = {}
                )
            }
        }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription("No.1の画像")
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }

        rule.onNodeWithContentDescription("No.1の画像").performClick()
        waitForViewerCounter("1/2")
        rule.onNodeWithContentDescription("No.1の画像").performTouchInput { swipeLeft() }
        waitForViewerCounter("2/2")
        // The pager pages (owner 2026-12-09); a swipe from the left 24dp is the tab drawer's edge swipe, so start inside.
        rule.onNodeWithContentDescription("No.2の画像").performTouchInput { swipeRight(startX = left + width * 0.1f) }
        waitForViewerCounter("1/2")
    }

    @Test
    fun viewerPageFollowsASlowDragAndTheSwipeToCloseStillWorks() {
        // Owner 2026-12-09 (C1c): the pager's own drag turns the page once released past a fifth of it; the default
        // double tap still cycles fit / width / original without zooming; a vertical swipe closes the viewer.
        testImageLoader = solidImageLoader()
        rule.setContent {
            MaterialTheme {
                ToshiakiApp(store = store, repository = null, imageLoader = testImageLoader,
                    initialThreadDeepLink = threadUrl, onExitApplication = {})
            }
        }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithContentDescription("No.1の画像").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        rule.onNodeWithContentDescription("No.1の画像").performClick()
        waitForViewerCounter("1/2")
        rule.onNodeWithTag("compat-viewer-image-page").performTouchInput {
            down(center)
            repeat(24) { moveBy(Offset(-width * 0.3f / 24, 0f), delayMillis = 50) }
            up()
        }
        waitForViewerCounter("2/2")
        val image = rule.onNodeWithContentDescription("No.2の画像")
        image.performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        image.assert(hasStateDescription("拡大率 100% 位置 0,0"))
        image.performTouchInput { swipeUp() }
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText("2/2").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
    }

    /** Every viewer request gets a 256x256 picture, so Telephoto has something to zoom. */
    private fun solidImageLoader(): ImageLoader = ImageLoader.Builder(context).components {
        add(Interceptor { chain ->
            SuccessResult(
                image = bitmap(android.graphics.Color.GREEN, 256, 256).asImage(),
                request = chain.request,
                dataSource = DataSource.MEMORY
            )
        })
    }.build()

    private fun waitForViewerCounter(counter: String) {
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText(counter)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
        rule.onNodeWithText(counter).assertIsDisplayed()
    }

    private fun post(position: Int, postNo: String, imageUrl: String) = ClassicPostSnapshot(
        position = position,
        postNo = postNo,
        timestamp = "26/08/05(水)22:00:00",
        messageHtml = "image $postNo",
        imageUrl = imageUrl,
        thumbnailUrl = imageUrl
    )

    private fun postWithThumbnail(
        position: Int,
        postNo: String,
        imageUrl: String,
        thumbnailUrl: String
    ) = ClassicPostSnapshot(
        position = position,
        postNo = postNo,
        timestamp = "26/08/05(水)22:00:00",
        messageHtml = "image $postNo",
        imageUrl = imageUrl,
        thumbnailUrl = thumbnailUrl
    )

    private fun bitmap(color: Int, width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
        }

    private class GatedViewerImageInterceptor(
        private val sourceUrl: String,
        private val thumbnailUrl: String
    ) : Interceptor {
        @Volatile
        var sourceStarted: Boolean = false
            private set

        @Volatile
        var sourceSize: Size? = null
            private set

        val releaseSource = CompletableDeferred<Unit>()

        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            return when (chain.request.data.toString()) {
                sourceUrl -> {
                    sourceStarted = true
                    sourceSize = chain.size
                    releaseSource.await()
                    SuccessResult(
                        image = bitmap(android.graphics.Color.YELLOW, 256, 256).asImage(),
                        request = chain.request,
                        dataSource = DataSource.MEMORY
                    )
                }

                thumbnailUrl -> SuccessResult(
                    image = bitmap(android.graphics.Color.DKGRAY, 8, 8).asImage(),
                    request = chain.request,
                    dataSource = DataSource.MEMORY
                )

                else -> chain.proceed()
            }
        }

        private fun bitmap(color: Int, width: Int, height: Int): Bitmap =
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(color)
            }
    }
}
