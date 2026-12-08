package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.mix.MixDefinition
import com.valoser.futacha.shared.mix.ResolvedMix
import com.valoser.futacha.shared.model.BoardSummary
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

// 11-4 (b): the futacha NavDisplay's back stack is derived from FutachaNavigationState.
class FutachaNavKeysTest {
    private val board = BoardSummary("b", "B", "", "https://may.2chan.net/b/", "")
    private val mix = ResolvedMix(MixDefinition("m1", "M", listOf(board.url), createdAt = 0), listOf(board), emptyMap())
    private val root = FutachaNavKey.BoardManagement

    @Test fun eachDestinationSitsOnWhatItReturnsTo() {
        val none = FutachaNavigationState()
        assertEquals(listOf(root), futachaBackStack(none, FutachaDestination.BoardManagement))
        assertEquals(listOf(root, FutachaNavKey.SavedThreads), futachaBackStack(none, FutachaDestination.SavedThreads))
        assertEquals(listOf(root, FutachaNavKey.Catalog("b")), futachaBackStack(none, FutachaDestination.Catalog(board)))
        assertEquals(listOf(root, FutachaNavKey.MixCatalog("m1")), futachaBackStack(none, FutachaDestination.MixCatalog(mix)))
        assertEquals(listOf(root, FutachaNavKey.MissingMix("m2")), futachaBackStack(none, FutachaDestination.MissingMix("m2")))
        assertEquals(listOf(root, FutachaNavKey.MissingBoard("x")), futachaBackStack(none, FutachaDestination.MissingBoard("x")))
    }

    @Test fun aThreadSitsOnTheListItWasOpenedFrom() {
        val thread = FutachaDestination.Thread(board, "123")
        val top = FutachaNavKey.Thread("b", "123")
        val fromCatalog = selectCatalogThread(selectFutachaBoard(FutachaNavigationState(), "b"),
            FutachaThreadSelection("b", threadId = "123", threadTitle = null, threadReplies = null, threadThumbnailUrl = null, threadUrl = null))
        assertEquals(listOf(root, FutachaNavKey.Catalog("b"), top), futachaBackStack(fromCatalog, thread))

        val fromSaved = fromCatalog.copy(isSavedThreadsVisible = true)
        assertEquals(listOf(root, FutachaNavKey.SavedThreads, top), futachaBackStack(fromSaved, thread))

        val fromMix = selectCatalogThread(selectFutachaMix(FutachaNavigationState(), "m1"),
            FutachaThreadSelection("b", threadId = "123", threadTitle = null, threadReplies = null, threadThumbnailUrl = null, threadUrl = null))
        assertEquals(listOf(root, FutachaNavKey.MixCatalog("m1"), top), futachaBackStack(fromMix, thread))
    }

    @Test fun keysSurviveSerialization() {
        val keys = listOf(root, FutachaNavKey.SavedThreads, FutachaNavKey.Catalog("b"), FutachaNavKey.Thread("b", "1"),
            FutachaNavKey.MixCatalog("m"), FutachaNavKey.MissingBoard("x"), FutachaNavKey.MissingMix("y"))
        keys.forEach { key ->
            val text = Json.encodeToString(FutachaNavKey.serializer(), key)
            assertEquals(key, Json.decodeFromString(FutachaNavKey.serializer(), text))
        }
    }
}
