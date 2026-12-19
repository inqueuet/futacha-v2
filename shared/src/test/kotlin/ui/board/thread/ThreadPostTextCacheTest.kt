package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.model.Post
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * The audit's case on the real cache: two entries of 128 bytes at most, a short body, a long body over the limit read
 * once, the short body again: it is the one kept, not built afresh. Before, the long body pushed the short one out on
 * its way in and was then not kept itself.
 */
class ThreadPostTextCacheTest {
    private fun post(id: String, body: String) =
        Post(id = id, author = null, subject = null, timestamp = "t", messageHtml = body, imageUrl = null, thumbnailUrl = null)

    @Test fun aBodyTooLargeToKeepPushesNothingOut() = runBlocking {
        val cache = ThreadPostTextCache(maxEntries = 2, maxBytes = 128)
        val short = post("1", "abc")
        val first = cache.get(short)
        val long = cache.get(post("2", "x".repeat(200)))
        assertEquals(1, cache.sizeForTest, "the long body is not kept")
        assertSame(first, cache.get(short), "the short body is the one kept")
        assertNotSame(long, cache.get(post("2", "x".repeat(200))), "the long one is built each time")
    }
}
