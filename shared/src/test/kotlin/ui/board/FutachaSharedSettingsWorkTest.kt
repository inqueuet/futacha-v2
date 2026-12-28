package com.valoser.futacha.shared.ui.board

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.height
import androidx.core.view.children
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.board.catalog.CatalogModeChoices
import com.valoser.futacha.shared.ui.board.thread.ThreadPostActionSheet
import com.valoser.futacha.shared.ui.board.thread.ThreadPostCard
import com.valoser.futacha.shared.ui.board.thread.ThreadSwipeResult
import com.valoser.futacha.shared.ui.board.thread.ThreadTopBar
import com.valoser.futacha.shared.ui.board.thread.threadPostQuotesSelf
import com.valoser.futacha.shared.ui.board.thread.threadSwipeResult
import com.valoser.futacha.shared.ui.futaber.FutaberSwipe
import com.valoser.futacha.shared.ui.privacy.LocalPrivacyMode
import com.valoser.futacha.shared.ui.privacy.PrivacyModeHost
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiPrivacyBlur
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The settings ふたちゃ shows and did nothing with (found 2026-12-26): each one changes what is on the screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-420dpi", sdk = [35])
class FutachaSharedSettingsWorkTest {
    @get:Rule val compose = createComposeRule()

    private val preferences = mutableStateOf<Map<String, String>>(emptyMap())
    private val flow = MutableStateFlow<Map<String, String>>(emptyMap())
    private val store = Proxy.newProxyInstance(ClassicStore::class.java.classLoader, arrayOf(ClassicStore::class.java)) { self, method, arguments ->
        when (method.name) {
            "getPreferences" -> flow
            "hashCode" -> 1
            "equals" -> self === arguments[0]
            "toString" -> "store"
            else -> error("Unexpected call: ${method.name}")
        }
    } as ClassicStore

    private var root: View? = null

    private fun set(path: String, key: String, value: String?) {
        val name = classicPreferenceStorageKey(path, key)
        preferences.value = if (value == null) preferences.value - name else preferences.value + (name to value)
        flow.value = preferences.value
        compose.waitForIdle()
    }

    private fun show(content: @Composable () -> Unit) {
        val features = FutachaSharedFeatures(store, preferences, null, null, null, null, "test", {})
        compose.setContent { WithTestLastingWork {
            MaterialTheme { CompositionLocalProvider(LocalFutachaSharedFeatures provides features) { content() } }
        } }
    }

    private fun post(id: String, body: String = "本文$id", quotes: List<QuoteReference> = emptyList(), deleted: Boolean = false) = Post(
        id = id, author = "としあき", subject = null, timestamp = "26/12/26(土)10:00:00", messageHtml = body,
        imageUrl = null, thumbnailUrl = null, quoteReferences = quotes, isDeleted = deleted
    )

    @Composable
    private fun Card(post: Post, own: Boolean = false, answersOwn: Boolean = false) = Box(Modifier.testTag("card-${post.id}")) { ThreadPostCard(
        post = post, isOp = false, modifier = Modifier, isSelfPost = own, quotesSelfPost = answersOwn,
        posterIdLabel = null, posterIdValue = null, saidaneLabelOverride = null, onQuoteClick = {}, onUrlClick = {}, onLongPress = {}
    ) }

