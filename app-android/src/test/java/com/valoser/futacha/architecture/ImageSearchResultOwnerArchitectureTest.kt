package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The image-search result a screen shows has one holder: [ToshiakiImageSearches] (the toshiaki viewer, gallery and
 * thread), or a holder that lives for one request only (the futacha dialog and the futaber sheet, whose result is set in
 * the effect keyed by that request, so a new request ends the old search and its result together). Before, the toshiaki
 * screens each kept the result in a state of their own and each search set it when it ended: a slower search answered
 * after a newer one and replaced it, or opened after its result was closed.
 */
class ImageSearchResultOwnerArchitectureTest {
    private val holder = Regex("""mutableStateOf\s*<\s*ToshiakiImageSearchResult\s*\?\s*>""")

    @Test fun onlyTheNamedPartsHoldAShownSearchResult() {
        val holders = ProductionCode.files.associate { it.nameWithExtension to holder.findAll(it.text).count() }.filterValues { it > 0 }
        assertEquals(
            mapOf("ToshiakiImageSearches.kt" to 1, "ThreadImageSearchDialog.kt" to 1, "FutaberThreadSheets.kt" to 1),
            holders,
        )
    }

    /** The two one-request holders: kept for the request, and set only inside the effect of that same request. */
    @Test fun aOneRequestHolderIsSetOnlyByTheSearchOfItsRequest() {
        fun file(name: String) = ProductionCode.files.single { it.nameWithExtension == name }.text
        val dialog = file("ThreadImageSearchDialog.kt")
        assertTrue(dialog.contains("var result by remember(imageUrl) { mutableStateOf<ToshiakiImageSearchResult?>(null) }"))
        assertTrue(dialog.substringAfter("LaunchedEffect(imageUrl, pendingTarget) {").substringBefore("pendingTarget = null").contains(".onSuccess { result = it }"))
        assertEquals(1, Regex("""\bresult = it\b""").findAll(dialog).count())
        val sheet = file("FutaberThreadSheets.kt")
        assertTrue(sheet.contains("var result by remember(search) { mutableStateOf<ToshiakiImageSearchResult?>(null) }"))
        assertTrue(sheet.substringAfter("LaunchedEffect(search) {").substringBefore("val shown = result").contains(".onSuccess { result = it }"))
        assertEquals(1, Regex("""\bresult = it\b""").findAll(sheet).count())
    }

    /** The toshiaki screens hold the part, and show only what it shows. */
    @Test fun theToshiakiScreensShowOnlyWhatThePartShows() {
        val shows = ProductionCode.files.associate { it.nameWithExtension to Regex("""\bToshiakiReverseImageSearchScreen\s*\(""").findAll(it.text).count() }
            .filterValues { it > 0 }
        assertEquals(
            setOf("ToshiakiReverseImageSearchScreen.kt", "ToshiakiViewerScreen.kt", "ToshiakiGalleryScreen.kt", "ToshiakiThreadScreen.kt",
                "ThreadImageSearchDialog.kt", "FutaberThreadSheets.kt"),
            shows.keys,
        )
        for (name in listOf("ToshiakiViewerScreen.kt", "ToshiakiGalleryScreen.kt", "ToshiakiThreadScreen.kt")) {
            val text = ProductionCode.files.single { it.nameWithExtension == name }.text
            val shown = text.substringBefore("ToshiakiReverseImageSearchScreen(").trimEnd().substringAfterLast("\n")
            assertTrue("$name: $shown", Regex("""imageSearches\.shown\?\.let \{ result ->""").containsMatchIn(shown))
            assertTrue(name, text.substringAfter("ToshiakiReverseImageSearchScreen(").substringBefore("onOpenExternal").contains("imageSearches.close()"))
        }
    }

    @Test fun theRuleFindsAHolder() {
        assertTrue(holder.containsMatchIn("var r by remember { mutableStateOf<ToshiakiImageSearchResult?>(null) }"))
        assertTrue(holder.containsMatchIn("mutableStateOf< ToshiakiImageSearchResult? >(null)"))
    }
}
