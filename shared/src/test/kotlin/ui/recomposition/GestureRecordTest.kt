package com.valoser.futacha.shared.ui.recomposition

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.longClick
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.model.CatalogFetchSettings
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPageContent
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiApp
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import com.valoser.futacha.shared.util.JvmFileSystem
import org.junit.After
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 14 stage 1 (design 3-2, "ジェスチャーの記録"): fixed finger movements on the screens of としあき(仮), ふたったー風 and
 * ふたばー風, with what they did written as text and compared with `src/test/recompositions/<mode>-gestures.txt`. Still pictures do not show these
 * differences; stage 2 (library versions) and 7-5 (one pull-refresh part) are checked against this record.
 *
 * Recorded: how far a pull must go before the catalog and the thread refresh (top and bottom), where a fling and a slow
 * drag on the thread stop, whether a swipe from the left edge opens the drawer, and what a long press on a post's body
 * and header opens; in としあき(仮)'s viewer, which page a long and a short swipe turn to, and whether a swipe still
 * turns the page after a double tap and after a pinch (zoomed, it pans instead). Robolectric runs Compose's own gesture code with its test clock, so the same movement gives the
 * same result each run. `-Pfutacha.recompositions=record` writes the file again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class GestureRecordTest {
    private val compose = createComposeRule()

    /**
     * One more attempt, only for Compose's "Detected multithreaded access to SnapshotStateObserver" under Robolectric
     * (1 run in 8, 2026-12-09, raised inside waitForIdle by a layer update, never by a gesture's result). Any other
     * failure, and a gesture that did something else, fail at once. The retry is printed.
     */
    private val retryComposeThreading = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                try {
                    base.evaluate()
                } catch (failure: IllegalArgumentException) {
                    if (failure.message?.startsWith("Detected multithreaded access to SnapshotStateObserver") != true) throw failure
                    println("GESTURES|RETRIED after: ${failure.message}")
                    base.evaluate()
                }
            }
        }
    }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(retryComposeThreading).around(compose)

    // Made by each attempt and closed after it (@After runs inside the rules, so a retry starts clean).
    private lateinit var root: File
    private lateinit var store: com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
    private val catalogLoads = AtomicInteger()
    private val threadLoads = AtomicInteger()
    /** Each line is also printed as it comes, so a run that stops half way shows how far it got. */
    private val out = object : ArrayList<String>() {
        override fun add(element: String): Boolean = super.add(element).also { println("GESTURES|$element") }
    }

    @After fun cleanup() {
        if (!::store.isInitialized) return
        compose.waitForIdle()
        store.close()
        root.deleteRecursively()
    }

    private val catalog: List<CatalogItem> = (0 until 60).map { index ->
        val id = (5000 + index).toString()
        CatalogItem(id, "https://may.2chan.net/b/res/$id.htm", "見本のスレ $index ${"長め".repeat(index % 5)}", null, null, replyCount = index)
    }

    private fun thread(threadId: String): ThreadPage {
        val base = threadId.toLong() * 1000
        return ThreadPage(
            threadId = threadId, boardTitle = null, expiresAtLabel = "12:34頃消えます", deletedNotice = null,
            posts = (0 until 120).map { index ->
                val html = when {
                    index == 4 -> "&gt;見本の返信 1"
                    index % 3 == 0 -> "見本の返信 $index<br>二行目<br>三行目"
                    else -> "見本の返信 $index"
                }
                Post(
                    id = "${base + index}", order = index, author = "としあき", subject = if (index == 0) "無念" else null,
                    timestamp = "26/12/09(水)12:00:${(index % 60).toString().padStart(2, '0')}", messageHtml = html,
                    imageUrl = null, thumbnailUrl = null
                )
            }
        )
    }

    private val repository: BoardRepository = object : BoardRepository by FakeBoardRepository() {
        override suspend fun getCatalogPageWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings) =
            CatalogPageContent(catalog).also { catalogLoads.incrementAndGet() }
        override suspend fun getCatalogPage(board: String, mode: CatalogMode) = CatalogPageContent(catalog).also { catalogLoads.incrementAndGet() }
        override suspend fun getCatalogWithSettings(board: String, mode: CatalogMode, settings: CatalogFetchSettings) =
            catalog.also { catalogLoads.incrementAndGet() }
        override suspend fun getThreadContent(board: String, threadId: String) = ThreadPageContent(thread(threadId)).also { threadLoads.incrementAndGet() }
        override suspend fun getThreadContentByUrl(threadUrl: String) = ThreadPageContent(thread(idOf(threadUrl))).also { threadLoads.incrementAndGet() }
        override suspend fun getThreadByUrl(threadUrl: String) = thread(idOf(threadUrl)).also { threadLoads.incrementAndGet() }
        private fun idOf(url: String) = url.substringAfterLast('/').substringBefore('.')
    }

    private fun tagged(prefix: String) = SemanticsMatcher("tag $prefix*") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    private fun exists(prefix: String) = compose.onAllNodes(tagged(prefix), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(prefix: String) = compose.waitUntil(20_000) { exists(prefix) }

    private fun node(tag: String): SemanticsNode = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()

    private fun dp(value: Float) = value * compose.density.density

    /**
     * Pulls [tag]'s list by each distance (dp) at the top (down) or the bottom (up), slowly so it is no fling, and writes
     * whether that pull loaded again. Each pull waits until the load and the spring back are done.
     */
    private fun pulls(name: String, tag: String, loads: AtomicInteger, distances: List<Int>, down: Boolean) {
        distances.forEach { distance ->
            val before = loads.get()
            val bounds = node(tag).boundsInRoot
            val x = bounds.center.x
            val from = if (down) bounds.top + dp(24f) else bounds.bottom - dp(24f)
            val to = if (down) from + dp(distance.toFloat()) else from - dp(distance.toFloat())
            compose.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput {
                swipe(Offset(x - bounds.left, from - bounds.top), Offset(x - bounds.left, to - bounds.top), durationMillis = 800)
            }
            // The load runs on a background dispatcher that waitForIdle does not wait for; until it ends the screen is
            // still refreshing and ignores the next pull (ふたったー風, 1 run in 5, 2026-12-09). 300 ms of real time with
            // idles in between lets it end.
            repeat(6) { Thread.sleep(50); compose.waitForIdle() }
            out += "$name ${distance}dp: ${if (loads.get() > before) "refreshed" else "no refresh"}"
        }
    }

    private fun texts(): Set<String> = compose.onAllNodes(SemanticsMatcher("text") { it.config.contains(SemanticsProperties.Text) }, useUnmergedTree = true)
        .fetchSemanticsNodes().flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }.toSet()

    /** The texts [action] made appear, sorted, at most 12. */
    private fun appeared(action: () -> Unit): String {
        val before = texts()
        action()
        compose.waitForIdle()
        val added = (texts() - before).sorted()
        return if (added.isEmpty()) "nothing new" else added.take(12).joinToString(" / ") + if (added.size > 12) " (+${added.size - 12})" else ""
    }

    /** The first post at least half inside the thread list, and how far its top is below the list's top (dp). */
    private fun firstVisiblePost(): String {
        val list = node("compat-thread-list").boundsInRoot
        val posts = compose.onAllNodes(tagged("compat-thread-post-"), useUnmergedTree = true).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.TestTag].removePrefix("compat-thread-post-") to it.boundsInRoot }
            .filter { (_, b) -> b.bottom > list.top + b.height / 2 && b.top < list.bottom }
            .minByOrNull { (_, b) -> b.top } ?: return "none"
        return "post ${posts.first} at ${((posts.second.top - list.top) / compose.density.density).roundToInt()}dp"
    }

    @Test fun toshiaki() {
        root = Files.createTempDirectory("gesture-records").toFile()
        store = androidCompatibilityStore(JvmFileSystem(root))
        out.clear(); catalogLoads.set(0); threadLoads.set(0)
        val appState = AppStateStore(FakePlatformStateStorage())
        val boards = listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)
        kotlinx.coroutines.runBlocking {
            store.initialize(); store.importModernBoards(boards); appState.setBoards(boards); appState.setHistory(emptyList())
        }
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                MaterialTheme {
                    ToshiakiApp(store = store, repository = repository, stateStore = appState,
                        imageLoader = loader, catalogImageLoader = loader, appVersion = "test", onExitApplication = {})
                }
            }
        }}
        compose.waitUntil(20_000) { compose.onAllNodesWithText(ScreenFixtures.board.url).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(ScreenFixtures.board.url).performClick()
        waitFor("compat-catalog-item-")
        compose.waitForIdle()
        out += "catalog loads before the pulls: ${catalogLoads.get()}"
        pulls("catalog pull down", "compat-pull-refresh", catalogLoads, distances, down = true)

        compose.onAllNodes(tagged("compat-catalog-item-5000"), useUnmergedTree = true).onFirst().performClick()
        waitFor("compat-thread-post-")
        compose.waitForIdle()
        pulls("thread pull down", "compat-thread-pull-refresh", threadLoads, distances, down = true)
        out += "thread start: ${firstVisiblePost()}"
        val base = 5000L * 1000

        // A long press on a long post's body (post 3: three lines) and on its header, each closed with back when it
        // opened something. The quote's tap (post 4 quotes post 1) opens its popup on a device
        // (QuoteReplyCountInstrumentedTest) but not under Robolectric, so it is not in this record.
        fun pressOn(post: Long, name: String, gesture: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) {
            val tag = "compat-thread-post-$post"
            val opened = appeared { compose.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput(gesture) }
            val open = listOf("compat-quote-popup", "compat-post-menu").filter(::exists)
            // A toast's text comes and goes with timing (seen 2026-12-09), so texts are written only with a popup.
            out += "$name on ${post - base}: " + if (open.isEmpty()) "no popup" else "${open.joinToString()}; $opened"
            if (open.isNotEmpty()) {
                androidx.test.espresso.Espresso.pressBack()
                compose.waitForIdle()
                out += "  after back: ${listOf("compat-quote-popup", "compat-post-menu").filter(::exists).ifEmpty { listOf("closed") }.joinToString()}"
            }
            waitFor("compat-thread-list")
        }
        pressOn(base + 3, "long press on the body") { longClick(Offset(width * 0.3f, height * 0.8f)) }
        pressOn(base + 3, "long press on the header") { longClick(Offset(width * 0.3f, height * 0.12f)) }

        compose.onNodeWithTag("compat-thread-list", useUnmergedTree = true).performTouchInput {
            swipe(Offset(width / 2f, height * 0.8f), Offset(width / 2f, height * 0.3f), durationMillis = 120)
        }
        compose.waitForIdle()
        out += "thread fling up (50% in 120 ms): ${firstVisiblePost()}"
        compose.onNodeWithTag("compat-thread-list", useUnmergedTree = true).performTouchInput {
            swipe(Offset(width / 2f, height * 0.8f), Offset(width / 2f, height * 0.3f), durationMillis = 1500)
        }
        compose.waitForIdle()
        out += "thread slow drag up (50% in 1500 ms): ${firstVisiblePost()}"
        compose.onNodeWithTag("compat-thread-list", useUnmergedTree = true).performTouchInput {
            swipe(Offset(width / 2f, height * 0.3f), Offset(width / 2f, height * 0.8f), durationMillis = 120)
        }
        compose.waitForIdle()
        out += "thread fling down (50% in 120 ms): ${firstVisiblePost()}"

        // The bottom: scrolled there by the list's own scroll action, then pulled up.
        compose.onNodeWithTag("compat-thread-list", useUnmergedTree = true)
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex) { it(120) }
        compose.waitForIdle()
        out += "thread bottom: ${firstVisiblePost()}"
        pulls("thread pull up", "compat-thread-pull-refresh", threadLoads, distances, down = false)

        // A swipe from the left edge.
        compose.onNodeWithTag("compat-thread-list", useUnmergedTree = true).performTouchInput {
            swipe(Offset(1f, height / 2f), Offset(width * 0.7f, height / 2f), durationMillis = 300)
        }
        compose.waitForIdle()
        out += "edge swipe right: drawer ${if (exists("compat-drawer-tab-row-")) "open" else "not open"}"
        finish("toshiaki-gestures")
    }

    // ---- ふたったー風 and ふたばー風: their posts have no numbered tags, so a post is found by its text ----

    private val postText = Regex("""見本の返信 (\d+)""")

    /** The first post (by its "見本の返信 N" text) at least half inside [listTag], and its top below the list's (dp). */
    private fun firstVisibleByText(listTag: String): String {
        val list = node(listTag).boundsInRoot
        // Only texts inside the list: ふたばー風's title shows post 0's text above it.
        val inList = SemanticsMatcher("text") { it.config.contains(SemanticsProperties.Text) } and
            androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(listTag))
        val first = compose.onAllNodes(inList, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { node ->
                val number = node.config[SemanticsProperties.Text].firstNotNullOfOrNull { postText.find(it.text) }?.groupValues?.get(1)
                number?.let { it to node.boundsInRoot }
            }
            .filter { (_, b) -> b.bottom > list.top + b.height / 2 && b.top < list.bottom }
            .minByOrNull { (_, b) -> b.top } ?: return "none"
        return "post ${first.first} at ${((first.second.top - list.top) / compose.density.density).roundToInt()}dp"
    }

    /** Test tags on screen, without toasts and snackbars (they come and go with timing). */
    private fun tags(): Set<String> = compose.onAllNodes(SemanticsMatcher("tagged") { it.config.contains(SemanticsProperties.TestTag) }, useUnmergedTree = true)
        .fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
        .filterNot { "toast" in it || "snackbar" in it }.toSet()

    private fun windows(): Int = compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).fetchSemanticsNodes().size

    /**
     * Long-presses the text of post [index] and writes what opened: a new window (a popup or a dialog) with its texts, or
     * the test tags that appeared in the same window (ふたばー風's menu is drawn there). Toasts are left out (their text
     * comes and goes with timing). Back closes what opened.
     */
    private fun longPressPost(index: Int, listTag: String) {
        val matcher = androidx.compose.ui.test.hasText("見本の返信 $index", substring = true) and
            androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(listTag))
        val before = texts()
        val tagsBefore = tags()
        val roots = windows()
        compose.onAllNodes(matcher, useUnmergedTree = true).onFirst().performTouchInput { longClick(center) }
        compose.waitForIdle()
        val opened = windows() > roots
        val added = (texts() - before).sorted()
        val newTags = (tags() - tagsBefore).map { it.replace(Regex("""\d{4,}"""), "<n>") }.distinct().sorted()
        out += "long press on post $index: " + when {
            opened -> "a new window; " + (if (added.isEmpty()) "nothing new" else added.take(12).joinToString(" / ") + if (added.size > 12) " (+${added.size - 12})" else "")
            newTags.isNotEmpty() -> "in the same window: " + newTags.take(12).joinToString(" / ")
            else -> "nothing opened"
        }
        if (opened || newTags.isNotEmpty()) {
            androidx.test.espresso.Espresso.pressBack()
            compose.waitForIdle()
            out += "  after back: ${if (windows() > roots || (tags() - tagsBefore).isNotEmpty()) "still open" else "closed"}"
        }
        waitFor(listTag)
    }

    /** Fling up, slow drag up and fling down on [listTag], each followed by the first visible post. */
    private fun flings(listTag: String, first: () -> String) {
        compose.onNodeWithTag(listTag, useUnmergedTree = true).performTouchInput {
            swipe(Offset(width / 2f, height * 0.8f), Offset(width / 2f, height * 0.3f), durationMillis = 120)
        }
        compose.waitForIdle()
        out += "thread fling up (50% in 120 ms): ${first()}"
        compose.onNodeWithTag(listTag, useUnmergedTree = true).performTouchInput {
            swipe(Offset(width / 2f, height * 0.8f), Offset(width / 2f, height * 0.3f), durationMillis = 1500)
        }
        compose.waitForIdle()
        out += "thread slow drag up (50% in 1500 ms): ${first()}"
        compose.onNodeWithTag(listTag, useUnmergedTree = true).performTouchInput {
            swipe(Offset(width / 2f, height * 0.3f), Offset(width / 2f, height * 0.8f), durationMillis = 120)
        }
        compose.waitForIdle()
        out += "thread fling down (50% in 120 ms): ${first()}"
    }

    /** Scrolls [listTag] to its last item by its own scroll action. */
    private fun toBottom(listTag: String) {
        val rows = node(listTag).config.getOrNull(SemanticsProperties.CollectionInfo)?.rowCount ?: return
        compose.onNodeWithTag(listTag, useUnmergedTree = true)
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex) { it(rows - 1) }
        compose.waitForIdle()
    }

    private fun edgeSwipe(listTag: String, drawerTag: String) {
        compose.onNodeWithTag(listTag, useUnmergedTree = true).performTouchInput {
            swipe(Offset(1f, height / 2f), Offset(width * 0.7f, height / 2f), durationMillis = 300)
        }
        compose.waitForIdle()
        out += "edge swipe right: drawer ${if (exists(drawerTag)) "open" else "not open"}"
    }

    private val distances = listOf(40, 80, 120, 160, 200, 240, 300, 360)

    @Test fun ftutter() {
        out.clear(); catalogLoads.set(0); threadLoads.set(0)
        val appState = AppStateStore(FakePlatformStateStorage())
        val boards = listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)
        kotlinx.coroutines.runBlocking { appState.setBoards(boards); appState.setHistory(emptyList()) }
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            var preferences by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(mapOf("compat.ftutter.deleteKey" to "shot0001")) }
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                com.valoser.futacha.shared.ui.ftutter.FtutterApp(
                    data = com.valoser.futacha.shared.ui.ftutter.FtutterAppData(
                        boards = boards,
                        history = emptyList(),
                        preferences = preferences,
                        ngRules = emptyList(),
                        appVersion = "test",
                        initialThreadDeepLink = null,
                        initialBoardDeepLink = null,
                        externalNotice = null,
                    ),
                    actions = com.valoser.futacha.shared.ui.ftutter.FtutterAppActions(
                        onThreadDeepLinkConsumed = {},
                        onBoardDeepLinkConsumed = {},
                        onWatchAlertSettingChangeRequested = null,
                        onExternalNoticeShown = {},
                        onArchiveReportEnqueued = null,
                        onArchiveReportEnabledChanged = {},
                        onRefreshHistory = {},
                        savePreference = { key, value, onAnswer -> preferences = preferences + (key to value); onAnswer(com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Written) },
                        editPreference = { key, edit, onAnswer ->
                            onAnswer(edit(preferences[key])?.let { preferences = preferences + (key to it.value); com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Written } ?: com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Unchanged)
                        },
                        editPreferenceNow = { key, edit -> edit(preferences[key])?.let { preferences = preferences + (key to it.value); com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Written } ?: com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite.Unchanged },
                    ),
                    parts = com.valoser.futacha.shared.ui.ftutter.FtutterAppParts(
                        repository = repository,
                        stateStore = appState,
                        mediaServices = null,
                        autoSavedThreadRepository = null,
                        aiInbox = null,
                        mediaHost = { content -> content() },
                    ),
                )
            }
        }}
        waitFor("ftutter-board-row")
        compose.onAllNodes(tagged("ftutter-board-row"), useUnmergedTree = true).onFirst().performClick()
        waitFor("ftutter-catalog-item")
        compose.waitForIdle()
        out += "catalog loads before the pulls: ${catalogLoads.get()}"
        pulls("catalog pull down", if (exists("ftutter-catalog-grid")) "ftutter-catalog-grid" else "ftutter-catalog", catalogLoads, distances, down = true)
        compose.onAllNodes(tagged("ftutter-catalog-item"), useUnmergedTree = true).onFirst().performClick()
        waitFor("ftutter-thread-list")
        compose.waitForIdle()
        pulls("thread pull down", "ftutter-thread-list", threadLoads, distances, down = true)
        out += "thread start: ${firstVisibleByText("ftutter-thread-list")}"
        longPressPost(3, "ftutter-thread-list")
        flings("ftutter-thread-list") { firstVisibleByText("ftutter-thread-list") }
        toBottom("ftutter-thread-list")
        out += "thread bottom: ${firstVisibleByText("ftutter-thread-list")}"
        pulls("thread pull up", "ftutter-thread-list", threadLoads, distances, down = false)
        edgeSwipe("ftutter-thread-list", "ftutter-drawer")
        finish("ftutter-gestures")
    }

    @Test fun futaber() {
        root = Files.createTempDirectory("gesture-records").toFile()
        store = androidCompatibilityStore(JvmFileSystem(root))
        out.clear(); catalogLoads.set(0); threadLoads.set(0)
        val appState = AppStateStore(FakePlatformStateStorage())
        kotlinx.coroutines.runBlocking {
            store.initialize()
            appState.setBoards(listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)); appState.setHistory(emptyList())
            store.savePreferences(
                mapOf("compat.futaber.lastBoardId" to ScreenFixtures.board.id, "compat.futaber.theme" to "light", "compat.futaber.catalog.displayStyle" to "row1")
            )
        }
        val loader = ScreenFixtures.imageLoader()
        var closed = false
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val boards by appState.boards.collectAsState(emptyList())
            val prefs by store.preferences.collectAsState(emptyMap())
            val ngRules by store.ngRules.collectAsState(emptyList())
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                if (boards.isNotEmpty() && prefs["compat.futaber.lastBoardId"] != null) com.valoser.futacha.shared.ui.futaber.FutaberApp(
                    boards = boards, history = emptyList(), repository = repository, stateStore = appState,
                    preferences = prefs, ngRules = ngRules,
                    savePreference = { key, value -> if (!closed) kotlinx.coroutines.runBlocking { store.savePreference(key, value) } },
                    mediaServices = com.valoser.futacha.shared.ui.futaber.FutaberMediaServices(store, null, null, null), appVersion = "test"
                )
            }
        }}
        waitFor("futaber-catalog-item")
        compose.waitForIdle()
        out += "catalog loads before the pulls: ${catalogLoads.get()}"
        pulls("catalog pull down", if (exists("futaber-catalog-list")) "futaber-catalog-list" else "futaber-catalog-grid", catalogLoads, distances, down = true)
        compose.onAllNodes(tagged("futaber-catalog-item"), useUnmergedTree = true).onFirst().performClick()
        waitFor("futaber-thread-list")
        compose.waitForIdle()
        pulls("thread pull down", "futaber-thread-list", threadLoads, distances, down = true)
        out += "thread start: ${firstVisibleByText("futaber-thread-list")}"
        longPressPost(3, "futaber-thread-list")
        flings("futaber-thread-list") { firstVisibleByText("futaber-thread-list") }
        toBottom("futaber-thread-list")
        out += "thread bottom: ${firstVisibleByText("futaber-thread-list")}"
        pulls("thread pull up", "futaber-thread-list", threadLoads, distances, down = false)
        edgeSwipe("futaber-thread-list", "futaber-drawer")
        closed = true
        finish("futaber-gestures")
    }

    /** What tells the viewer's pages apart: the texts and descriptions on screen, without the thread's own. */
    private fun viewerState(): String {
        val described = compose.onAllNodes(SemanticsMatcher("described") {
            it.config.contains(SemanticsProperties.ContentDescription) || it.config.contains(SemanticsProperties.Text)
        }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        }
        val page = node("compat-viewer-image-page")
        return "page at ${(page.boundsInRoot.left / compose.density.density).roundToInt()}dp; " +
            // The page counter and the file name; the date line shows the clock, which changes between runs.
            described.filter { PAGE_COUNTER.matches(it) || it.endsWith(".jpg") }.distinct().sorted().joinToString(" / ")
    }

    private val PAGE_COUNTER = Regex("""\d+/\d+""")

    @Test fun toshiakiViewer() {
        root = Files.createTempDirectory("gesture-records").toFile()
        store = androidCompatibilityStore(JvmFileSystem(root))
        out.clear()
        val appState = AppStateStore(FakePlatformStateStorage())
        val boards = listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)
        kotlinx.coroutines.runBlocking {
            store.initialize(); store.importModernBoards(boards); appState.setBoards(boards); appState.setHistory(emptyList())
        }
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                MaterialTheme {
                    ToshiakiApp(store = store, repository = ScreenFixtures.repositoryWithImages, stateStore = appState,
                        imageLoader = loader, catalogImageLoader = loader, appVersion = "test", onExitApplication = {})
                }
            }
        }}
        compose.waitUntil(20_000) { compose.onAllNodesWithText(ScreenFixtures.board.url).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(ScreenFixtures.board.url).performClick()
        waitFor("compat-catalog-item-")
        compose.onAllNodes(tagged("compat-catalog-item-4100"), useUnmergedTree = true).onFirst().performClick()
        waitFor("compat-thread-thumbnail-410000-ready")
        compose.onAllNodes(SemanticsMatcher("first thumbnail") { it.config.getOrNull(SemanticsProperties.TestTag) == "compat-thread-thumbnail-410000-ready" },
            useUnmergedTree = true).onFirst().performClick()
        waitFor("compat-viewer-image-page")
        compose.waitForIdle()
        out += "viewer opened: ${viewerState()}"
        fun swipeOnPage(name: String, fromX: Float, toX: Float) {
            compose.onNodeWithTag("compat-viewer-image-page", useUnmergedTree = true).performTouchInput {
                swipe(Offset(width * fromX, height / 2f), Offset(width * toX, height / 2f), durationMillis = 200)
            }
            compose.waitForIdle()
            out += "$name: ${viewerState()}"
        }
        swipeOnPage("swipe left (60%)", 0.8f, 0.2f)
        swipeOnPage("swipe left (60%) again", 0.8f, 0.2f)
        swipeOnPage("swipe right (60%)", 0.2f, 0.8f)
        swipeOnPage("short swipe left (15%)", 0.6f, 0.45f)
        compose.onNodeWithTag("compat-viewer-image-page", useUnmergedTree = true).performTouchInput { doubleClick(center) }
        compose.waitForIdle()
        out += "double tap: ${viewerState()}"
        swipeOnPage("swipe left (60%) after the double tap", 0.8f, 0.2f)
        swipeOnPage("swipe right (60%) back", 0.2f, 0.8f)
        // Two fingers spreading from 10% to 40% of the width around the middle, then a one-finger swipe.
        compose.onNodeWithTag("compat-viewer-image-page", useUnmergedTree = true).performTouchInput {
            pinch(Offset(centerX - width * 0.05f, centerY), Offset(centerX - width * 0.2f, centerY),
                Offset(centerX + width * 0.05f, centerY), Offset(centerX + width * 0.2f, centerY), durationMillis = 400)
        }
        compose.waitForIdle()
        out += "pinch out: ${viewerState()}"
        swipeOnPage("swipe left (60%) after the pinch", 0.8f, 0.2f)
        finish("toshiaki-viewer-gestures", needsRefresh = false)
    }

    private fun finish(name: String, needsRefresh: Boolean = true) {
        if (needsRefresh) assertTrue(out.any { "refreshed" in it }, "some pull refreshed: $out")
        val text = out.joinToString("\n", postfix = "\n")
        val file = File("src/test/recompositions/$name.txt")
        if (System.getProperty("futacha.recompositions") == "record") {
            file.writeText(text)
            return
        }
        assertTrue(file.isFile, "no record yet: run with -Pfutacha.recompositions=record")
        assertEquals(file.readText(), text, "a gesture did something else ($name)")
    }
}
