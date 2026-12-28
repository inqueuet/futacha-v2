package com.valoser.futacha.shared.ui.aimoge

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import com.valoser.futacha.shared.classic.toCompatPostSnapshot
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.aimoge.AIMOGE_AI_SUMMARY_LABEL
import com.valoser.futacha.shared.network.aimoge.AIMOGE_CHESS_LABEL
import com.valoser.futacha.shared.network.aimoge.AimogeAiTextDto
import com.valoser.futacha.shared.network.aimoge.AimogeChessPosition
import com.valoser.futacha.shared.network.aimoge.AimogeNotices
import com.valoser.futacha.shared.network.aimoge.AimogePage
import com.valoser.futacha.shared.network.aimoge.AimogePages
import com.valoser.futacha.shared.network.aimoge.AimogePollDto
import com.valoser.futacha.shared.network.aimoge.AimogePollLinks
import com.valoser.futacha.shared.network.aimoge.AimogePollOptionDto
import com.valoser.futacha.shared.network.aimoge.AimogePostDto
import com.valoser.futacha.shared.network.aimoge.AimogeThreadDto
import com.valoser.futacha.shared.network.aimoge.aimogeThreadPage
import com.valoser.futacha.shared.network.aimoge.handleAimogeInternalLink
import com.valoser.futacha.shared.network.aimoge.toPost
import com.valoser.futacha.shared.repo.mock.FakeBoardRepository
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.board.thread.ThreadPostCard
import com.valoser.futacha.shared.ui.ftutter.FtutterBrightness
import com.valoser.futacha.shared.ui.ftutter.FtutterTheme
import com.valoser.futacha.shared.ui.ftutter.FtutterThreadRef
import com.valoser.futacha.shared.ui.ftutter.FtutterThreadScreen
import com.valoser.futacha.shared.ui.ftutter.parseFtutterDesign
import com.valoser.futacha.shared.ui.futaber.FutaberPostRow
import com.valoser.futacha.shared.ui.futaber.FutaberTheme
import com.valoser.futacha.shared.ui.futaber.FutaberThemeMode
import com.valoser.futacha.shared.ui.image.LocalFutachaCatalogImageLoader
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPostRow
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiProfileTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 「選択肢を押すと回答できます」 is written in the body every mode shows, so every mode makes each option a link that
 * answers the poll. ふたばー風 showed the words and no link. The labels are plain, one that looks like an address, and one
 * with characters a body escapes: each answers with its own id.
 */
@RunWith(RobolectricTestRunner::class)
class AimogePollInEveryModeTest {
    @get:Rule val compose = createComposeRule()

    private val postId = "01a1ec77-ee54-71eb-8e6a-2424a485556b"
    private val options = listOf("one" to "選択肢A", "two" to "https://example.invalid/option", "three" to "<b> & \"c\"")
    private val post = AimogePostDto(
        id = postId, body = "アンケートの本文\n・選択肢A", poll = AimogePollDto(options = options.map { (id, label) -> AimogePollOptionDto(id, label) })
    ).toPost(0)
    private val answered = CopyOnWriteArrayList<Pair<String, String>>()
    private val handler: suspend (String, String) -> String = { id, option -> answered += id to option; "" }
    private val loader = ImageLoader.Builder(ApplicationProvider.getApplicationContext()).build()

    /** The first post of a chess thread the site has a summary of: a poll, then the two lines that open a page. */
    private val withPages = AimogePostDto(
        id = postId, body = "AIによる要約\n!chess", chessEnabled = true, poll = AimogePollDto(options = options.map { (id, label) -> AimogePollOptionDto(id, label) })
    ).let { op ->
        aimogeThreadPage(AimogeThreadDto(id = postId, aiSummary = AimogeAiTextDto("要約")), listOf(op), 0, "aimg").posts.single()
    }
    private val pages = listOf(AIMOGE_CHESS_LABEL to AimogePage.Chess(AimogeChessPosition.START.squares, true), AIMOGE_AI_SUMMARY_LABEL to AimogePage.AiSummary("aimg", postId))

    @BeforeTest fun on() = AimogePollLinks.register(handler)

    @AfterTest fun off() {
        AimogePollLinks.unregister(handler)
        AimogeNotices.closeAll()
        AimogePages.open.value?.let(AimogePages::close)
        loader.shutdown()
    }

    private val open: (String) -> Unit = { handleAimogeInternalLink(it) }

