package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.site.AimogeAvailability
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.resolveReadAloudContinueIndex
import com.valoser.futacha.shared.ui.board.thread.ReadAloudSegment
import com.valoser.futacha.shared.ui.board.thread.ReadAloudStatus
import com.valoser.futacha.shared.ui.board.thread.ThreadSearchJumpState

class ThreadSearchJumpTest {
    @Test
    fun futabaJumpMatchesOnlyTheSelectedThreadAndResNumber() {
        val state = ThreadSearchJumpState()
        state.select("https://may.2chan.net/b/res/123.htm", "456")
        val request = assertNotNull(state.pending)

        assertTrue(request.matches("https://may.2chan.net/b/res/123.htm#456"))
        assertFalse(request.matches("https://img.2chan.net/b/res/123.htm"))
        assertFalse(request.matches("https://may.2chan.net/b/res/124.htm"))
        assertTrue(request.matchesPost("456", null))
        assertFalse(request.matchesPost("123", 456))
        assertTrue(state.consume(request))
        assertFalse(state.consume(request))
        assertNull(state.pending)
    }

    @Test
    fun aimogeUsesSequenceIncludingTheOpeningPost() {
        val previous = AimogeAvailability.sitesEnabled
        AimogeAvailability.sitesEnabled = true
        try {
            val state = ThreadSearchJumpState()
            val url = "https://nijiurachan.net/b/ai2/thread/01a1ab6e-57e8-755b-a01c-66792ff13aef"
            state.select(url, "0")
            val request = assertNotNull(state.pending)

            assertTrue(request.matches(url))
            assertTrue(request.matchesPost("100493594", 0))
            assertFalse(request.matchesPost("0", 1))
            state.select(url, "1")
            assertFalse(state.consume(request))
            assertTrue(assertNotNull(state.pending).matchesPost("100493595", 1))
        } finally {
            AimogeAvailability.sitesEnabled = previous
        }
    }

    // 12-8: the continue-reading shortcut's request names the post by its id on both sites.
    @Test
    fun aContinueReadingRequestMatchesThePostIdOnBothSites() {
        val previous = AimogeAvailability.sitesEnabled
        AimogeAvailability.sitesEnabled = true
        try {
            val state = ThreadSearchJumpState()
            state.select("https://may.2chan.net/b/res/123.htm", "456", continueReadAloud = true)
            val futaba = assertNotNull(state.pending)
            assertTrue(futaba.continueReadAloud)
            assertTrue(futaba.matchesPost("456", null))
            assertFalse(futaba.matchesPost("457", 456))

            val url = "https://nijiurachan.net/b/ai2/thread/01a1ab6e-57e8-755b-a01c-66792ff13aef"
            state.select(url, "100493595", continueReadAloud = true)
            val aimoge = assertNotNull(state.pending)
            assertTrue(aimoge.matchesPost("100493595", 1))
            assertFalse(aimoge.matchesPost("100493594", 100493595))
            // A search request stays as it was.
            state.select(url, "1")
            assertFalse(assertNotNull(state.pending).continueReadAloud)
        } finally {
            AimogeAvailability.sitesEnabled = previous
        }
    }

    @Test
    fun theReadAloudContinuesFromThePostOnceItsSegmentsAreThere() {
        val segments = listOf(ReadAloudSegment(0, "100", "a"), ReadAloudSegment(3, "103", "b"), ReadAloudSegment(5, "105", "c"))
        assertEquals(1, resolveReadAloudContinueIndex("103", segments, segmentsReady = true, ReadAloudStatus.Idle))
        assertEquals(1, resolveReadAloudContinueIndex("103", segments, segmentsReady = false, ReadAloudStatus.Idle))
        assertNull(resolveReadAloudContinueIndex("103", emptyList(), segmentsReady = false, ReadAloudStatus.Idle), "wait for them")
        assertNull(resolveReadAloudContinueIndex("104", segments, segmentsReady = false, ReadAloudStatus.Idle), "stale segments: wait")
        assertEquals(-1, resolveReadAloudContinueIndex("104", segments, segmentsReady = true, ReadAloudStatus.Idle), "not read aloud")
        assertEquals(-1, resolveReadAloudContinueIndex("103", segments, segmentsReady = true, ReadAloudStatus.Speaking(segments[0])))
        assertEquals(-1, resolveReadAloudContinueIndex("103", segments, segmentsReady = true, ReadAloudStatus.Paused(segments[0])))
    }
}
