package com.valoser.futacha.shared.ui.aimoge

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.util.createFileSystem
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.ui.board.mix.MixModePolicy
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.network.aimoge.AimogeArchiveStorage
import com.valoser.futacha.shared.network.aimoge.AimogeSharedClient
import com.valoser.futacha.shared.network.aimoge.aimogeArchiveStorageLabel
import com.valoser.futacha.shared.network.aimoge.parseAimogeArchiveMix
import com.valoser.futacha.shared.network.aimoge.parseAimogeCatalogMix
import com.valoser.futacha.shared.network.aimoge.parseAimogeSearchMix
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.ui.InAppThreadLinks
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.privacy.PrivacyModeHost
import com.valoser.futacha.shared.ui.screenshot.ScreenFixtures
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 「板をまとめて見る」: the registered あいもげ boards read as one, and never a board that is not registered. */
@RunWith(RobolectricTestRunner::class)
class AimogeMixDialogTest {
    @get:Rule val never = NeverCalled()
    @get:Rule val compose = createComposeRule()

    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var failing = false
    private fun id(n: Int) = "01a1ec77-e5c3-77af-aa69-" + n.toString().padStart(12, '0')
    private val aimgAndCat = listOf(AimogeRegisteredBoard("aimg", "二次元裏"), AimogeRegisteredBoard("cat", "ねこ"))

    private fun thread(n: Int, board: String, text: String, tags: String = "[]") =
        """{"id":"${id(n)}","b":"$board","opPost":{"id":"p$n","threadId":"${id(n)}","seq":0,"status":"public","body":"$text"},"replyCount":$n,"tags":$tags}"""
    private fun post(n: Int, board: String, text: String, status: String = "public") =
        """{"id":"p$n","threadId":"${id(n)}","b":"$board","seq":$n,"status":"$status","body":"$text"}"""
    private fun archived(n: Int, board: String, text: String) =
        """{"threadId":"${id(n)}","b":"$board","opExcerpt":"$text","replyCount":3,"archivedAt":"2026-12-27T15:17:52Z","expiresAt":"2027-01-27T15:17:52Z","isPermanent":false}"""

    @BeforeTest fun on() {
        AimogeAvailability.sitesEnabled = true
        AimogeSharedClient.resetForTest {
            FakeHttp(HttpStack.OkHttp) { request ->
                val address = URLDecoder.decode(request.url.substringAfter("api.nijiurachan.net"), "UTF-8")
                asked += address
                if (failing) respond("""{"error":{"code":"DOWN","message":"休み"}}""", 503) else respond(when (request.encodedPath) {
                    "/catalog-mix" -> if ("page=1" in address)
                        """{"threads":[${thread(1, "aimg", "一つ目")},${thread(2, "cat", "二つ目")}],"pagination":{"page":1,"hasNextPage":true}}"""
                    else """{"threads":[${thread(2, "cat", "二つ目")},${thread(3, "cat", "三つ目")}],"pagination":{"page":2,"hasNextPage":false}}"""
                    "/search-mix" -> """{"posts":[${post(4, "cat", "見つけた言葉")}]}"""
                    else -> """{"threads":[${archived(5, "aimg", "落ちたスレ")}],"pagination":{"page":1,"totalPages":1},"storage":{"usedBytes":140147039969,"limitBytes":5368709120000}}"""
                }, 200)
            }.http
        }
    }

    @AfterTest fun off() {
        AimogeAvailability.sitesEnabled = false
        AimogeSharedClient.resetForTest()
        InAppThreadLinks.pending.value?.let(InAppThreadLinks::consume)
    }