    /** Presses every link standing on an option's line of the poll, in the order shown. */
    private fun everyLinkWorks(post: Post, content: @Composable (Post) -> Unit) {
        compose.setContent { WithTestLastingWork { CompositionLocalProvider(
            LocalFutachaImageLoader provides loader, LocalFutachaCatalogImageLoader provides loader
        ) { content(post) } } }
        val shown = hasText(options[1].second, substring = true)
        compose.waitUntil(10_000) { compose.onAllNodes(shown, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        options.forEach { (id, label) ->
            // The last text with the label: the body itself says 「・選択肢A」 too, and that line is no option.
            val texts = compose.onAllNodes(hasText("・$label", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                .flatMap { it.config[SemanticsProperties.Text] }
            val text: AnnotatedString = texts.last()
            val start = text.text.lastIndexOf("・$label") + 1
            val links = text.getLinkAnnotations(start, start + label.length)
            assertEquals(listOf(start to start + label.length), links.map { it.start to it.end }, "the option $label is one link")
            val link = links.single().item as LinkAnnotation.Clickable
            compose.runOnIdle { link.linkInteractionListener!!.onClick(link) }
            compose.waitUntil(5_000) { answered.isNotEmpty() }
            assertEquals(listOf(postId to id), answered.toList(), "pressing $label")
            answered.clear()
        }
        if (post === withPages) for ((label, page) in pages) {
            val text: AnnotatedString = compose.onAllNodes(hasText(label, substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                .flatMap { it.config[SemanticsProperties.Text] }.last()
            val start = text.text.lastIndexOf(label)
            val links = text.getLinkAnnotations(start, start + label.length)
            assertEquals(listOf(start to start + label.length), links.map { it.start to it.end }, "$label is one link")
            val link = links.single().item as LinkAnnotation.Clickable
            compose.runOnIdle { link.linkInteractionListener!!.onClick(link) }
            compose.waitUntil(5_000) { AimogePages.open.value != null }
            assertEquals(page, AimogePages.open.value, label)
            AimogePages.close(page)
        }
    }

    @Test fun thePagesOfAPostOpenInFutacha() = everyLinkWorks(withPages, futachaCard)
    @Test fun thePagesOfAPostOpenInToshiaki() = everyLinkWorks(withPages, toshiakiRow)
    @Test fun thePagesOfAPostOpenInFutaber() = everyLinkWorks(withPages, futaberRow)
    @Test fun thePagesOfAPostOpenInFtutter() = everyLinkWorks(withPages, ftutterScreen)

    @Test fun futacha() = everyLinkWorks(post, futachaCard)
    @Test fun toshiaki() = everyLinkWorks(post, toshiakiRow)
    @Test fun futaber() = everyLinkWorks(post, futaberRow)
    @Test fun ftutter() = everyLinkWorks(post, ftutterScreen)

    private val futachaCard: @Composable (Post) -> Unit = {
        MaterialTheme {
            ThreadPostCard(post = it, isOp = true, posterIdLabel = null, posterIdValue = null, saidaneLabelOverride = null,
                onQuoteClick = {}, onUrlClick = open, onLongPress = {})
        }
    }

    private val toshiakiRow: @Composable (Post) -> Unit = {
        MaterialTheme { ToshiakiProfileTheme(null) {
            ToshiakiPostRow(it.toCompatPostSnapshot(0), fontSize = 16, thumbnailSize = 64, privacyAlpha = 1f, onUrlClick = open)
        } }
    }

    private val futaberRow: @Composable (Post) -> Unit = {
        FutaberTheme(FutaberThemeMode.Light) { Column(Modifier.fillMaxSize()) { FutaberPostRow(0, it, null, 0, { _, _ -> }, {}) } }
    }

    private val ftutterScreen: @Composable (Post) -> Unit = {
        val board = BoardSummary("aimoge-aimg", "あいもげ", "", "https://nijiurachan.net/b/aimg/", "")
        val thread = "01a1ec77-e5c3-77af-aa69-5c17dac1aad4"
        FtutterTheme(null, FtutterBrightness.LIGHT) {
            FtutterThreadScreen(
                board, FtutterThreadRef(board.id, thread, "テスト"), FakeBoardRepository(), null,
                emptyMap(), parseFtutterDesign(emptyMap()), null, emptySet(), 0,
                { _, _ -> }, {}, {}, {}, { _, _, _, _ -> }, {}, {}, {}, {},
                initialPage = ThreadPage(thread, null, null, null, listOf(it)), refreshOnOpen = false
            )
        }
    }
}
