@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.compatExifHasGps
import com.valoser.futacha.shared.util.compatTiffHasGps
import com.valoser.futacha.shared.util.compatXmpHasLocation
import com.valoser.futacha.shared.util.embeddedIsoBmffStart
import com.valoser.futacha.shared.util.stripCompatLocationOnly
import com.valoser.futacha.shared.util.CompatPostImageFormat
import com.valoser.futacha.shared.util.detectCompatPostImageFormat
import com.valoser.futacha.shared.util.compressCompatPostImage
import com.valoser.futacha.shared.util.stripCompatVideoLocation

/**
 * SanitizedAttachment step 2 (docs/archive/v2-phase13-design-SanitizedAttachment.md 2-1): the last check every strip path ends
 * with, and what is tried when it finds a place left. Owner 2026-12-07: no mode sends the place a picture or video was
 * taken; a strip that cannot finish redraws the picture, and one that cannot be redrawn is not attached.
 */
internal enum class CompatLocationCheck { NONE, LEFT, UNVERIFIABLE }

/** Thrown into a path's existing failure handling when the place cannot be removed or checked (no new wording). */
internal class CompatLocationNotRemovedException : IllegalStateException("画像の位置情報を削除できませんでした")

/**
 * Whether [image] still holds a place this can find. Read only; it never says LEFT for a file without one (design 2-1,
 * version 3's N3): every reader below takes a value only where all its lengths agree, and answers NONE otherwise.
 * - A JPEG, PNG, WebP or GIF by its content, whatever its name or handwriting flag (7a, N3): EXIF GPS ([exifBlocks]),
 *   XMP place fields ([scrubXmpOnly]'s packets), and for a JPEG its IPTC place names (7e), the EXIF GPS of the pictures
 *   its MPF index points at (7g) and a strict Motion Photo tail (7c); for a PNG its raw EXIF profile text (7f).
 * - A HEIF or AVIF by its main ftyp brand (7b): its Exif GPS through androidx.exifinterface on API 28 and up;
 *   UNVERIFIABLE below that (it cannot be read there).
 * - Anything else: what the video strip finds ([stripCompatVideoLocation] would change it).
 */
/** Tests: called at the start of each [compatLocationCheck] (on the thread it runs on). */
@Volatile internal var compatLocationCheckThreadProbe: (() -> Unit)? = null

internal fun compatLocationCheck(image: ImageData): CompatLocationCheck {
    compatLocationCheckThreadProbe?.invoke()
    val bytes = image.bytes
    return when (val format = detectCompatPostImageFormat(bytes)) {
        CompatPostImageFormat.OTHER -> when {
            isHeifOrAvif(bytes) -> heifCheck(bytes)
            else -> if (stripCompatVideoLocation(image.copy(isHandwriting = false)).bytes !== bytes) CompatLocationCheck.LEFT else CompatLocationCheck.NONE
        }
        // A reader that fails on a malformed file counts as a place left (then redrawn), not a crash (audit 2026-12-08 S09-02).
        else -> if (runCatching { pictureHasLocation(bytes, format) }.getOrDefault(true)) CompatLocationCheck.LEFT else CompatLocationCheck.NONE
    }
}

/**
 * [image] without any place [compatLocationCheck] finds, or a failure ([CompatLocationNotRemovedException]):
 * 1. nothing found: [image] itself (not one byte changes);
 * 2. a picture: the location-only strip again, in place, and the GPS of an MPF index's pictures in place (the gain map
 *    stays);
 * 3. still left (a fifth GPSInfo entry, IPTC, a PNG's raw profile, a loose tail, a HEIF): redrawn by
 *    [compressCompatPostImage] (a PNG or WebP that fits only loses its extra chunks); a handwriting flag is kept only
 *    when the result is still a PNG (version 3's N6);
 * 4. not readable here, not redrawable, or still left: the failure.
 */
internal suspend fun ensureNoCompatLocation(image: ImageData): Result<ImageData> = ensureNoCompatLocationReporting(image).map { it.first }

