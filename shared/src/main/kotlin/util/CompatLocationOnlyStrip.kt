package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.CompatLocationCheck
import com.valoser.futacha.shared.util.CompatPostImageFormat
import com.valoser.futacha.shared.util.blankXmpLocation
import com.valoser.futacha.shared.util.compatLocationCheck
import com.valoser.futacha.shared.util.detectCompatPostImageFormat
import com.valoser.futacha.shared.util.stripCompatLocationChecked
import com.valoser.futacha.shared.util.stripCompatVideoLocation

/**
 * Final audit S-1 for としあき(仮) (owner 2026-12-06: 「位置情報は消そう」, invisibly): [image] without the place it was
 * taken or filmed, and nothing else changed - same bytes count, same pixels, same orientation, same kind:
 * - a video: [stripCompatVideoLocation];
 * - a JPEG, PNG or WebP: the EXIF GPS directory removed in place ([removeTiffGpsInPlace]);
 * - every picture: the GPS and place fields of its XMP blanked ([blankXmpLocation]).
 * The kind is read from the content, not the name (SanitizedAttachment step 2, 7a: a JPEG named `x.mp4` loses its GPS
 * here), and handwriting is not passed over (N3: the app's own drawing has no EXIF, so it comes back unchanged).
 * What this cannot finish is found by [compatLocationCheck]; callers go through [stripCompatLocationChecked].
 */
internal fun stripCompatLocationOnly(image: ImageData): ImageData {
    val bytes = image.bytes
    val format = detectCompatPostImageFormat(bytes)
    if (format == CompatPostImageFormat.OTHER) return stripCompatVideoLocation(image)
    var out: ByteArray? = null
    for (tiff in exifBlocks(bytes, format)) {
        // Gemini 12-07 H-02: each block on a copy, kept only when its removal finished; a directory that does not read
        // leaves that block as it was instead of failing the attachment. Repeated while a GPSInfo entry is left (a
        // second 0x8825 entry), at most a few times.
        repeat(MAX_GPS_ENTRIES) {
            val current = out ?: bytes
            if (!tiffHasGps(current, tiff.first, tiff.last + 1)) return@repeat
            val trial = current.copyOf()
            val removed = runCatching { removeTiffGpsInPlace(trial, tiff.first, tiff.last + 1) }.getOrDefault(false)
            if (!removed) return@repeat
            out = trial
        }
    }
    val xmpScrubbed = scrubXmpOnly(out ?: bytes)
    var result = if (xmpScrubbed !== (out ?: bytes)) xmpScrubbed else out
    // Gemini 12-07 H-01: a PNG chunk whose data changed gets its CRC again.
    if (result != null && format == CompatPostImageFormat.PNG) result = withPngCrcsFixed(bytes, result)
    // Gemini 12-07 M-06: a Motion Photo carries its video after the JPEG, with the video's own place.
    if (format == CompatPostImageFormat.JPEG) {
        val current = result ?: bytes
        val video = embeddedIsoBmffStart(current)
        if (video > 0) {
            val part = current.copyOfRange(video, current.size)
            val stripped = runCatching { stripCompatVideoLocation(image.copy(bytes = part, fileName = "motion.mp4")).bytes }.getOrNull()
            if (stripped != null && stripped !== part && stripped.size == part.size) {
                result = (if (result != null) result else bytes.copyOf()).also { stripped.copyInto(it, video) }
            }
        }
    }
    return if (result == null) image else image.copy(bytes = result)
}

/**
 * Gemini 12-07 r2 R2-M05: whether a place is still found in [image] (or it cannot be checked). Since SanitizedAttachment
 * step 2 this is [compatLocationCheck]: every kind by its content, the handwriting flag not trusted.
 */
internal fun compatLocationLeft(image: ImageData): Boolean = compatLocationCheck(image) != CompatLocationCheck.NONE

