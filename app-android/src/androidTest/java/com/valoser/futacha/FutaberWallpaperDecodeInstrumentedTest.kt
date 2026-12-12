@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.graphics.Bitmap
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valoser.futacha.shared.ui.futaber.futaberWallpaperDecodes
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The wallpaper check with the device's own decoder: a picture whose header (and size) is whole but whose body is
 * cut off is refused before the old wallpaper goes; a whole picture is accepted.
 */
@RunWith(AndroidJUnit4::class)
class FutaberWallpaperDecodeInstrumentedTest {
    /** A noisy picture (so its body is long), compressed as [format]. */
    private fun picture(format: Bitmap.CompressFormat): ByteArray {
        val side = 600
        val pixels = IntArray(side * side) { i -> (i * 2654435761L).toInt() or 0xFF000000.toInt() }
        val bitmap = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(format, 90, it) }.toByteArray().also { bitmap.recycle() }
    }

    @Test
    fun wholePicturesAreAccepted() {
        assertTrue(futaberWallpaperDecodes(picture(Bitmap.CompressFormat.PNG)))
        assertTrue(futaberWallpaperDecodes(picture(Bitmap.CompressFormat.JPEG)))
    }

    @Test
    fun aPngWithItsBodyCutOffIsRefused() {
        val whole = picture(Bitmap.CompressFormat.PNG)
        // Header and size are kept; most of the image data is gone.
        assertFalse(futaberWallpaperDecodes(whole.copyOf(whole.size / 3)))
    }

    @Test
    fun aJpegWithItsBodyCutOffIsRefusedFromAndroid9() {
        val whole = picture(Bitmap.CompressFormat.JPEG)
        val cut = whole.copyOf(whole.size / 3)
        // Android 8 decodes a cut-off JPEG to a picture with its lower part grey; from 9 a part-decoded one is refused.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) assertFalse(futaberWallpaperDecodes(cut))
    }

    @Test
    fun bytesThatAreNoPictureAreRefused() {
        assertFalse(futaberWallpaperDecodes(ByteArray(4096) { 7 }))
    }
}
