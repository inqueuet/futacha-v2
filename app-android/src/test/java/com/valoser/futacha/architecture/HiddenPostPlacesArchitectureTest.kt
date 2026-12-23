package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every place that takes a post's words or pictures out of a thread, in all four modes, and how the posts the person hid
 * (NG, look-alike pictures, reports, deleted ones) are kept out of it. A new place fails here until it is written down
 * with its decision. Before, the conversation over ふたったー風's viewer showed the words of an NG'd post, としあき(仮)'s
 * gallery looked at each post alone and showed the pictures of the replies the thread hid with it, and the AI was given
 * hidden posts as the ones around the post it judged.
 */
class HiddenPostPlacesArchitectureTest {
    /** How a place keeps hidden posts out: [mark] must stand in [file] (the place itself unless named). */
    private class By(val mark: String, val file: String? = null)

    private val aPostThePersonPicked = By("")
    private val worksOnTextOnly = By("")

    /** Words: whoever turns a post's body into text to show, copy, speak or send. */
    private val words = mapOf(
        // Given to a model: only ShownPosts and the batches of the moderation, both made with WithheldPosts.
        "OnDeviceAiService.kt" to By("withheld: WithheldPosts"),
        "PostModerationSupport.kt" to By("withheld: WithheldPosts"),
        "OpenAiService.kt" to By("withheld: WithheldPosts", "OnDeviceAiService.kt"),
        "ThreadSummaryHeuristicSupport.kt" to By("withheld: WithheldPosts", "OnDeviceAiService.kt"),
        // Spoken: asked for each post right before it is.
        "ThreadReadAloudSupport.kt" to By("threadHiding::mayBeRead", "ThreadScreen.kt"),
        "FutaberQuoteVoice.kt" to By("awaitMayLeaveTheScreen(", "FutaberShownPosts.kt"),
        "ToshiakiReadAloudBatchSupport.kt" to By("hiding.mayBeRead(", "ToshiakiThreadActions.kt"),
        "ToshiakiThreadSpeechDialog.kt" to By("hiding.awaitSpeech", "ToshiakiThreadActions.kt"),
        // The rules themselves, the quotes and the searches: they read a body and show nothing.
        "ClassicExtraction.kt" to worksOnTextOnly, "ClassicHeaderActions.kt" to worksOnTextOnly, "ClassicInlineLinks.kt" to worksOnTextOnly,
        "ClassicNgChain.kt" to worksOnTextOnly, "ClassicPostMediaUrls.kt" to worksOnTextOnly, "ClassicQuoteResolver.kt" to worksOnTextOnly,
        "ClassicSnapshotFreshness.kt" to worksOnTextOnly, "ThreadTitleResolver.kt" to worksOnTextOnly, "ThreadDeletionSupport.kt" to worksOnTextOnly,
        "ThreadFilterSupport.kt" to worksOnTextOnly, "ThreadHtmlTextSupport.kt" to worksOnTextOnly, "ThreadSearchSupport.kt" to worksOnTextOnly,
        "FtutterQuotes.kt" to worksOnTextOnly, "FtutterNgSupport.kt" to worksOnTextOnly, "FtutterThreadLook.kt" to worksOnTextOnly,
        "FtutterThreadSupport.kt" to worksOnTextOnly, "FutaberNgSupport.kt" to worksOnTextOnly, "FutaberPostSupport.kt" to worksOnTextOnly,
        "FutaberThreadViewSupport.kt" to worksOnTextOnly, "ToshiakiDeletedPostPresentation.kt" to worksOnTextOnly,
        "ToshiakiThreadSearch.kt" to worksOnTextOnly, "ToshiakiThreadTreeSupport.kt" to worksOnTextOnly, "ToshiakiThreadLoading.kt" to worksOnTextOnly,
        // Copy, quote and share of the post whose menu was opened.
        "ClassicPostActions.kt" to aPostThePersonPicked, "ManualPostMarkControls.kt" to aPostThePersonPicked, "PostInteractionSupport.kt" to aPostThePersonPicked,
        "ThreadPostSupport.kt" to aPostThePersonPicked, "FtutterThread.kt" to aPostThePersonPicked, "FtutterThreadParts.kt" to aPostThePersonPicked,
        "FutaberActionSheet.kt" to aPostThePersonPicked, "FutaberOperationMenuOrder.kt" to aPostThePersonPicked,
        "ToshiakiThreadDialogHosts.kt" to aPostThePersonPicked,
        // A row of a list that was filtered before.
        "ThreadPostComponents.kt" to By("rememberFutachaFilteredThreadPage(", "ThreadScreenContentHost.kt"),
        "ToshiakiPostRow.kt" to By("filterCompatThreadPostsCached(", "ToshiakiThreadEffects.kt"),
        // Words beside a picture.
        "ThreadMediaSupport.kt" to By("ngHiddenPostIds", "ThreadScreenContentHost.kt"),
        "FtutterMedia.kt" to By("postNo in hiddenPosts"),
        "FutaberViewerSupport.kt" to By("activeHidden", "FutaberThread.kt"),
        "ToshiakiViewerScreen.kt" to By("collectToshiakiShownMedia("),
        "ToshiakiGalleryScreen.kt" to By("collectToshiakiShownMedia("),
        "ToshiakiMediaSupport.kt" to By("filterCompatNgMediaPosts("),
        // The watch has its own rules (WatchHiddenPosts tests).
        "WatchSnapshotBuilder.kt" to worksOnTextOnly,
    )