/** Whether an EXIF block of the picture holds a GPSInfo entry (or cannot be read for one). */
internal fun compatExifHasGps(bytes: ByteArray, format: CompatPostImageFormat): Boolean =
    exifBlocks(bytes, format).any { runCatching { tiffHasGps(bytes, it.first, it.last + 1) }.getOrDefault(true) }

/** Whether an XMP packet (the same wrapping [scrubXmpOnly] looks for) has a GPS or place field with a value. */
internal fun compatXmpHasLocation(bytes: ByteArray): Boolean = scrubXmpOnly(bytes) !== bytes

/** Whether the TIFF at [start, end) of [b] has a GPSInfo entry in IFD0. */
internal fun compatTiffHasGps(b: ByteArray, start: Int, end: Int): Boolean = runCatching { tiffHasGps(b, start, end) }.getOrDefault(true)

/**
 * Where an MP4 appended to a JPEG starts (a Motion Photo: Google's right after the image, Samsung's after a
 * `MotionPhoto_Data` mark), or -1: an `ftyp` box with a plausible size and a printable brand after the image's start.
 * Gemini 12-07 r2 R2-H3: looked for only after the image's end (EOI), and the box after `ftyp` must be one an MP4 has
 * (or the file ends there): a chance `ftyp` inside the image is never taken for a video.
 */
internal fun embeddedIsoBmffStart(b: ByteArray): Int {
    val ftyp = "ftyp".toByteArray(Charsets.ISO_8859_1)
    var from = jpegEnd(b).takeIf { it > 0 }?.plus(4) ?: return -1
    while (true) {
        val i = indexOfBytes(b, ftyp, from).takeIf { it >= 0 } ?: return -1
        val size = be32At(b, i - 4)
        val brandPrintable = i + 8 <= b.size && (i + 4 until i + 8).all { b[it] in 0x20..0x7e }
        val next = i - 4 + size
        if (size in 16..256 && size % 4 == 0 && next <= b.size && brandPrintable && followedByMp4Box(b, next)) return i - 4
        from = i + 1
    }
}

private val MP4_TOP_BOXES = setOf("moov", "mdat", "free", "skip", "wide", "uuid", "meta", "pdin", "moof", "styp", "sidx")

private fun followedByMp4Box(b: ByteArray, at: Int): Boolean {
    if (at == b.size) return true
    if (at + 8 > b.size) return false
    val size = be32At(b, at).toLong() and 0xffffffffL
    val type = String(b, at + 4, 4, Charsets.ISO_8859_1)
    return type in MP4_TOP_BOXES && (size == 0L || size == 1L || (size >= 8 && at + size <= b.size))
}

private fun be32At(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 24) or ((b[i + 1].toInt() and 0xff) shl 16) or
    ((b[i + 2].toInt() and 0xff) shl 8) or (b[i + 3].toInt() and 0xff)

/** Just after the JPEG's end marker (EOI), found by walking its segments and scans, or -1 when it cannot be read. */
internal fun jpegEnd(b: ByteArray): Int {
    if (b.size < 4 || (b[0].toInt() and 0xff) != 0xFF || (b[1].toInt() and 0xff) != 0xD8) return -1
    var p = 2
    while (p + 1 < b.size) {
        if ((b[p].toInt() and 0xff) != 0xFF) return -1
        val marker = b[p + 1].toInt() and 0xff
        when {
            marker == 0xFF -> { p++; continue } // fill byte
            marker == 0xD9 -> return p + 2
            marker == 0x01 || marker in 0xD0..0xD7 -> { p += 2; continue }
        }
        if (p + 4 > b.size) return -1
        val length = ((b[p + 2].toInt() and 0xff) shl 8) or (b[p + 3].toInt() and 0xff)
        if (length < 2) return -1
        p += 2 + length
        if (marker != 0xDA) continue
        // The entropy-coded data runs to the next marker that is not a stuffed 0x00 or a restart.
        while (p + 1 < b.size) {
            if ((b[p].toInt() and 0xff) == 0xFF) {
                val next = b[p + 1].toInt() and 0xff
                if (next != 0x00 && next !in 0xD0..0xD7 && next != 0xFF) break
            }
            p++
        }
    }
    return -1
}

