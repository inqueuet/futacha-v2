package com.valoser.futacha.shared.ui.image

import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A folder of the shared storage the app may not open made every picture fail, for good: each cache then goes inside. */
@RunWith(RobolectricTestRunner::class)
class ImageCacheDirectoryTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val shared = checkNotNull(context.externalCacheDir)
    private val inside = File(context.applicationInfo.dataDir, "cache")
    private val names = listOf(IMAGE_DISK_CACHE_DIR, CATALOG_IMAGE_DISK_CACHE_DIR, ORIGINAL_MEDIA_CACHE_DIR)

    private fun chosen(name: String) = File(resolveImageCacheDirectory(context, CompatibilityCacheLocation.DEVICE, name).toString())
    private fun File.open(yes: Boolean) { setReadable(yes); setWritable(yes); if (isDirectory) setExecutable(yes) }

    @AfterTest fun openAgain() { shared.walkTopDown().onEnter { it.open(true); true }.forEach { it.open(true) } }

    @Test fun aFolderThatCanBeUsedOrMadeIsTaken() = names.forEach { name ->
        assertEquals(File(shared, name), chosen(name), "$name, not made yet")
        assertTrue(File(shared, name).mkdirs())
        assertEquals(File(shared, name), chosen(name), "$name, empty")
        File(shared, "$name/journal").writeText("x")
        assertEquals(File(shared, name), chosen(name), "$name, in use")
    }

    @Test fun aFolderOfAnEarlierInstallIsLeftForTheInternalOne() = names.forEach { name ->
        val folder = File(shared, name).apply { mkdirs() }
        folder.open(false)
        assertEquals(File(inside, name), chosen(name), "$name, the folder")
        folder.open(true)
        File(folder, "journal").apply { writeText("x") }.open(false)
        assertEquals(File(inside, name), chosen(name), "$name, its journal")
    }
}