    private var opened = 0
    private fun show(boards: List<AimogeRegisteredBoard> = aimgAndCat, ng: AimogeMixNg? = null) {
        val loader = ScreenFixtures.imageLoader()
        val registered = flowOf(boards)
        compose.setContent { WithTestLastingWork { MaterialTheme {
            CompositionLocalProvider(LocalAimogeRegisteredBoards provides registered, LocalFutachaImageLoader provides loader, LocalAimogeMixNg provides ng) {
                AimogeMixDialog(onDismiss = {}, onOpened = { opened++ }, newSeed = { 77 })
            }
        } } }
    }
    private fun waitFor(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun list() = compose.onNodeWithTag("aimoge-mix-list")
    /** The window is one list, the controls too: what is pressed is brought into it first. */
    private fun press(tag: String) { list().performScrollToNode(hasTestTag(tag)); compose.onNodeWithTag(tag).performClick() }
    private fun waitForRow(text: String) = compose.waitUntil(10_000) {
        runCatching { list().performScrollToNode(hasText(text, substring = true)) }.isSuccess
    }

    @Test fun theLiveThreadsAreReadPageByPageAndOneOpensInTheApp() {
        show()
        waitForRow("一つ目")
        press("aimoge-mix-more")
        waitForRow("三つ目")
        compose.onAllNodesWithTag("aimoge-mix-row-${id(2)}").assertCountEquals(1)
        assertEquals(listOf(1, 2).map { "/catalog-mix?sort=bump&page=$it&limit=50&b=aimg,cat" }, asked.toList())
        press("aimoge-mix-row-${id(3)}")
        assertEquals("https://nijiurachan.net/b/cat/thread/${id(3)}", InAppThreadLinks.pending.value)
        assertEquals(1, opened)
    }

    @Test fun aBoardLeftOutIsNotAskedForAndNoBoardAsksForNothing() {
        show()
        waitForRow("一つ目"); asked.clear()
        press("aimoge-mix-board-aimg")
        compose.waitUntil(10_000) { asked.isNotEmpty() }
        assertEquals(listOf("/catalog-mix?sort=bump&page=1&limit=50&b=cat"), asked.toList())
        press("aimoge-mix-board-cat")
        waitFor("板を1つ以上選んでください")
        assertEquals(1, asked.size, "without b the site answers with every board it has")
    }

    @Test fun thePagesOfOneRandomOrderShareItsSeed() {
        show()
        waitForRow("一つ目"); asked.clear()
        list().performScrollToNode(hasTestTag("aimoge-mix-sort-RANDOM"))
        compose.onNodeWithTag("aimoge-mix-sort-RANDOM").performScrollTo().performClick()
        compose.waitUntil(10_000) { asked.size == 1 }
        waitForRow("一つ目")
        press("aimoge-mix-more")
        waitForRow("三つ目")
        assertEquals(listOf(1, 2).map { "/catalog-mix?sort=random&page=$it&limit=50&b=aimg,cat&seed=77" }, asked.toList())
    }

    @Test fun wordsAreSearchedWhenAskedAndTheArchiveTellsItsRoom() {
        show()
        waitForRow("一つ目"); asked.clear()
        press("aimoge-mix-tab-SEARCH")
        compose.onNodeWithTag("aimoge-mix-search").assertIsNotEnabled()
        compose.onNodeWithTag("aimoge-mix-words").performTextInput(" 猫 a&b ")
        press("aimoge-mix-op-only")
        compose.waitForIdle()
        assertEquals(emptyList(), asked.toList(), "typing asks nothing")
        press("aimoge-mix-search")
        waitForRow("見つけた言葉"); waitForRow("No.4")
        assertEquals(listOf("/search-mix?q=猫 a&b&scope=op&b=aimg,cat"), asked.toList())
        press("aimoge-mix-tab-ARCHIVE")
        waitForRow("過去ログの容量：140.1GB / 5.4TB（2.6%）")
        assertEquals("/archive-mix?page=1&limit=50&b=aimg,cat&q=猫 a&b&scope=op", asked.last())
        press("aimoge-mix-row-${id(5)}")
        compose.onNodeWithTag("aimoge-mix-html").assertExists()
        compose.onNodeWithTag("aimoge-mix-pictures").assertExists()
        assertNull(InAppThreadLinks.pending.value, "an archived thread asks what to do first")
        compose.onNodeWithTag("aimoge-mix-open").performClick()
        assertEquals("https://nijiurachan.net/b/aimg/thread/${id(5)}", InAppThreadLinks.pending.value)
    }

    @Test fun aFailureIsToldAndReadAgain() {
        failing = true
        show()
        waitForRow("再読み込み")
        failing = false
        compose.onNodeWithText("再読み込み").performClick()
        waitForRow("一つ目")
    }

    @Test fun withoutAnAimogeBoardNothingIsAskedFor() {
        show(emptyList())
        waitFor("あいもげの板を登録すると使えます。")
        assertEquals(emptyList(), asked.toList())
    }

    @Test fun theRegisteredBoardsAreAimogesOnly() = assertEquals(
        listOf(AimogeRegisteredBoard("aimg", "二次元裏"), AimogeRegisteredBoard("cat", "cat")),
        aimogeRegisteredBoards(listOf("https://nijiurachan.net/b/aimg/" to "二次元裏", "https://may.2chan.net/b/" to "ふたば", "https://nijiurachan.net/b/cat/" to "",
            "https://nijiurachan.net/b/aimg/" to "重なり", "https://board.futakuro.com/may/" to "ふたボード"))
    )

    private fun ngStore(rules: Flow<List<ClassicNgRule>>): ClassicStore = object : ClassicStore by (java.lang.reflect.Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(ClassicStore::class.java)
    ) { _, method, _ -> never("the store by the window: ${method.name}") } as ClassicStore) {
        override val ngRules = rules
        override val preferences = flowOf(emptyMap<String, String>())
    }
    private fun word(word: String) = ClassicNgRule("r$word", ClassicNgKind.CATALOG_IGNORE, "*", word, 0L)

