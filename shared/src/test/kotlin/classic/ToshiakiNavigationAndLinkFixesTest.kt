package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ToshiakiNavigationAndLinkFixesTest {
    // M3: Post / Gallery / Viewer return to the workspace (and so the main screen or catalog) they came from.
    @Test
    fun postBackFollowsTheThreadWorkspaceOrigin() {
        val fromMain = ClassicWorkspaceState(
            host = ClassicHost.Post("tab", ClassicThreadOrigin.MAIN),
            // The catalog of a board the user visited earlier; the thread came from the drawer.
            catalogHostBoardKey = "boardA"
        )
        val workspace = reduceCompatibilityWorkspace(fromMain, ClassicEvent.Back).state
        assertEquals(ClassicHost.ThreadWorkspace(ClassicThreadOrigin.MAIN), workspace.host)
        assertEquals(ClassicHost.Main, reduceCompatibilityWorkspace(workspace, ClassicEvent.Back).state.host)

        val fromCatalog = fromMain.copy(host = ClassicHost.Post("tab", ClassicThreadOrigin.CATALOG))
        val catalogWorkspace = reduceCompatibilityWorkspace(fromCatalog, ClassicEvent.Back).state
        assertEquals(
            ClassicHost.Catalog("boardA"),
            reduceCompatibilityWorkspace(catalogWorkspace, ClassicEvent.Back).state.host
        )
        // The default is the previous behaviour (opened from a catalog).
        assertEquals(ClassicThreadOrigin.CATALOG, ClassicHost.Post("tab").threadOrigin)
    }

    @Test
    fun galleryAndViewerBackKeepTheOriginAcrossTheChain() {
        val origin = ClassicThreadOrigin.DEEP_LINK
        val viewerFromGallery = ClassicWorkspaceState(
            host = ClassicHost.Viewer("tab", 2, ClassicViewerCaller.GALLERY, threadOrigin = origin)
        )
        val gallery = reduceCompatibilityWorkspace(viewerFromGallery, ClassicEvent.Back).state.host
        assertEquals(ClassicHost.Gallery("tab", index = 2, threadOrigin = origin), gallery)
        val workspace = reduceCompatibilityWorkspace(viewerFromGallery.copy(host = gallery), ClassicEvent.Back).state.host
        assertEquals(ClassicHost.ThreadWorkspace(origin), workspace)

        val viewerFromThread = viewerFromGallery.copy(
            host = ClassicHost.Viewer("tab", 0, ClassicViewerCaller.THREAD, threadOrigin = ClassicThreadOrigin.MAIN)
        )
        assertEquals(
            ClassicHost.ThreadWorkspace(ClassicThreadOrigin.MAIN),
            reduceCompatibilityWorkspace(viewerFromThread, ClassicEvent.Back).state.host
        )
    }

    // 三巡目: URLs end at the first non-ASCII character; balanced parentheses stay.
    @Test
    fun inlineLinkStopsAtAFullWidthSpaceSoTheExtensionCheckStillWorks() {
        val url = "https://example.test/src/123.jpg"
        assertEquals(
            listOf(ClassicInlineLink(3, 3 + url.length, url)),
            classicInlineLinks("本文 $url　これ")
        )
        assertEquals(
            listOf(ClassicInlineLink(3, 3 + url.length, url)),
            classicInlineLinks("本文（$url）です")
        )
    }

    @Test
    fun inlineLinkKeepsAWikipediaStyleParenthesisAndDropsSentencePunctuation() {
        val url = "https://ja.wikipedia.org/wiki/A_(B)"
        assertEquals(listOf(ClassicInlineLink(0, url.length, url)), classicInlineLinks("${url}。次の文"))
        assertEquals(listOf(ClassicInlineLink(0, url.length, url)), classicInlineLinks("$url."))
        // A closing parenthesis that belongs to the sentence is not part of the URL.
        val plain = "https://example.test/a"
        assertEquals(listOf(ClassicInlineLink(1, 1 + plain.length, plain)), classicInlineLinks("($plain)"))
    }

    // 低: a surrogate pair at the length limit is dropped whole.
    @Test
    fun thePairStraddlingTheLimitIsNotCutInHalf() {
        val word = "a" + "😀".repeat(12) // 25 UTF-16 units; the 10th pair starts at unit 19
        val cleaned = cleanCompatThreadReferenceWord(word, maxLength = 20)
        assertEquals(19, cleaned.length)
        assertTrue(cleaned.last().isLowSurrogate())
        assertEquals("abc", "abcdef".takeWithoutSplittingSurrogatePair(3))
        assertEquals("😀", "😀😀".takeWithoutSplittingSurrogatePair(3))
        assertEquals("😀😀", "😀😀".takeWithoutSplittingSurrogatePair(4))
        assertEquals("", "😀".takeWithoutSplittingSurrogatePair(1))
    }
}
