package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * App-wide holders closed by naming what they show: the settings recovery notice acknowledges the notice the dialog
 * showed, and only it; a form forgets the あいもげ pictures it owns, and only those.
 */
class ClosedByWhatItShowsTest {
    private val earlierDispatcher = SettingsRecoveryNotices.acknowledgementDispatcher

    @BeforeTest fun inPlace() {
        SettingsRecoveryNotices.acknowledgementDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
    }

    @AfterTest fun clean() {
        SettingsRecoveryNotices.acknowledgementDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        while (true) SettingsRecoveryNotices.notice.value?.let(SettingsRecoveryNotices::acknowledge) ?: break
        AimogePendingExtras.clearAll()
        com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = false
        SettingsRecoveryNotices.acknowledgementDispatcher = earlierDispatcher
    }

    /** The OK is pressed on the main thread; the file the acknowledgement deletes is deleted on another one. */
    @Test fun anAcknowledgementRunsOffTheCallersThread() {
        SettingsRecoveryNotices.acknowledgementDispatcher = earlierDispatcher
        val ran = java.util.concurrent.CompletableFuture<Thread>()
        SettingsRecoveryNotices.post("off", key = "off") { ran.complete(Thread.currentThread()) }
        SettingsRecoveryNotices.acknowledge(SettingsRecoveryNotices.notice.value!!)
        assertNull(SettingsRecoveryNotices.message.value, "the dialog closes at once")
        val thread = ran.get(5, java.util.concurrent.TimeUnit.SECONDS)
        kotlin.test.assertNotSame(Thread.currentThread(), thread)
    }

    @Test fun aNoticePostedAgainUnderItsKeyIsNotTakenByTheOldDialogsOk() {
        val acknowledged = mutableListOf<String>()
        SettingsRecoveryNotices.post("前", key = "k") { acknowledged += "前" }
        val shown = SettingsRecoveryNotices.notice.value!!
        SettingsRecoveryNotices.post("後", key = "k") { acknowledged += "後" }
        SettingsRecoveryNotices.acknowledge(shown)
        assertEquals("後", SettingsRecoveryNotices.message.value, "the newer notice stays")
        assertEquals(emptyList(), acknowledged, "its acknowledgement did not run unseen")
        SettingsRecoveryNotices.acknowledge(SettingsRecoveryNotices.notice.value!!)
        assertNull(SettingsRecoveryNotices.message.value)
        assertEquals(listOf("後"), acknowledged)
    }

    @Test fun theSameTextPostedAgainIsANewNotice() {
        val acknowledged = mutableListOf<Int>()
        SettingsRecoveryNotices.post("同じ", key = "k") { acknowledged += 1 }
        val shown = SettingsRecoveryNotices.notice.value!!
        SettingsRecoveryNotices.post("同じ", key = "k") { acknowledged += 2 }
        SettingsRecoveryNotices.acknowledge(shown)
        assertEquals("同じ", SettingsRecoveryNotices.message.value, "the one posted again stays")
        assertEquals(emptyList(), acknowledged)
    }

    @Test fun aSecondOkOfTheSameNoticeTakesNotTheNext() {
        val acknowledged = mutableListOf<String>()
        SettingsRecoveryNotices.post("1", key = "a") { acknowledged += "1" }
        SettingsRecoveryNotices.post("2", key = "b") { acknowledged += "2" }
        val shown = SettingsRecoveryNotices.notice.value!!
        SettingsRecoveryNotices.acknowledge(shown)
        SettingsRecoveryNotices.acknowledge(shown)
        assertEquals("2", SettingsRecoveryNotices.message.value)
        assertEquals(listOf("1"), acknowledged)
    }

    @Test fun aFormForgetsOnlyThePicturesItOwns() {
        com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true
        val board = "https://nijiurachan.net/b/aimoge/"
        val pictures = listOf(SanitizedAttachment.forTest(ImageData(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 2), "p2.jpg")))
        val owner = Any()
        AimogePendingExtras.set(board, pictures, owner)
        AimogePendingExtras.clearFor(Any())
        assertEquals(pictures, AimogePendingExtras.of(board, owner), "another form's clear leaves them")
        AimogePendingExtras.clearFor(null)
        assertEquals(pictures, AimogePendingExtras.of(board, owner), "a form with no owner leaves them too")
        AimogePendingExtras.clearFor(owner)
        assertEquals(emptyList(), AimogePendingExtras.of(board, owner))
    }
}