/** [ensureNoCompatLocation], also telling whether the picture was redrawn (SanitizedAttachment's REDRAWN_FOR_LOCATION). */
internal suspend fun ensureNoCompatLocationReporting(image: ImageData): Result<Pair<ImageData, Boolean>> =
    // The whole of it off the caller's thread: the checks after the strip and after the redraw ran on the form's Main
    // coroutine (audit 2026-12-08 G20 / S09-03).
    // A reader or redraw that throws is a failure like the others (it went past the callers' onFailure).
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { resultCatching { ensureNoCompatLocationReportingHere(image) } }

private suspend fun ensureNoCompatLocationReportingHere(image: ImageData): Result<Pair<ImageData, Boolean>> {
    when (compatLocationCheck(image)) {
        CompatLocationCheck.NONE -> return Result.success(image to false)
        CompatLocationCheck.UNVERIFIABLE -> return Result.failure(CompatLocationNotRemovedException())
        CompatLocationCheck.LEFT -> Unit
    }
    var current = image
    if (detectCompatPostImageFormat(image.bytes) != CompatPostImageFormat.OTHER) {
        current = removeMpfPicturesGps(stripCompatLocationOnly(image))
        if (compatLocationCheck(current) == CompatLocationCheck.NONE) return Result.success(current to false)
    }
    val redrawn = compressCompatPostImage(
        current.copy(isHandwriting = false), maxOf(current.bytes.size, 8 * 1024 * 1024), stripGifMetadata = true
    ).getOrElse { return Result.failure(it as? NotEnoughMemoryException ?: CompatLocationNotRemovedException()) }
    Logger.i("CompatLocation", "attachment redrawn to remove its place")
    val kept = if (image.isHandwriting && detectCompatPostImageFormat(redrawn.bytes) == CompatPostImageFormat.PNG) {
        redrawn.copy(isHandwriting = true)
    } else redrawn
    return if (compatLocationCheck(kept) == CompatLocationCheck.NONE) Result.success(kept to true) else Result.failure(CompatLocationNotRemovedException())
}

/** The location-only strip (としあき(仮), the futacha draft's restore, handwriting) ending with [ensureNoCompatLocation]. */
internal suspend fun stripCompatLocationChecked(image: ImageData): Result<ImageData> = resultCatching {
    compatStripHeadroomFailure(image.bytes)?.let { Result.failure(it) } ?: ensureNoCompatLocation(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { stripCompatLocationOnly(image) })
}

/** The video strip (a video's own boxes; a picture named like a video goes to the picture strip) and the same check. */
internal suspend fun stripCompatVideoChecked(video: ImageData): Result<ImageData> = resultCatching {
    compatStripHeadroomFailure(video.bytes)?.let { Result.failure(it) } ?: ensureNoCompatLocation(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { stripCompatVideoLocation(video) })
}

// --- the readers -------------------------------------------------------------------------------------------------

private val HEIF_MAIN_BRANDS = setOf("heic", "heix", "mif1", "msf1", "avif", "avis")

/** The main ftyp brand only (a compatible `mif1`/`hevc` is found in MP4 and HEVC videos too). */
internal fun isHeifOrAvif(b: ByteArray): Boolean =
    b.size >= 12 && String(b, 4, 4, Charsets.ISO_8859_1) == "ftyp" && String(b, 8, 4, Charsets.ISO_8859_1) in HEIF_MAIN_BRANDS

private fun heifCheck(bytes: ByteArray): CompatLocationCheck {
    if (android.os.Build.VERSION.SDK_INT < 28) return CompatLocationCheck.UNVERIFIABLE
    val exif = runCatching { androidx.exifinterface.media.ExifInterface(java.io.ByteArrayInputStream(bytes)) }.getOrNull()
        ?: return CompatLocationCheck.UNVERIFIABLE
    val gps = listOf(
        androidx.exifinterface.media.ExifInterface.TAG_GPS_LATITUDE,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_LONGITUDE,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_ALTITUDE,
        androidx.exifinterface.media.ExifInterface.TAG_GPS_AREA_INFORMATION,
    ).any { exif.getAttribute(it) != null }
    return if (gps || compatXmpHasLocation(bytes)) CompatLocationCheck.LEFT else CompatLocationCheck.NONE
}

