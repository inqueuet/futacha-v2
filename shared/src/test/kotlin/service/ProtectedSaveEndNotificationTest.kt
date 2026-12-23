package com.valoser.futacha.shared.service

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import com.valoser.futacha.shared.model.SaveProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The note a protected save leaves says how the save ended: a failure returned as a value was told as 「保存が完了しました」. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ProtectedSaveEndNotificationTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val progress = MutableStateFlow<SaveProgress?>(null)

    @BeforeTest fun protect() { threadSaveApplicationContext = context }
    @AfterTest fun unprotect() { threadSaveApplicationContext = null }

    private fun titles(): List<String> =
        shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications
            .map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }

    @Test fun theNoteSaysHowTheSaveEnded() = runBlocking {
        for (end in ProtectedSaveEnd.entries) {
            assertEquals(ProtectedThreadSave.Ran(end), runProtectedThreadSave("題", progress, ended = { it }) { end })
            assertEquals(listOf(AndroidThreadSaveForegroundService.endedNoteWords(end).first), titles(), "$end")
        }
        assertEquals(3, ProtectedSaveEnd.entries.map { AndroidThreadSaveForegroundService.endedNoteWords(it) }.distinct().size)
    }

    @Test fun aThrowIsNotSavedAndACancelLeavesNoNote() = runBlocking {
        val cancelled = runCatching { runProtectedThreadSave("題", progress, ended = { ProtectedSaveEnd.SAVED }) { throw CancellationException("止めた") } }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(emptyList(), titles())
        assertTrue(runCatching { runProtectedThreadSave("題", progress, ended = { ProtectedSaveEnd.SAVED }) { error("失敗") } }.isFailure)
        assertEquals(listOf(AndroidThreadSaveForegroundService.endedNoteWords(ProtectedSaveEnd.NOT_SAVED).first), titles())
    }

    @Test fun countsSayWhetherAllSomeOrNothingWasSaved() {
        assertEquals(
            listOf(ProtectedSaveEnd.SAVED, ProtectedSaveEnd.PARTLY, ProtectedSaveEnd.NOT_SAVED, ProtectedSaveEnd.NOT_SAVED),
            listOf(3 to 0, 2 to 1, 0 to 3, 0 to 0).map { (saved, failed) -> ProtectedSaveEnd.of(saved, failed) }
        )
    }
}