private const val MAX_GPS_ENTRIES = 4

/**
 * [changed] (a copy of [original] with some chunk data rewritten in place) with the CRC of every chunk whose type or
 * data differ from [original] computed again; chunks that did not change keep their CRC as it was.
 */
internal fun withPngCrcsFixed(original: ByteArray, changed: ByteArray): ByteArray {
    fun be32(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 24) or ((b[i + 1].toInt() and 0xff) shl 16) or
        ((b[i + 2].toInt() and 0xff) shl 8) or (b[i + 3].toInt() and 0xff)
    var p = 8
    while (p + 12 <= changed.size) {
        val length = be32(changed, p)
        if (length < 0 || p.toLong() + 12 + length > changed.size) break
        val end = p + 8 + length
        var differs = false
        for (i in p + 4 until end) if (original[i] != changed[i]) { differs = true; break }
        if (differs) {
            val crc = java.util.zip.CRC32().apply { update(changed, p + 4, 4 + length) }.value
            for (k in 0 until 4) changed[end + k] = (crc ushr (24 - 8 * k)).toByte()
        }
        if (String(changed, p + 4, 4, Charsets.ISO_8859_1) == "IEND") break
        p = end + 4
    }
    return changed
}

/** [bytes] with the GPS and place fields of each XMP packet blanked, or [bytes] itself when there are none. */
private fun scrubXmpOnly(bytes: ByteArray): ByteArray {
    val start = "<x:xmpmeta".toByteArray(Charsets.ISO_8859_1)
    val end = "</x:xmpmeta>".toByteArray(Charsets.ISO_8859_1)
    var out: ByteArray? = null
    var from = 0
    while (true) {
        val s = indexOfBytes(bytes, start, from).takeIf { it >= 0 } ?: break
        val e = indexOfBytes(bytes, end, s).takeIf { it >= 0 } ?: break
        val stop = e + end.size
        val packet = String(bytes, s, stop - s, Charsets.ISO_8859_1)
        val blanked = blankXmpLocation(packet)
        if (blanked != packet) blanked.toByteArray(Charsets.ISO_8859_1).copyInto(out ?: bytes.copyOf().also { out = it }, s)
        from = stop
    }
    return out ?: bytes
}

private fun indexOfBytes(b: ByteArray, needle: ByteArray, from: Int): Int {
    var i = from
    val last = b.size - needle.size
    outer@ while (i <= last) {
        for (j in needle.indices) if (b[i + j] != needle[j]) { i++; continue@outer }
        return i
    }
    return -1
}