private fun pictureHasLocation(bytes: ByteArray, format: CompatPostImageFormat): Boolean {
    if (compatExifHasGps(bytes, format)) return true
    if (compatXmpHasLocation(bytes)) return true
    return when (format) {
        CompatPostImageFormat.JPEG -> iptcHasPlace(bytes) || mpfPictures(bytes).any { compatExifHasGps(it.slice(bytes), CompatPostImageFormat.JPEG) } ||
            embeddedIsoBmffStart(bytes).let { at ->
                at > 0 && bytes.copyOfRange(at, bytes.size).let { tail -> stripCompatVideoLocation(ImageData(tail, "motion.mp4", isHandwriting = false)).bytes !== tail }
            }
        CompatPostImageFormat.PNG -> pngRawProfileHasGps(bytes)
        else -> false
    }
}

private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xff
private fun be16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
private fun be32(b: ByteArray, i: Int) = (u8(b, i) shl 24) or (u8(b, i + 1) shl 16) or (u8(b, i + 2) shl 8) or u8(b, i + 3)

/** The JPEG's marker segments before its scan: marker and body range. */
private fun jpegSegments(b: ByteArray): List<Pair<Int, IntRange>> {
    val out = mutableListOf<Pair<Int, IntRange>>()
    var p = 2
    while (p + 4 <= b.size && u8(b, p) == 0xFF) {
        val marker = u8(b, p + 1)
        if (marker == 0xFF) { p += 1; continue }
        if (marker == 0xD9 || marker == 0xDA) break
        if (marker == 0x01 || marker in 0xD0..0xD7) { p += 2; continue }
        val length = be16(b, p + 2)
        if (length < 2 || p + 2 + length > b.size) break
        out += marker to ((p + 4) until (p + 2 + length))
        p += 2 + length
    }
    return out
}

private val IPTC_PLACE_DATASETS = setOf(90, 92, 95, 100, 101)

/** IPTC place names: APP13 `Photoshop 3.0\0` → 8BIM `0x0404` → record 2 datasets 90/92/95/100/101 with a value. */
internal fun iptcHasPlace(b: ByteArray): Boolean {
    val header = "Photoshop 3.0\u0000".toByteArray(Charsets.ISO_8859_1)
    for ((marker, body) in jpegSegments(b)) {
        if (marker != 0xED || body.last + 1 - body.first < header.size) continue
        if (!header.indices.all { b[body.first + it] == header[it] }) continue
        var p = body.first + header.size
        val end = body.last + 1
        while (p + 12 <= end && String(b, p, 4, Charsets.ISO_8859_1) == "8BIM") {
            val id = be16(b, p + 4)
            val nameLength = u8(b, p + 6)
            var q = p + 6 + 1 + nameLength
            if ((1 + nameLength) % 2 == 1) q += 1
            if (q + 4 > end) return false
            val size = be32(b, q)
            val data = q + 4
            // In Long: a size near Int.MAX_VALUE overflowed the sum past this check (audit 2026-12-08 S09-02).
            if (size < 0 || data.toLong() + size > end) return false
            if (id == 0x0404 && iptcRecordHasPlace(b, data, data + size)) return true
            p = data + size + (size and 1)
        }
    }
    return false
}

private fun iptcRecordHasPlace(b: ByteArray, from: Int, to: Int): Boolean {
    var p = from
    var found = false
    while (p < to) {
        if (u8(b, p) == 0 && (p until to).all { u8(b, it) == 0 }) break // padding
        if (p + 5 > to || u8(b, p) != 0x1C) return false
        val record = u8(b, p + 1)
        val dataset = u8(b, p + 2)
        val length = be16(b, p + 3)
        if (length and 0x8000 != 0) return false // an extended length: not read
        if (p + 5 + length > to) return false
        if (record == 2 && dataset in IPTC_PLACE_DATASETS && length > 0) found = true
        p += 5 + length
    }
    return found
}

