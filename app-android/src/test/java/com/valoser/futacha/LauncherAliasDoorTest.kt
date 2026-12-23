package com.valoser.futacha

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A share or a link sent through a launcher alias reaches MainActivity as a plain launch, and never in another task. */
@RunWith(RobolectricTestRunner::class)
class LauncherAliasDoorTest {
    private val own = "com.valoser.futacha.MainActivity"
    private val alias = "com.valoser.futacha.MainActivityAliasCurrent"

    @Test fun onlyAnIntentSentToMainActivityItselfIsReadAsSent() {
        assertEquals(AliasEntry.OwnDoor, aliasEntryOf(own, own, isTaskRoot = false))
        assertEquals(AliasEntry.PlainLaunch, aliasEntryOf(alias, own, isTaskRoot = true))
        assertEquals(AliasEntry.ToOwnTask, aliasEntryOf(alias, own, isTaskRoot = false))
        assertEquals("unknown is the safe side", AliasEntry.PlainLaunch, aliasEntryOf(null, own, isTaskRoot = true))
    }

    @Test fun aShareThroughAnAliasCarriesNothingIn() {
        val share = Intent(Intent.ACTION_SEND)
            .setComponent(ComponentName("com.valoser.futacha", alias))
            .setDataAndType(Uri.parse("https://may.2chan.net/b/res/1.htm"), "image/png")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://other.app/picture"))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val plain = share.asPlainLaunch()
        assertEquals(Intent.ACTION_MAIN, plain.action)
        assertEquals(setOf(Intent.CATEGORY_LAUNCHER), plain.categories)
        assertNull(plain.data)
        assertNull(plain.type)
        assertNull(plain.extras)
        assertEquals(alias, plain.component?.className)
        assertEquals(0, plain.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, plain.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