    /** Pictures: whoever makes the list of a thread's pictures to show or save. */
    private val pictures = mapOf(
        "FtutterThread.kt" to By("shownNow(", "FtutterThreadParts.kt"),
        "FtutterThreadParts.kt" to By("opened.shownNow("),
        "FtutterMediaSupport.kt" to By("fun shownNow("),
        "FutaberMediaOverlay.kt" to By("activeHidden", "FutaberThread.kt"),
        "ToshiakiGalleryScreen.kt" to By("ToshiakiMediaRules("),
        "ToshiakiViewerScreen.kt" to By("ToshiakiMediaRules("),
        "ToshiakiMediaSupport.kt" to By("classicNgChain("),
        "ToshiakiThreadEffects.kt" to By("visiblePosts"),
        "ToshiakiThreadActions.kt" to By("visiblePosts"),
        "FutachaMediaOnlySave.kt" to worksOnTextOnly, // saves the files of a whole thread, as asked
    )

    private val takesWords = Regex("""(?<!fun )\bpostBodyHtmlFor\(""")
    private val takesPictures = Regex("""(?<!fun )\b(?:toshiakiViewerMediaPosts|ftutterMediaPosts|toshiakiBatchMediaUrls|collectToshiakiShownMedia)\(""")
    private val sources by lazy { ProductionCode.files.byName { blankCommentsAndStrings(it) } }

    private fun check(what: String, uses: Regex, table: Map<String, By>) {
        val found = sources.filterValues(uses::containsMatchIn).keys
        assertEquals("$what taken in a place not in the table: how are hidden posts kept out of it?", emptySet<String>(), found - table.keys)
        assertEquals("$what: places in the table that are gone", emptySet<String>(), table.keys - found)
        val lost = table.filter { (place, by) -> by.mark.isNotEmpty() && by.mark !in sources.getValue(by.file ?: place) }
        assertEquals("$what: the decision is not taken there any more", emptySet<String>(), lost.keys)
    }

    @Test fun everyPlaceThatTakesAPostsWordsIsInTheTable() = check("words", takesWords, words)

    @Test fun everyPlaceThatListsAThreadsPicturesIsInTheTable() = check("pictures", takesPictures, pictures)

    /** What a model or the voice is given is named by a type that cannot be made without the pictures' answers. */
    @Test fun onlyDecidedPostsGoToAModel() {
        val makers = sources.filterValues { Regex("""(?<!class )\bWithheldPosts\(""").containsMatchIn(it) }.keys
        assertEquals(setOf("PictureVerdicts.kt"), makers)
        val raw = sources.filterValues { Regex("""\bShownPosts\.of\([^)]*(?:emptySet|setOf)\(""").containsMatchIn(it) }.keys
        assertEquals(emptySet<String>(), raw)
        for (file in listOf("ToshiakiThreadHiding.kt", "FutaberThreadAi.kt", "ThreadScreenContentHost.kt")) {
            assertTrue(file, "ShownPosts.of(" in sources.getValue(file))
        }
    }
}
