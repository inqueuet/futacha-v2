package com.valoser.futacha.shared.ui.aimoge

import android.content.ClipboardManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AimogeSensitiveCopyTest {
    @Test fun theDeleteKeyIsCopiedAsSensitive() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        copySensitiveText(context, "abcDEF0123456789")
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals("abcDEF0123456789", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
    }

    // P12-29.3: unlike PlainTextClipboard after NAV-10, a copy the system refused (a managed-profile
    // SecurityException, a too-large transaction) was uncaught and ended the app.
    @Test fun aRefusedCopyIsNotACrash() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        listOf(SecurityException("managed profile"), RuntimeException(android.os.TransactionTooLargeException("too large"))).forEach { failure ->
            kotlin.test.assertFalse(copySensitiveText(context, "abcDEF0123456789") { throw failure })
        }
        assertTrue(copySensitiveText(context, "abcDEF0123456789"))
    }
}