/** A picture an MPF index points at: its start and end in the file. */
internal class MpfPicture(val start: Int, val end: Int) {
    fun slice(b: ByteArray): ByteArray = b.copyOfRange(start, end)
}

/** The pictures after the first that a JPEG's APP2 `MPF\0` index points at, each starting with SOI (design 2-1 7g). */
internal fun mpfPictures(b: ByteArray): List<MpfPicture> {
    val mpf = jpegSegments(b).firstOrNull { (marker, body) ->
        marker == 0xE2 && body.last + 1 - body.first >= 4 + 8 && String(b, body.first, 4, Charsets.ISO_8859_1) == "MPF\u0000"
    }?.second ?: return emptyList()
    val tiff = mpf.first + 4
    val end = mpf.last + 1
    val little = b[tiff] == 'I'.code.toByte() && b[tiff + 1] == 'I'.code.toByte()
    val big = b[tiff] == 'M'.code.toByte() && b[tiff + 1] == 'M'.code.toByte()
    if (!little && !big) return emptyList()
    fun r16(i: Int) = if (little) u8(b, i) or (u8(b, i + 1) shl 8) else be16(b, i)
    fun r32(i: Int): Long = if (little) (u8(b, i).toLong() or (u8(b, i + 1).toLong() shl 8) or (u8(b, i + 2).toLong() shl 16) or (u8(b, i + 3).toLong() shl 24))
        else be32(b, i).toLong() and 0xffffffffL
    val ifd = tiff + r32(tiff + 4)
    if (ifd + 2 > end) return emptyList()
    val count = r16(ifd.toInt())
    if (ifd + 2 + 12L * count > end) return emptyList()
    for (i in 0 until count) {
        val e = ifd.toInt() + 2 + 12 * i
        if (r16(e) != 0xB002) continue
        val length = r32(e + 4)
        val at = tiff + r32(e + 8)
        if (length % 16 != 0L || at + length > end) return emptyList()
        return (0 until (length / 16).toInt()).mapNotNull { k ->
            val entry = (at + 16 * k).toInt()
            val size = r32(entry + 4)
            val offset = r32(entry + 8)
            val start = if (offset == 0L) return@mapNotNull null else tiff + offset
            if (start + size > b.size || size < 4) return@mapNotNull null
            if (u8(b, start.toInt()) != 0xFF || u8(b, start.toInt() + 1) != 0xD8) return@mapNotNull null
            MpfPicture(start.toInt(), (start + size).toInt())
        }
    }
    return emptyList()
}

/** [image] with the EXIF GPS of each picture its MPF index points at removed in place (the same removal as the first). */
private fun removeMpfPicturesGps(image: ImageData): ImageData {
    if (detectCompatPostImageFormat(image.bytes) != CompatPostImageFormat.JPEG) return image
    val pictures = mpfPictures(image.bytes)
    if (pictures.isEmpty()) return image
    var out: ByteArray? = null
    for (picture in pictures) {
        val current = out ?: image.bytes
        val stripped = stripCompatLocationOnly(ImageData(picture.slice(current), "mpf.jpg", isHandwriting = false)).bytes
        if (stripped.size == picture.end - picture.start && !stripped.contentEquals(picture.slice(current))) {
            stripped.copyInto(out ?: image.bytes.copyOf().also { out = it }, picture.start)
        }
    }
    return out?.let { image.copy(bytes = it) } ?: image
}

private val RAW_PROFILE_KEYWORDS = setOf("Raw profile type exif", "Raw profile type APP1")
private const val RAW_PROFILE_MAX_INFLATED = 1024 * 1024

