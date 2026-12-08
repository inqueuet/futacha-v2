package com.valoser.futacha

import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Gemini 12-07 r2 R2-M07: the phone's alert was kept off the watch whenever a send started, even one that then failed.
class WatchAlertSendFailureTest {
    @Test fun aFailedSendPostsThePhonesAlertAgainForTheWatch() {
        val posts = mutableListOf<Boolean>()
        val send = CompletableDeferred<Boolean>()
        assertTrue(notifyAlongsideWatchSend(send) { posts += it; true })
        assertEquals(listOf(true), posts)
        send.complete(false)
        assertEquals("posted again without the tag", listOf(true, false), posts)
    }

    @Test fun aStoppedSendCountsAsFailed() {
        val posts = mutableListOf<Boolean>()
        val send = CompletableDeferred<Boolean>()
        notifyAlongsideWatchSend(send) { posts += it; true }
        send.cancel()
        assertEquals(listOf(true, false), posts)
    }

    @Test fun aDeliveredSendKeepsThePhonesAlertOffTheWatch() {
        val posts = mutableListOf<Boolean>()
        val send = CompletableDeferred<Boolean>()
        notifyAlongsideWatchSend(send) { posts += it; true }
        send.complete(true)
        assertEquals(listOf(true), posts)
    }

    @Test fun withoutASendThePhonesAlertGoesToTheWatchAsBefore() {
        val posts = mutableListOf<Boolean>()
        notifyAlongsideWatchSend(null) { posts += it; true }
        assertEquals(listOf(false), posts)
    }
}