    /** Whether the card draws its colour (a ripple, which Android draws in a view of its own) while it is held. */
    private fun changesWhileHeld(): Boolean {
        fun ripples(view: View): Int = (if (view.javaClass.simpleName == "RippleHostView" && view.isShown) 1 else 0) +
            ((view as? ViewGroup)?.children?.sumOf(::ripples) ?: 0)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("card-1").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(300)
        val shown = compose.runOnIdle { ripples(requireNotNull(root).rootView) }
        compose.onNodeWithTag("card-1").performTouchInput { cancel() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return shown > 0
    }

    @Test fun aHeldPostChangesColour() {
        show { root = LocalView.current; Card(post("1")) }
        assertTrue(changesWhileHeld())
    }

    @Test fun aHeldPostKeepsItsColourOnceTurnedOff() {
        set("thread", "threadPressHighlight", "OFF")
        show { root = LocalView.current; Card(post("1")) }
        assertFalse(changesWhileHeld())
    }

    @Test fun ownPostsAndAnswersToThemGetALineOnlyOnceAskedFor() {
        show { androidx.compose.foundation.layout.Column { Card(post("1"), own = true); Card(post("2"), answersOwn = true); Card(post("3")) } }
        val lines = compose.onAllNodesWithTag("futacha-own-post-line", useUnmergedTree = true)
        assertEquals(0, lines.fetchSemanticsNodes().size)
        set("thread", "threadOwnPostLine", "ON")
        assertEquals(2, lines.fetchSemanticsNodes().size)
    }

    @Test fun onlyADirectAnswerIsAnAnswerToOnesOwnPost() {
        val direct = post("5", quotes = listOf(QuoteReference(">No.1", listOf("1"))))
        val nested = post("6", quotes = listOf(QuoteReference(">>No.1", listOf("1"), isDirectReply = false)))
        assertTrue(threadPostQuotesSelf(direct, setOf("1")))
        assertFalse(threadPostQuotesSelf(nested, setOf("1")))
        assertFalse(threadPostQuotesSelf(direct, setOf("2")))
        assertFalse(threadPostQuotesSelf(direct, emptySet()))
    }

    @Test fun theAdministratorsWritingIsMarkedAndReadable() {
        show { androidx.compose.foundation.layout.Column {
            Card(post("1", "<font color=\"#ff0000\"><b>なー</b></font>", deleted = true)); Card(post("2", "なー")); Card(post("3", "消えた", deleted = true))
        } }
        assertEquals(1, compose.onAllNodesWithTag("administrator-writing-label", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(2, compose.onAllNodes(androidx.compose.ui.test.hasText("なー"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasText("消えた"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    private fun titleSize(): Float {
        val results = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithTag("futacha-thread-title", useUnmergedTree = true).fetchSemanticsNode()
        requireNotNull(node.config[SemanticsActions.GetTextLayoutResult].action)(results)
        return results.single().layoutInput.style.fontSize.value
    }

    @Test fun theThreadsTitleHasTheChosenSize() {
        val search = mutableStateOf("")
        show {
            ThreadTopBar(boardName = "板", threadTitle = "題名", replyCount = 3, statusLabel = null, isSearchActive = false, searchQueryState = search,
                currentSearchIndex = 0, totalSearchMatches = 0, onSearchQueryChange = {}, onSearchPrev = {}, onSearchNext = {}, onSearchSubmit = {},
                onSearchClose = {}, onBack = {}, onOpenHistory = {}, onSearch = {}, onMenuSettings = {})
        }
        val standard = titleSize()
        set("thread", "threadTitleFontSize", "13")
        assertEquals(13f, titleSize())
        set("thread", "threadTitleFontSize", "標準")
        assertEquals(standard, titleSize())
    }

    @Test fun thePostsMenuGrows() {
        show { ThreadPostActionSheet(post("1"), {}, {}, {}, {}, true, {}, {}) }
        fun row() = compose.onNodeWithText("レス内容を返信欄にコピー", useUnmergedTree = true).getUnclippedBoundsInRoot().height
        val standard = row()
        set("thread", "threadContextMenuScale", "200")
        assertTrue(row() >= standard * 1.8f, "$standard -> ${row()}")
    }

    @Test fun aSwipeFromTheLeftEdgeGoesBackOnlyOnceAskedFor() {
        fun result(swipe: FutaberSwipe, toCatalog: Boolean, edgeBack: Boolean) = threadSwipeResult(swipe, toCatalog, edgeBack)
        for (toCatalog in listOf(true, false)) for (edgeBack in listOf(true, false)) {
            assertEquals(when { edgeBack -> ThreadSwipeResult.BACK; toCatalog -> ThreadSwipeResult.HISTORY; else -> ThreadSwipeResult.NOTHING },
                result(FutaberSwipe.EdgeRight, toCatalog, edgeBack))
            assertEquals(if (toCatalog) ThreadSwipeResult.BACK else ThreadSwipeResult.NOTHING, result(FutaberSwipe.Right, toCatalog, edgeBack))
            assertEquals(ThreadSwipeResult.NOTHING, result(FutaberSwipe.Left, toCatalog, edgeBack))
        }
    }

    @Test fun picturesAreBlurredOnlyAsChosenAndOnlyWhereTheSettingIsShown() {
        var offered: ToshiakiPrivacyBlur? = null
        var elsewhere: ToshiakiPrivacyBlur? = null
        compose.setContent { WithTestLastingWork { MaterialTheme { androidx.compose.foundation.layout.Column {
            PrivacyModeHost(store, null, compatibilityMode = false, ngPolicy = com.valoser.futacha.shared.ui.board.mix.MixModePolicy.FUTACHA, mediaBlurOffered = true) { offered = LocalPrivacyMode.current?.mediaBlur }
            PrivacyModeHost(store, null, compatibilityMode = false, ngPolicy = com.valoser.futacha.shared.ui.board.mix.MixModePolicy.FUTACHA) { elsewhere = LocalPrivacyMode.current?.mediaBlur }
        } } } }
        compose.waitForIdle()
        assertEquals(null, offered, "never chosen: darkened alone, as before")
        for (choice in ToshiakiPrivacyBlur.entries) {
            set("thread", "commonPrivacyBlur", choice.label)
            assertEquals(choice, offered)
            assertEquals(null, elsewhere)
        }
    }

    @Test fun theOrdersOfferTheIsolatedThreadsWhereThereAreSome() {
        val open = mutableStateOf<(() -> Unit)?>(null)
        val chosen = mutableListOf<CatalogMode>()
        var opened = 0
        show { CatalogModeChoices(CatalogMode.entries.first(), { chosen += it }, open.value) }
        compose.onNodeWithTag("futacha-catalog-mode-isolated").assertDoesNotExist()
        open.value = { opened++ }
        compose.waitForIdle()
        compose.onNodeWithTag("futacha-catalog-mode-isolated").performClick()
        assertEquals(1, opened)
        assertEquals(emptyList(), chosen, "the order chosen stays")
    }
}