/** The ranges of the TIFF data of each EXIF block: JPEG `APP1 Exif`, PNG `eXIf`, WebP `EXIF`. */
private fun exifBlocks(b: ByteArray, format: CompatPostImageFormat): List<IntRange> {
    fun u8(i: Int) = b[i].toInt() and 0xff
    fun be32(i: Int) = (u8(i) shl 24) or (u8(i + 1) shl 16) or (u8(i + 2) shl 8) or u8(i + 3)
    fun le32(i: Int) = u8(i) or (u8(i + 1) shl 8) or (u8(i + 2) shl 16) or (u8(i + 3) shl 24)
    fun isExifHeader(i: Int) = i + 6 <= b.size && b[i] == 'E'.code.toByte() && b[i + 1] == 'x'.code.toByte() &&
        b[i + 2] == 'i'.code.toByte() && b[i + 3] == 'f'.code.toByte() && b[i + 4] == 0.toByte() && b[i + 5] == 0.toByte()
    val blocks = mutableListOf<IntRange>()
    when (format) {
        CompatPostImageFormat.JPEG -> {
            var p = 2
            while (p + 4 <= b.size && u8(p) == 0xFF) {
                val marker = u8(p + 1)
                // Gemini 12-07 M-06: fill bytes (0xFF) may come before a marker; the walk stopped at them.
                if (marker == 0xFF) { p += 1; continue }
                if (marker == 0xD9 || marker == 0xDA) break // end of image / start of scan: no more metadata
                if (marker == 0x01 || marker in 0xD0..0xD7) { p += 2; continue }
                val length = (u8(p + 2) shl 8) or u8(p + 3)
                if (length < 2 || p + 2 + length > b.size) break
                val body = p + 4
                val end = p + 2 + length
                if (marker == 0xE1 && isExifHeader(body) && end - (body + 6) >= 8) blocks += (body + 6) until end
                p = end
            }
        }
        CompatPostImageFormat.PNG -> {
            var p = 8
            while (p + 12 <= b.size) {
                val length = be32(p)
                if (length < 0 || p.toLong() + 12 + length > b.size) break
                val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
                if (type == "eXIf" && length >= 8) blocks += (p + 8) until (p + 8 + length)
                if (type == "IEND") break
                p += 12 + length
            }
        }
        CompatPostImageFormat.WEBP -> {
            var p = 12
            val riffEnd = minOf(b.size.toLong(), le32(4).toLong() + 8).toInt()
            while (p + 8 <= riffEnd) {
                val size = le32(p + 4)
                if (size < 0 || p.toLong() + 8 + size > riffEnd) break
                val type = String(b, p, 4, Charsets.ISO_8859_1)
                if (type == "EXIF") {
                    val start = if (isExifHeader(p + 8)) p + 14 else p + 8
                    if (p + 8 + size - start >= 8) blocks += start until (p + 8 + size)
                }
                p += 8 + size + (size and 1)
            }
        }
        else -> Unit
    }
    return blocks
}

private class Tiff(val b: ByteArray, val start: Int, val end: Int) {
    val little = b[start] == 'I'.code.toByte() && b[start + 1] == 'I'.code.toByte()
    val valid = end - start >= 8 && (little || (b[start] == 'M'.code.toByte() && b[start + 1] == 'M'.code.toByte()))
    fun u16(off: Int): Int {
        val p = start + off
        return if (little) (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8)
        else ((b[p].toInt() and 0xff) shl 8) or (b[p + 1].toInt() and 0xff)
    }
    fun u32(off: Int): Long {
        val p = start + off
        val v = if (little) (b[p].toLong() and 0xff) or ((b[p + 1].toLong() and 0xff) shl 8) or
            ((b[p + 2].toLong() and 0xff) shl 16) or ((b[p + 3].toLong() and 0xff) shl 24)
        else ((b[p].toLong() and 0xff) shl 24) or ((b[p + 1].toLong() and 0xff) shl 16) or
            ((b[p + 2].toLong() and 0xff) shl 8) or (b[p + 3].toLong() and 0xff)
        return v
    }
    fun fits(off: Long, length: Long) = off >= 0 && length >= 0 && off + length <= end - start

    /**
     * IFD0's entry count offset and the index of its GPSInfo (0x8825) entry, or null. Gemini 12-07 H-02: an IFD0 whose
     * next-IFD offset is cut off at the end of the data (some encoders) is read too.
     */
    fun gpsEntry(): Pair<Int, Int>? {
        if (!valid) return null
        val ifd0 = u32(4)
        if (!fits(ifd0, 2)) return null
        val count = u16(ifd0.toInt())
        if (!fits(ifd0, 2L + 12L * count)) return null
        for (i in 0 until count) if (u16(ifd0.toInt() + 2 + 12 * i) == GPS_INFO_TAG) return ifd0.toInt() to i
        return null
    }

    /** The bytes after IFD0's entries that hold its next-IFD offset: 4, or 0 when the data ends first. */
    fun nextOffsetBytes(ifd0: Int, count: Int): Int = if (fits(ifd0.toLong(), 2L + 12L * count + 4)) 4 else 0

    companion object {
        const val GPS_INFO_TAG = 0x8825
        val TYPE_SIZES = mapOf(1 to 1, 2 to 1, 3 to 2, 4 to 4, 5 to 8, 6 to 1, 7 to 1, 8 to 2, 9 to 4, 10 to 8, 11 to 4, 12 to 8)
    }
}