    @Test fun whatTheNgHidesIsNeverShownAndIsCounted() {
        val rules = MutableStateFlow<List<ClassicNgRule>?>(null)
        show(ng = AimogeMixNg(ngStore(rules.filterNotNull()), stateStore = null, MixModePolicy.COMPAT))
        compose.waitUntil(10_000) { asked.isNotEmpty() }
        compose.waitForIdle()
        // The rows are there, the NG is not: nothing is shown yet.
        compose.onAllNodesWithTag("aimoge-mix-row-${id(1)}").assertCountEquals(0)
        rules.value = listOf(word("二つ"))
        waitForRow("一つ目")
        compose.onAllNodesWithTag("aimoge-mix-row-${id(2)}").assertCountEquals(0)
        waitForRow("NGで隠しています：1件")
        // A rule added meanwhile counts for the rows on screen too.
        rules.value = listOf(word("二つ"), word("一つ"))
        waitForRow("NGで隠しています：2件")
        compose.onAllNodesWithTag("aimoge-mix-row-${id(1)}").assertCountEquals(0)
        press("aimoge-mix-more")
        waitForRow("三つ目")
        press("aimoge-mix-tab-ARCHIVE")
        waitForRow("落ちたスレ")
        rules.value = listOf(word("落ちた"))
        waitForRow("NGで隠しています：1件")
        compose.onAllNodesWithTag("aimoge-mix-row-${id(5)}").assertCountEquals(0)
    }

    @Test fun everyModesRootTellsTheRegisteredBoards() {
        val base = androidCompatibilityStore(createFileSystem(ApplicationProvider.getApplicationContext<Context>()))
        val store = object : ClassicStore by base {
            override val boards = flowOf(listOf(
                ClassicBoard("b1", "二次元裏", "https://nijiurachan.net/b/aimg/", "https://nijiurachan.net/b/aimg/", 0),
                ClassicBoard("b2", "may", "https://may.2chan.net/b/", "https://may.2chan.net/b/futaba.php", 1)
            ))
        }
        var told: List<AimogeRegisteredBoard>? = null
        compose.setContent { WithTestLastingWork {
            PrivacyModeHost(store, stateStore = null, compatibilityMode = true, ngPolicy = com.valoser.futacha.shared.ui.board.mix.MixModePolicy.COMPAT) {
                val flow = checkNotNull(LocalAimogeRegisteredBoards.current)
                LaunchedEffect(flow) { flow.collect { told = it } }
                assertEquals(MixModePolicy.COMPAT, checkNotNull(LocalAimogeMixNg.current).policy)
            }
        } }
        compose.waitUntil(10_000) { told?.isNotEmpty() == true }
        assertEquals(listOf(AimogeRegisteredBoard("aimg", "二次元裏")), told)
    }

    @Test fun whatWasNotAskedForOrIsNotPublicIsLeftOut() {
        val boards = setOf("aimg", "cat")
        val r18 = """[{"name":"R18","source":"user"}]"""
        assertEquals(listOf("[R18] a"), parseAimogeCatalogMix("""{"threads":[${thread(1, "aimg", "a", r18)},${thread(2, "elsewhere", "b")},{"id":"x","b":"cat"},{}]}""", boards).rows.map { it.text })
        assertEquals(listOf("c"), parseAimogeSearchMix("""{"posts":[${post(1, "cat", "c")},${post(2, "cat", "d", "deleted")},${post(3, "elsewhere", "e")}]}""", boards).rows.map { it.text })
        val hidden = parseAimogeSearchMix("""{"posts":[${post(1, "cat", "\\uE000\\uE101かくれた\\uE001")}]}""", boards).rows.single().text
        assertTrue(hidden.none { it in '\uE000'..'\uF8FF' }, hidden)
        val page = parseAimogeArchiveMix("""{"threads":[${archived(1, "aimg", "f")},${archived(1, "aimg", "f")},${archived(2, "elsewhere", "g")}],"pagination":{"page":1,"totalPages":3}}""", boards)
        assertEquals(listOf("f"), page.rows.map { it.text }); assertTrue(page.hasNext)
        assertEquals("https://api.nijiurachan.net/archive/aimg/threads/${id(1)}/snapshot.html", page.rows.single().htmlUrl)
        assertEquals("https://api.nijiurachan.net/archive/aimg/threads/${id(1)}/images.zip", page.rows.single().picturesUrl)
    }

    @Test fun theRoomIsToldInTheUnitItFits() {
        fun label(used: Long?, limit: Long?) = aimogeArchiveStorageLabel(AimogeArchiveStorage(used, limit)).removePrefix("過去ログの容量")
        assertEquals("は分かりません", aimogeArchiveStorageLabel(null).removePrefix("過去ログの容量"))
        assertEquals("は分かりません", label(-1, 10)); assertEquals("：0B / 1.0KB（0.0%）", label(0, 1000)); assertEquals("：999B", label(999, 0))
        assertEquals("：1.0MB / 1.0GB（0.1%）", label(999_999, 1_000_000_000)); assertEquals("：1500.0TB", label(1_500_000_000_000_000, null))
    }
}
