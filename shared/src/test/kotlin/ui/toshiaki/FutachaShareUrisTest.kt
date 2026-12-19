package com.valoser.futacha.shared.ui.toshiaki

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** SEC-03: the cookie jar never becomes a content URI, whatever path leads to it; saved media still does. */
@RunWith(RobolectricTestRunner::class)
class FutachaShareUrisTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = File(context.filesDir, "futacha")

    // Gemini 12-07 r2 R2-M06: a content URI went out as it was with the app's read grant, its own FileProvider's too.
    @Test fun aContentUriOfTheAppsOwnProviderIsNotHandedOut() {
        val pkg = context.packageName
        assertFailsWith<IllegalArgumentException> { kotlinx.coroutines.runBlocking { futachaShareUriFor(context, "content://$pkg.fileprovider/futacha/private/cookies/cookies.json") } }
        assertFailsWith<IllegalArgumentException> { kotlinx.coroutines.runBlocking { futachaShareUriFor(context, "content://$pkg/x") } }
        assertFailsWith<IllegalArgumentException> { kotlinx.coroutines.runBlocking { futachaShareUriFor(context, "content:///x") } }
        val saved = "content://com.android.externalstorage.documents/tree/primary%3AFutacha/document/primary%3AFutacha%2Fa.mht"
        kotlin.test.assertEquals(saved, kotlinx.coroutines.runBlocking { futachaShareUriFor(context, saved) }.toString(), "a file in the user's folder still goes")
        assertFailsWith<IllegalArgumentException> { kotlinx.coroutines.runBlocking { futachaShareUriFor(context, File(root, "private/cookies/cookies.json").path) } }
        val launcher = File("src/main/kotlin/ui/toshiaki/ToshiakiShareLauncher.kt").readText()
        assertTrue(launcher.contains("futachaShareUriFor(context, absoluteFilePath)"))
        assertFalse(launcher.contains("ClipData.newUri"), "the type goes as given, no provider asked on the caller's thread")
        assertFalse(launcher.contains("toUri()"), "no content URI passed through unchecked")
    }

    // Gemini 12-07 r2 Low: a history file being written and the saved threads' purge marker could be shared.
    @Test fun filesBeingWrittenAndThePurgeMarkerAreNeverShared() {
        assertTrue(isNeverShared(context, File(root, "tmp_123456.tmp")))
        assertTrue(isNeverShared(context, File(root, "saved_threads/tmp_9.tmp")))
        assertTrue(isNeverShared(context, File(root, ".autosaved_threads.purge-cutoff")))
        assertFalse(isNeverShared(context, File(root, "saved_threads/tmp_photo.jpg")))
    }

    @Test fun theCookieJarIsNeverSharedEvenThroughADotDotPath() {
        val jar = File(root, "private/cookies/cookies.json")
        assertTrue(isNeverShared(context, jar))
        assertTrue(isNeverShared(context, File(root, "saved_threads/../private/cookies/cookies.json")))
        assertFailsWith<IllegalArgumentException> { kotlinx.coroutines.runBlocking { futachaShareUri(context, jar) } }
    }

    // Gemini 12-07 M-09: "private/cookies/cookies.json" is files/futacha/cookies/cookies.json; that one was shareable.
    @Test fun theRealCookieJarAndTheHistoryAreNeverShared() {
        val fs = com.valoser.futacha.shared.util.createFileSystem(context)
        listOf(
            "private/cookies/cookies.json", "private/history_store/manifest.json", "private/history_tombstones.json",
            "private/history_tombstones.json.backup", "private/history_refresh_cursor.json", "private/history_refresh_cursor_b.json",
            "private/aimoge_refresh_cursor.json", "private/site_refresh_pause.json", "private/compat_post_attachments/x/a.jpg",
            "private/zip-staging/a.zip",
        ).forEach { path ->
            assertTrue(isNeverShared(context, File(fs.resolveAbsolutePath(path))), path)
        }
        assertFailsWith<IllegalArgumentException> { kotlinx.coroutines.runBlocking { futachaShareUri(context, File(fs.resolveAbsolutePath("private/cookies/cookies.json"))) } }
        // The frozen modes' own places too (no share hands them out; NeverSharedArchitectureTest keeps the table whole).
        listOf("private/futaber_favorites/a.jpg", "private/futaber_pasteboard/a.png", "private/futaber_wallpaper/a.jpg",
            "private/compat_font/a.ttf", "private/futaber_mht_cache/a.mht", "private/history_tombstones.json.unreadable").forEach { path ->
            assertTrue(isNeverShared(context, File(fs.resolveAbsolutePath(path))), path)
        }
        assertFalse(isNeverShared(context, File(root, "history_refresh_cursor_dir/../saved_threads/a.jpg")))
    }

    @Test fun savedMediaAndAFolderNamedLikeItAreShared() {
        assertFalse(isNeverShared(context, File(root, "saved_threads/1/a.jpg")))
        assertFalse(isNeverShared(context, File(root, "private/cookies2/a.jpg")))
        assertFalse(isNeverShared(context, File(root, "private/futaber_favorites/a.jpg")))
    }
}
