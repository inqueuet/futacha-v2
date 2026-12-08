package com.valoser.futacha.shared.service

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Audit 2026-12-08 G27: setting the app lock during a save changed only a flag; the progress notification was built
 * again only when progress came (700 ms apart) or the next save began, so a save whose progress stood still kept
 * showing the thread's title. The notification is now posted again when the flag changes.
 */
class ThreadSaveNotificationLockTest {
    private suspend fun settle() = repeat(5) { yield() }

    @Test
    fun theNotificationIsPostedAgainWhenTheLockIsSetWhileTheProgressStandsStill() = runBlocking {
        val progress = MutableStateFlow<String?>("50%")
        val hidden = MutableStateFlow(false)
        val posts = mutableListOf<Pair<String?, Boolean>>()
        var lastAt = 0L
        val now = 10_000L
        val job = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            collectSaveProgressNotifications(
                progress = progress,
                hidden = hidden,
                nowMillis = { now },
                lastPostedAt = { lastAt },
                markPosted = { lastAt = it }
            ) { p, h -> posts += p to h }
        }
        settle()
        assertEquals(listOf<Pair<String?, Boolean>>("50%" to false), posts)

        // The lock is set at the same moment (well inside the 700 ms), with no new progress.
        hidden.value = true
        settle()
        assertEquals(listOf<Pair<String?, Boolean>>("50%" to false, "50%" to true), posts)

        // Progress inside the interval is still held back, as before.
        progress.value = "51%"
        settle()
        assertEquals(2, posts.size)
        job.cancel()
    }

    @Test
    fun theFlagIsReadAsAFlow() {
        val before = AndroidThreadSaveForegroundService.detailsHidden
        try {
            AndroidThreadSaveForegroundService.detailsHidden = false
            assertEquals(false, AndroidThreadSaveForegroundService.detailsHiddenFlow.value)
            AndroidThreadSaveForegroundService.detailsHidden = true
            assertEquals(true, AndroidThreadSaveForegroundService.detailsHiddenFlow.value)
        } finally {
            AndroidThreadSaveForegroundService.detailsHidden = before
        }
    }
}
