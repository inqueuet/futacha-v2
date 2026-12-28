package com.valoser.futacha.shared.ui.recomposition

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.state.classicstore.RecordingCompatSql
import com.valoser.futacha.shared.classic.aimoge.FIXTURE_BOARD
import com.valoser.futacha.shared.classic.aimoge.FIXTURE_THREAD_ID
import com.valoser.futacha.shared.classic.aimoge.FutabaRequestRecorder
import com.valoser.futacha.shared.classic.aimoge.futabaFixtureResponse
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.network.HttpBoardApi
import com.valoser.futacha.shared.repo.createRemoteBoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.ui.board.FutachaSharedBoardRepository
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiApp
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import com.valoser.futacha.shared.util.JvmFileSystem
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 14 stage 1 (design 3-2, "通信と保存の記録"): としあき(仮) through the same fixed steps as [RecompositionCountTest]
 * (start, catalog, thread, back) over the real Futaba client and the real compat store. Each step's requests (as
 * [FutabaRequestRecorder] writes them, the Futaba fixtures answering) and the store's SQL statements (through
 * [RecordingCompatSql]) are compared with `src/test/recompositions/toshiaki-actions.txt`.
 *
 * Requests keep their order and number. A step's SQL is the sorted set of its distinct statements: the store's writers
 * run on several coroutines, so their order is not fixed (design 3-8: the SQL order is not relied on), and the
 * workspace's write is coalesced, so how often it lands (and its generation counter) depends on timing (one run in
 * seven, 2026-12-09). A statement that appears or goes away is still seen. Epoch millis are written as `<time>`. `-Pfutacha.recompositions=record` writes the file again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class ActionRecordTest {
    @get:Rule val compose = createComposeRule()

    private val root = Files.createTempDirectory("action-records").toFile()
    private val store = androidCompatibilityStore(JvmFileSystem(root)) { 1_762_743_700_000L }
    private val requests = FutabaRequestRecorder { request ->
        if (request.host.endsWith(".2chan.net")) futabaFixtureResponse(request) else respond("missing", 404)
    }
    private val sql = mutableListOf<String>()
    private val out = mutableListOf<String>()
    private var requestsSeen = 0

    @After fun cleanup() {
        compose.waitForIdle()
        store.close()
        requests.close()
        root.deleteRecursively()
    }

    private fun waitForTagPrefix(prefix: String) = compose.waitUntil(20_000) {
        compose.onAllNodes(SemanticsMatcher("tag $prefix*") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    /**
     * The store writes on its own dispatcher, which waitForIdle does not wait for: one run in seven put a write of one
     * step into the next (2026-12-09). A step ends when no statement or request has come for 500 ms (at most 10 s).
     */
    private fun settle() {
        var seen = -1
        var quietSince = System.nanoTime()
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            compose.waitForIdle()
            val now = synchronized(sql) { sql.size } + requests.lines.size
            if (now != seen) {
                seen = now
                quietSince = System.nanoTime()
            } else if (System.nanoTime() - quietSince >= 500_000_000L) {
                return
            }
            Thread.sleep(50)
        }
    }

    private fun step(name: String) {
        settle()
        val lines = requests.lines
        val statements = synchronized(sql) { sql.toList().also { sql.clear() } }
        out += "## $name"
        lines.drop(requestsSeen).forEach { out += "REQUEST ${normalize(it)}" }
        requestsSeen = lines.size
        statements.map { GENERATION.replace(normalize(it), "generation=<n>") }.distinct().sorted().forEach { out += "SQL $it" }
    }

    @Test fun toshiaki() {
        val appState = AppStateStore(FakePlatformStateStorage())
        val boards = listOf(ScreenFixtures.board, ScreenFixtures.secondBoard)
        kotlinx.coroutines.runBlocking {
            store.initialize(); store.importModernBoards(boards); appState.setBoards(boards); appState.setHistory(emptyList())
        }
        store.compatSqlWrapperForTest = { inner ->
            RecordingCompatSql(inner) { statement -> synchronized(sql) { sql += render(statement) } }
        }
        val delegate = createRemoteBoardRepository(HttpBoardApi(requests.http), CookieRepository(requests.cookieStorage, com.valoser.futacha.shared.repository.NoWebViewCookies))
        val repository = FutachaSharedBoardRepository(delegate, store, requests.http, entryRefreshOffered = true)
        val loader = ScreenFixtures.imageLoader()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader) {
                MaterialTheme {
                    ToshiakiApp(store = store, repository = repository, stateStore = appState,
                        imageLoader = loader, catalogImageLoader = loader, appVersion = "test", onExitApplication = {})
                }
            }
        }}
        compose.waitUntil(20_000) { compose.onAllNodesWithText(FIXTURE_BOARD).fetchSemanticsNodes().isNotEmpty() }
        step("boards")
        compose.onNodeWithText(FIXTURE_BOARD).performClick()
        waitForTagPrefix("compat-catalog-item-")
        step("catalog")
        compose.onAllNodes(SemanticsMatcher("tag compat-catalog-item-$FIXTURE_THREAD_ID") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag) == "compat-catalog-item-$FIXTURE_THREAD_ID"
        }, useUnmergedTree = true).onFirst().performClick()
        waitForTagPrefix("compat-thread-post-")
        step("thread")
        androidx.test.espresso.Espresso.pressBack()
        waitForTagPrefix("compat-catalog-item-")
        step("back")
        finish("toshiaki-actions")
    }

    private fun finish(name: String) {
        assertTrue(out.any { it.startsWith("REQUEST ") }, "the steps sent requests: $out")
        assertTrue(out.any { it.startsWith("SQL ") }, "the steps wrote or read the store: $out")
        val text = out.joinToString("\n", postfix = "\n")
        val file = File("src/test/recompositions/$name.txt")
        if (System.getProperty("futacha.recompositions") == "record") {
            file.writeText(text)
            return
        }
        assertTrue(file.isFile, "no record yet: run with -Pfutacha.recompositions=record")
        val expected = file.readText()
        if (expected != text) {
            val before = expected.lines()
            val after = text.lines()
            val gone = before.filterNot { it in after }.take(20)
            val added = after.filterNot { it in before }.take(20)
            assertEquals(expected, text, "the requests or the SQL of a step changed ($name). Gone: $gone. Added: $added")
        }
    }

    private fun render(statement: RecordingCompatSql.Statement): String = buildList {
        add(statement.method)
        add(statement.sql)
        statement.selection?.let { add("where $it") }
        statement.args?.let { add("args $it") }
        statement.columns?.let { add("columns $it") }
        statement.values?.let { values -> add("values " + values.joinToString { "${it.first}=${it.second}" }) }
        statement.conflictAlgorithm?.let { add("conflict $it") }
        if (statement.extra.isNotEmpty()) add("extra ${statement.extra}")
    }.joinToString(" | ")

    private fun normalize(text: String): String = EPOCH_MILLIS.replace(text, "<time>")

    private companion object {
        val EPOCH_MILLIS = Regex("""(?<!\d)1[5-9]\d{11}(?!\d)""")
        val GENERATION = Regex("""generation=Long:\d+""")
    }
}