private fun tiffHasGps(b: ByteArray, start: Int, end: Int): Boolean = Tiff(b, start, end).gpsEntry() != null

/**
 * Removes the GPS directory of the TIFF in [b] at [start, end), in place: IFD0's GPSInfo entry goes (the entries after
 * it move up one place, the count drops by one and the freed 12 bytes after the next-IFD offset are zeroed, so no other
 * offset moves), then the GPS directory and every value it points at are zeroed. A directory that does not read is
 * left as it is, apart from the entry.
 */
internal fun removeTiffGpsInPlace(b: ByteArray, start: Int, end: Int): Boolean {
    val tiff = Tiff(b, start, end)
    val (ifd0, index) = tiff.gpsEntry() ?: return false
    // Gemini 12-07 H-02: IFD0 is read in full before anything is zeroed, and nothing that overlaps it is zeroed (a
    // malformed file whose GPS directory points into IFD0 read a count of 0 after the zeroing and failed).
    val count = tiff.u16(ifd0)
    val entriesEnd = ifd0 + 2 + 12 * count // the next-IFD offset starts here
    val nextBytes = tiff.nextOffsetBytes(ifd0, count)
    val ifd0Range = ifd0.toLong() until (entriesEnd + nextBytes).toLong()
    // Gemini 12-07 r2 Low: neither may the TIFF header or IFD1 (the thumbnail's directory) be zeroed by a GPS value or
    // directory that points into them.
    val ifd1 = if (nextBytes == 4) tiff.u32(entriesEnd) else 0L
    val ifd1Range = if (ifd1 >= 8 && tiff.fits(ifd1, 2)) {
        val ifd1Length = 2L + 12L * tiff.u16(ifd1.toInt()) + 4
        ifd1 until ifd1 + ifd1Length
    } else LongRange.EMPTY
    val kept = listOf(0L until 8L, ifd0Range, ifd1Range).filterNot { it.isEmpty() }
    fun outsideIfd0(at: Long, size: Long) = kept.all { at + size <= it.first || at >= it.last + 1 }
    val entry = ifd0 + 2 + 12 * index
    val gps = tiff.u32(entry + 8)
    if (tiff.fits(gps, 2) && outsideIfd0(gps, 2)) {
        val gpsCount = tiff.u16(gps.toInt())
        // Gemini 12-07 r2 R2-M01: a GPS directory at the very end of the TIFF may leave out its next-IFD offset.
        val gpsEntries = 2L + 12L * gpsCount
        val gpsLength = if (tiff.fits(gps, gpsEntries + 4)) gpsEntries + 4 else gpsEntries
        if (tiff.fits(gps, gpsLength) && outsideIfd0(gps, gpsLength)) {
            for (i in 0 until gpsCount) {
                val e = gps.toInt() + 2 + 12 * i
                val size = (Tiff.TYPE_SIZES[tiff.u16(e + 2)] ?: 0).toLong() * tiff.u32(e + 4)
                if (size > 4) {
                    val at = tiff.u32(e + 8)
                    if (tiff.fits(at, size) && outsideIfd0(at, size)) b.fill(0, start + at.toInt(), start + (at + size).toInt())
                }
            }
            b.fill(0, start + gps.toInt(), start + (gps + gpsLength).toInt())
        }
    }
    // Shift the entries after it and the next-IFD offset up by one entry.
    System.arraycopy(b, start + entry + 12, b, start + entry, entriesEnd + nextBytes - (entry + 12))
    b.fill(0, start + entriesEnd + nextBytes - 12, start + entriesEnd + nextBytes)
    val newCount = count - 1
    if (tiff.little) {
        b[start + ifd0] = (newCount and 0xff).toByte(); b[start + ifd0 + 1] = (newCount shr 8).toByte()
    } else {
        b[start + ifd0] = (newCount shr 8).toByte(); b[start + ifd0 + 1] = (newCount and 0xff).toByte()
    }
    return true
}
