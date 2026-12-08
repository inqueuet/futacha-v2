@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.valoser.futacha

import android.graphics.BitmapFactory
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.ui.compat.CompatPostImageFormat
import com.valoser.futacha.shared.ui.compat.compatLocationLeft
import com.valoser.futacha.shared.ui.compat.detectCompatPostImageFormat
import com.valoser.futacha.shared.ui.compat.stripCompatLocationChecked
import com.valoser.futacha.shared.ui.compat.stripCompatLocationOnly
import com.valoser.futacha.shared.util.ImageData
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SanitizedAttachment step 1 (docs/v2-phase13-design-SanitizedAttachment.md 7-1, version 3's N5): the HEIF and AVIF
 * rows, which need the device's decoder. The samples (assets/attachment-location) were made on macOS with `sips` from
 * a 64x48 JPEG carrying GPS 35°41'N 139°41'E (gps.*) or none (plain.*).
 *
 * Design 1-4, 7b: a HEIF or AVIF from share or paste reaches としあき(仮)'s location-only strip, which sends it to the
 * video strip (the kind is not read as a picture) and keeps its Exif GPS. Step 1 pinned that compatLocationLeft said
 * false; since step 2 the check reads the main ftyp brand and the Exif through androidx.exifinterface on API 28+, and
 * the checked strip redraws such a file as a JPEG without it (API 26-27 cannot read it: the file is refused).
 *
 * Design 9 (N5) asked whether androidx.exifinterface reads an AVIF's Exif: it does (API 35 emulator, 2026-12-07:
 * GPS 35.683, 139.683 from gps.avif), so AVIF is checked like HEIC on API 28+ and needs no owner question. The values
 * are also logged under the tag AttachmentHeif.
 */
class AttachmentHeifLocationInstrumentedTest {
    private fun asset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("attachment-location/$name").use { it.readBytes() }

    private fun latLong(bytes: ByteArray): DoubleArray? = runCatching { ExifInterface(ByteArrayInputStream(bytes)).latLong }.getOrNull()

    @Test
    fun theSamplesDecodeAndTheirExifIsReadOnApi28AndUp() {
        listOf("gps.heic", "plain.heic", "gps.avif", "plain.avif").forEach { name ->
            val bytes = asset(name)
            val decodable = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) != null
            Log.i("AttachmentHeif", "$name sdk=${android.os.Build.VERSION.SDK_INT} decodes=$decodable latLong=${latLong(bytes)?.toList()}")
        }
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            listOf("heic", "avif").forEach { kind ->
                assertNotNull("a $kind's GPS is read on API 28+", latLong(asset("gps.$kind")))
                assertNull(latLong(asset("plain.$kind")))
            }
        }
    }

    @Test
    fun aHeifsGpsIsFoundAndTheCheckedStripRedrawsItWithout() {
        listOf("gps.heic" to "shared.heic", "gps.avif" to "shared.avif").forEach { (asset, name) ->
            val source = asset(asset)
            val out = stripCompatLocationOnly(ImageData(source, name)).bytes
            Log.i("AttachmentHeif", "$name after the location-only strip: same=${out.contentEquals(source)} latLong=${latLong(out)?.toList()}")
            // The location-only strip itself still keeps it (asserted where it can be read: API 28+).
            if (android.os.Build.VERSION.SDK_INT >= 28) assertNotNull(name, latLong(out))
            assertTrue(name, compatLocationLeft(ImageData(source, name)))
            val checked = runBlocking { stripCompatLocationChecked(ImageData(source, name)) }
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                val redrawn = checked.getOrThrow()
                assertEquals(name, CompatPostImageFormat.JPEG, detectCompatPostImageFormat(redrawn.bytes))
                assertNull(name, latLong(redrawn.bytes))
                assertFalse(name, compatLocationLeft(redrawn))
            } else {
                assertTrue(name, checked.isFailure)
            }
        }
        // Without a place: returned as it is (API 28+; refused below, where it cannot be read).
        listOf("plain.heic", "plain.avif").forEach { asset ->
            val image = ImageData(asset(asset), asset)
            val checked = runBlocking { stripCompatLocationChecked(image) }
            if (android.os.Build.VERSION.SDK_INT >= 28) assertTrue(asset, checked.getOrThrow().bytes.contentEquals(image.bytes))
            else assertTrue(asset, checked.isFailure)
        }
    }
}