/**
 * A PNG text chunk (`tEXt`, `zTXt`, `iTXt`) whose keyword is exactly a raw EXIF profile's, holding hex EXIF with GPS.
 * A profile that inflates past 1 MB, or is stored uncompressed past 1 MB, counts as left (it is redrawn rather than
 * read further; audit 2026-12-08 G21: an uncompressed one was copied whole and split into one string per byte).
 */
internal fun pngRawProfileHasGps(b: ByteArray): Boolean {
    var p = 8
    while (p + 12 <= b.size) {
        val length = be32(b, p)
        if (length < 0 || p.toLong() + 12 + length > b.size) return false
        val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
        val data = p + 8
        if (type == "tEXt" || type == "zTXt" || type == "iTXt") {
            val zero = (data until data + length).firstOrNull { b[it] == 0.toByte() }
            if (zero != null && String(b, data, zero - data, Charsets.ISO_8859_1) in RAW_PROFILE_KEYWORDS) {
                val text: ByteArray? = when (type) {
                    "tEXt" -> copyCapped(b, zero + 1, data + length)
                    "zTXt" -> if (zero + 2 <= data + length) inflateCapped(b, zero + 2, data + length) else null
                    else -> iTxtText(b, zero + 1, data + length)
                }
                if (text == null) return true // past the cap
                if (text.isNotEmpty() && rawProfileHasGps(text)) return true
            }
        }
        if (type == "IEND") return false
        p += 12 + length
    }
    return false
}

private fun iTxtText(b: ByteArray, from: Int, to: Int): ByteArray? {
    if (from + 2 > to) return ByteArray(0)
    val compressed = b[from] == 1.toByte()
    var p = from + 2
    repeat(2) { p = ((p until to).firstOrNull { b[it] == 0.toByte() } ?: return ByteArray(0)) + 1 }
    return if (compressed) inflateCapped(b, p, to) else copyCapped(b, p, to)
}

/** The stored bytes, null past [RAW_PROFILE_MAX_INFLATED] (as an inflated profile past it). */
private fun copyCapped(b: ByteArray, from: Int, to: Int): ByteArray? =
    if (to - from > RAW_PROFILE_MAX_INFLATED) null else b.copyOfRange(from, to)

/** The inflated bytes, null past [RAW_PROFILE_MAX_INFLATED], empty when they do not inflate. */
private fun inflateCapped(b: ByteArray, from: Int, to: Int): ByteArray? {
    val inflater = java.util.zip.Inflater()
    return try {
        inflater.setInput(b, from, to - from)
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!inflater.finished()) {
            val n = inflater.inflate(buffer)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buffer, 0, n)
            if (out.size() > RAW_PROFILE_MAX_INFLATED) return null
        }
        out.toByteArray()
    } catch (_: java.util.zip.DataFormatException) {
        ByteArray(0)
    } finally {
        inflater.end()
    }
}

/** ImageMagick's form: "\n<name>\n<length>\n<hex lines>". Hex that does not decode, or no TIFF in it: none. */
private fun rawProfileHasGps(text: ByteArray): Boolean {
    val lines = String(text, Charsets.ISO_8859_1).trimStart('\n').split('\n')
    if (lines.size < 3) return false
    val hex = lines.drop(2).joinToString("") { it.trim() }
    if (hex.length % 2 != 0 || hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return false
    var bytes = ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    val exifHeader = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
    if (bytes.size >= 6 && exifHeader.indices.all { bytes[it] == exifHeader[it] }) bytes = bytes.copyOfRange(6, bytes.size)
    return bytes.size >= 8 && compatTiffHasGps(bytes, 0, bytes.size)
}

/**
 * Refused with a message when the strip's copies would not fit: a file of up to 32 MB is held up to four times at
 * once (the original, a trial copy per block, and the copy of a video inside a picture), which ran a small heap out.
 */
internal fun compatStripHeadroomFailure(bytes: ByteArray): Throwable? = try {
    HeapHeadroom.require(bytes.size.toLong() * 4)
    null
} catch (refused: NotEnoughMemoryException) {
    refused
}
