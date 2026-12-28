package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.text.replaceEach
import com.valoser.futacha.shared.text.REGEX_ANY
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.text.REGEX_WORD
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.stripCompatLocationOnly
import com.valoser.futacha.shared.util.CompatPostImageFormat
import com.valoser.futacha.shared.util.detectCompatPostImageFormat

/**
 * [video] without its location metadata, in place and of the same size, so nothing is re-encoded and no offset moves:
 * - a file that starts as ISO base media (whatever its name): the location boxes renamed `free` and zeroed;
 * - then every video (WebM, a box tree that does not read, a name that hides the kind): ISO 6709 coordinates zeroed and
 *   the GPS and place fields of any XMP packet blanked ([scrubVideoLocationText]) - the XMP `uuid` box of an MP4 included.
 *   A file whose boxes do not read is scrubbed this way too (it went as it was before). Places kept as numbers in a timed
 *   metadata track (some action cameras') are not looked for: such a video keeps them.
 * - a WebM/Matroska file (EBML): also the value of every tag whose name is a place (`LOCATION`, `RECORDING_LOCATION`,
 *   GPS, latitude, longitude, coordinates), whatever its form ([scrubMatroskaLocationTags]). Only ISO 6709 text was
 *   found before, so `LOCATION=35.5, 139.5` went as it was (owner's check, 2026-12-07).
 * SanitizedAttachment step 2: a file whose content is a JPEG, PNG, WebP or GIF (a picture named like a video, or
 * handwriting) goes to [stripCompatLocationOnly]'s picture strip before any text scrub (7a, N3).
 */
internal fun stripCompatVideoLocation(video: ImageData): ImageData {
    if (detectCompatPostImageFormat(video.bytes) != CompatPostImageFormat.OTHER) return stripCompatLocationOnly(video)
    var bytes = video.bytes
    if (looksLikeIsoBmff(bytes)) bytes = stripIsoBmffLocation(bytes) ?: bytes
    // Gemini 12-07 r2 R2-M02: a copy made for the boxes is scrubbed as it is, not copied again (a 30 MB Motion Photo
    // went through four copies at once).
    if (looksLikeEbml(bytes)) bytes = scrubMatroskaLocationTags(bytes, inPlace = bytes !== video.bytes)
    bytes = scrubVideoLocationText(bytes, inPlace = bytes !== video.bytes)
    return if (bytes === video.bytes) video else video.copy(bytes = bytes)
}

internal fun looksLikeEbml(bytes: ByteArray): Boolean =
    bytes.size >= 4 && bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() && bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()

private const val EBML_TAG_NAME = 0x45A3L

private const val EBML_TAG_STRING = 0x4487L

private const val EBML_TAG_BINARY = 0x4485L

/** A tag or key whose name is a place: a Matroska `TagName`, or a QuickTime `keys` name (upper-cased first). */
private val PLACE_TAG_NAME = Regex("LOCATION|GPS|LATITUDE|LONGITUDE|COORDINATE")

/**
 * [bytes] (a Matroska/WebM file) with the value of every `SimpleTag` whose `TagName` names a place replaced in place:
 * a `TagString` by spaces (still a string), a `TagBinary` by zeros. Every `SimpleTag` is looked for wherever it is (a
 * nested one too); one whose children do not read exactly within it is not taken for one. Returns [bytes] itself when
 * nothing changed; [inPlace]: [bytes] is the caller's own copy.
 */
internal fun scrubMatroskaLocationTags(bytes: ByteArray, inPlace: Boolean = false): ByteArray {
    var out: ByteArray? = null
    fun target(): ByteArray = out ?: (if (inPlace) bytes else bytes.copyOf()).also { out = it }
    var i = 4
    while (i + 2 < bytes.size) {
        if (bytes[i] != 0x67.toByte() || bytes[i + 1] != 0xC8.toByte()) { i++; continue }
        val size = ebmlVint(bytes, i + 2, isId = false)
        if (size == null || size.second < 0) { i++; continue }
        val start = i + 2 + size.first
        val end = start.toLong() + size.second
        if (end > bytes.size) { i++; continue }
        var p = start
        var name: String? = null
        val values = mutableListOf<Triple<Int, Int, Boolean>>()
        var readable = true
        while (p < end) {
            val id = ebmlVint(bytes, p, isId = true) ?: run { readable = false; null } ?: break
            val length = ebmlVint(bytes, p + id.first, isId = false)
            if (length == null || length.second < 0) { readable = false; break }
            val body = p + id.first + length.first
            val stop = body.toLong() + length.second
            if (stop > end) { readable = false; break }
            when (id.second) {
                EBML_TAG_NAME -> name = String(bytes, body, length.second.toInt(), Charsets.UTF_8)
                EBML_TAG_STRING -> values += Triple(body, stop.toInt(), true)
                EBML_TAG_BINARY -> values += Triple(body, stop.toInt(), false)
            }
            p = stop.toInt()
        }
        if (readable && p.toLong() == end && name != null && PLACE_TAG_NAME.containsMatchIn(name.uppercase())) {
            for ((from, to, text) in values) {
                val blank = if (text) ' '.code.toByte() else 0
                // A value that is already blank is not touched: copying it anyway made the check after the strip see a
                // change every time, so a stripped WebM/MKV was taken for one with a place left (audit 2026-12-08 S09-01).
                if ((from until to).all { bytes[it] == blank }) continue
                target().fill(blank, from, to)
            }
        }
        i += 2 // nested SimpleTags are found by the same walk
    }
    return out ?: bytes
}

/** An EBML variable-length integer at [at]: its length in bytes and its value (an ID keeps its marker bit), or null. */
private fun ebmlVint(b: ByteArray, at: Int, isId: Boolean): Pair<Int, Long>? {
    if (at >= b.size) return null
    val first = b[at].toInt() and 0xFF
    if (first == 0) return null
    val length = Integer.numberOfLeadingZeros(first) - 23
    if (length > (if (isId) 4 else 8) || at + length > b.size) return null
    var value = if (isId) first.toLong() else (first and (0xFF shr length)).toLong()
    for (k in 1 until length) value = (value shl 8) or (b[at + k].toLong() and 0xFF)
    if (!isId && value == (1L shl (7 * length)) - 1) return null // unknown size
    return length to value
}

private val ISO_BMFF_FIRST_BOXES = setOf("ftyp", "moov", "mdat", "free", "skip", "wide", "pnot")

/** True when [bytes] starts with a box an MP4/QuickTime file starts with. */
internal fun looksLikeIsoBmff(bytes: ByteArray): Boolean =
    bytes.size >= 8 && String(bytes, 4, 4, Charsets.ISO_8859_1) in ISO_BMFF_FIRST_BOXES

/**
 * [bytes] with every ISO 6709 coordinate (`+35.6895+139.6917+040.0/`, two decimals at least, as phones write them in
 * QuickTime, Matroska and MP4 tags) zeroed, and the GPS and place fields of every XMP packet replaced by spaces (still
 * well-formed: whitespace between attributes or elements). Returns [bytes] itself when there is none. The AI-edit
 * declaration and every other XMP field stay. [inPlace]: [bytes] is the caller's own copy, changed as it is.
 */
internal fun scrubVideoLocationText(bytes: ByteArray, inPlace: Boolean = false): ByteArray {
    var out: ByteArray? = null
    fun target(): ByteArray = out ?: (if (inPlace) bytes else bytes.copyOf()).also { out = it }
    // Gemini 12-07 H-03: the XMP packets first, then the coordinates over the result - the other order wrote each
    // packet back from the original bytes and brought back a coordinate zeroed in it. Inside a packet a coordinate is
    // replaced by spaces (a NUL is not allowed in XML 1.0), elsewhere by zeros as before.
    val packets = xmpPackets(bytes)
    for ((start, end) in packets) {
        val packet = String(bytes, start, end - start, Charsets.ISO_8859_1)
        val blanked = blankXmpLocation(packet)
        if (blanked != packet) blanked.toByteArray(Charsets.ISO_8859_1).copyInto(target(), start)
    }
    val source = out ?: bytes
    var i = 0
    while (i < source.size) {
        val c = source[i]
        if (c == '+'.code.toByte() || c == '-'.code.toByte()) {
            val end = iso6709End(source, i)
            if (end > 0) {
                val inPacket = packets.any { (start, stop) -> i >= start && end <= stop }
                target().fill(if (inPacket) ' '.code.toByte() else 0, i, end)
                i = end
                continue
            }
        }
        i++
    }
    return out ?: bytes
}

/** The end (exclusive, after the `/`) of an ISO 6709 point starting at [start], or -1. */
private fun iso6709End(b: ByteArray, start: Int): Int {
    var p = start
    fun digits(min: Int, max: Int): Boolean {
        var n = 0
        while (p < b.size && n < max && b[p] in '0'.code.toByte()..'9'.code.toByte()) { p++; n++ }
        return n >= min
    }
    fun fraction(): Boolean {
        if (p >= b.size || b[p] != '.'.code.toByte()) return false
        p++
        return digits(2, 12)
    }
    fun sign(): Boolean = p < b.size && (b[p] == '+'.code.toByte() || b[p] == '-'.code.toByte()).also { if (it) p++ }
    if (!sign() || !digits(2, 2) || !fraction()) return -1
    if (!sign() || !digits(3, 3) || !fraction()) return -1
    val beforeAltitude = p
    if (sign()) { if (!digits(1, 6)) return -1; if (p < b.size && b[p] == '.'.code.toByte()) { p++; digits(0, 12) } } else p = beforeAltitude
    if (p + 3 <= b.size && b[p] == 'C'.code.toByte() && b[p + 1] == 'R'.code.toByte() && b[p + 2] == 'S'.code.toByte()) {
        while (p < b.size && p - start < 96 && b[p] != '/'.code.toByte()) p++
    }
    if (p >= b.size || b[p] != '/'.code.toByte()) return -1
    return p + 1
}

private val XMP_START = "<x:xmpmeta".toByteArray(Charsets.ISO_8859_1)

private val XMP_END = "</x:xmpmeta>".toByteArray(Charsets.ISO_8859_1)

/** The [start, end) of each `x:xmpmeta` element in [b]. */
private fun xmpPackets(b: ByteArray): List<Pair<Int, Int>> {
    val packets = mutableListOf<Pair<Int, Int>>()
    var from = 0
    while (true) {
        val start = indexOf(b, XMP_START, from)
        if (start < 0) break
        val close = indexOf(b, XMP_END, start)
        if (close < 0) break
        packets += start to close + XMP_END.size
        from = close + XMP_END.size
    }
    return packets
}

private fun indexOf(b: ByteArray, needle: ByteArray, from: Int): Int {
    var i = from
    val last = b.size - needle.size
    outer@ while (i <= last) {
        for (j in needle.indices) if (b[i + j] != needle[j]) { i++; continue@outer }
        return i
    }
    return -1
}

/**
 * XMP names that hold where: every `GPS*` (exif, exifEX, any prefix, any case: `drone-dji:GpsLatitude`), IPTC's
 * locations, the city/state/country, `xmpDM:shotLocation`, and latitude/longitude names (`geo:lat`, `geo:long`).
 */
// Gemini 12-07 r2 R2-M03: never a namespace declaration (`xmlns:City="..."`).
private const val XMP_LOCATION_NAME =
    """(?!xmlns:)[A-Za-z][${REGEX_WORD}.-]*:(?:GPS[${REGEX_WORD}]*|Location[${REGEX_WORD}]*|LocationCreated|LocationShown|City|State|Country[${REGEX_WORD}]*|Sublocation|ProvinceState|WorldRegion|shotLocation[${REGEX_WORD}]*|Lat|Lon|Long|Latitude|Longitude)"""

private val XMP_LOCATION_ATTRIBUTE = Regex("""[${REGEX_SPACE}]$XMP_LOCATION_NAME[${REGEX_SPACE}]*=[${REGEX_SPACE}]*(?:"[^"]*"|'[^']*')""", RegexOption.IGNORE_CASE)

/** Gemini 12-07 r2 R2-M03: the tag's name ends there (`\b` also ended it at a `-` or `.`: `<ns:State-Changed/>`). */
private const val XMP_NAME_END = """(?=[${REGEX_SPACE}/>])"""

/** A start tag's attributes, quoted values read whole, not ending in `/` (Gemini 12-07 H-04). */
private const val XMP_ATTRIBUTES = """(?:[^>"'/]|"[^"]*"|'[^']*'|/(?!>))*"""

private val XMP_LOCATION_EMPTY_ELEMENT = Regex("""<($XMP_LOCATION_NAME)$XMP_NAME_END$XMP_ATTRIBUTES/>""", RegexOption.IGNORE_CASE)

private val XMP_LOCATION_ELEMENT = Regex("""<($XMP_LOCATION_NAME)$XMP_NAME_END$XMP_ATTRIBUTES>${REGEX_ANY}*?</\1[${REGEX_SPACE}]*>""", RegexOption.IGNORE_CASE)

/**
 * [packet] with each location attribute and element replaced by as many spaces, so its length stays. Gemini 12-07
 * H-04: the empty elements first, and a start tag never ends in `/>`, so an empty `<exif:GPSAltitude/>` is never read as
 * the start of an element running to a later `</exif:GPSAltitude>` (which blanked everything between them).
 */
internal fun blankXmpLocation(packet: String): String {
    var text = packet
    for (pattern in listOf(XMP_LOCATION_EMPTY_ELEMENT, XMP_LOCATION_ELEMENT, XMP_LOCATION_ATTRIBUTE)) {
        text = pattern.replaceEach(text) { match -> " ".repeat(match.value.length) }
    }
    return text
}

/**
 * The location boxes of an ISO base media file: `©xyz` and `loci` under `udta`, and the items of a QuickTime `meta`
 * (`keys` + `ilst`) whose key names a place: `com.apple.quicktime.location.*`, and any key with LOCATION, GPS,
 * latitude, longitude or coordinates in it whatever its form (`ffmpeg -movflags use_metadata_tags -metadata
 * LOCATION=35.5, 139.5` writes the key `LOCATION`, which went as it was: the owner's check, 2026-12-07). Returns [bytes] itself when there are none, a copy with each of them
 * turned into a zeroed `free` box of the same size, or null when the box tree cannot be read (every size is checked
 * against its parent; every step moves forward by at least a box header; depth and box count are bounded).
 */
internal fun stripIsoBmffLocation(bytes: ByteArray): ByteArray? {
    val reader = IsoBmffLocationFinder(bytes)
    if (!reader.walk(0L, bytes.size.toLong(), depth = 0)) return null
    if (reader.found.isEmpty()) return bytes
    val out = bytes.copyOf()
    for (box in reader.found) {
        FREE.copyInto(out, box.typeOffset)
        out.fill(0, box.bodyStart, box.end)
    }
    return out
}

private val FREE = "free".encodeToByteArray()

private class IsoBmffBox(val type: String, val typeOffset: Int, val bodyStart: Int, val end: Int)

private class IsoBmffLocationFinder(private val b: ByteArray) {
    val found = mutableListOf<IsoBmffBox>()
    private var boxes = 0

    private fun u32(p: Int): Long =
        ((b[p].toLong() and 0xff) shl 24) or ((b[p + 1].toLong() and 0xff) shl 16) or
            ((b[p + 2].toLong() and 0xff) shl 8) or (b[p + 3].toLong() and 0xff)

    private fun type(p: Int): String = buildString(4) { for (i in 0 until 4) append((b[p + i].toInt() and 0xff).toChar()) }

    /** The boxes in [from, to); null when a size does not fit. Fewer than 8 bytes left over (a QuickTime 0 end) are skipped. */
    private fun boxesIn(from: Long, to: Long): List<IsoBmffBox>? {
        val list = mutableListOf<IsoBmffBox>()
        var p = from
        while (to - p >= 8) {
            if (++boxes > MAX_BOXES) return null
            val at = p.toInt()
            val size32 = u32(at)
            val header: Int
            val size: Long
            when (size32) {
                1L -> {
                    if (to - p < 16) return null
                    val high = u32(at + 8)
                    if (high != 0L) return null // over 4 GiB: never in a ByteArray
                    size = u32(at + 12)
                    header = 16
                }
                0L -> { size = to - p; header = 8 }
                else -> { size = size32; header = 8 }
            }
            if (size < header || size > to - p) return null
            list += IsoBmffBox(type(at + 4), at + 4, at + header, (p + size).toInt())
            p += size
        }
        return list
    }

    fun walk(from: Long, to: Long, depth: Int, inUserData: Boolean = false): Boolean {
        if (depth > MAX_DEPTH) return false
        val children = boxesIn(from, to) ?: return false
        for (box in children) {
            when (box.type) {
                "moov", "trak" -> if (!walk(box.bodyStart.toLong(), box.end.toLong(), depth + 1, inUserData)) return false
                "udta" -> if (!walk(box.bodyStart.toLong(), box.end.toLong(), depth + 1, inUserData = true)) return false
                "meta" -> if (!meta(box, depth + 1)) return false
                XYZ, "loci" -> if (inUserData) found += box
            }
        }
        return true
    }

    /** A QuickTime `meta` (children right after the header, starting with `hdlr`) or an ISO one (a full box: 4 more bytes). */
    private fun meta(box: IsoBmffBox, depth: Int): Boolean {
        if (depth > MAX_DEPTH) return false
        val quickTime = box.end - box.bodyStart >= 8 && type(box.bodyStart + 4) == "hdlr"
        val start = if (quickTime) box.bodyStart else box.bodyStart + 4
        if (start > box.end) return false
        val children = boxesIn(start.toLong(), box.end.toLong()) ?: return false
        val locationKeys = children.firstOrNull { it.type == "keys" }?.let { keys -> locationKeyIndexes(keys) ?: return false }.orEmpty()
        for (child in children) {
            when (child.type) {
                "ilst" -> {
                    val items = boxesIn(child.bodyStart.toLong(), child.end.toLong()) ?: return false
                    for (item in items) {
                        val index = u32(item.typeOffset)
                        if (item.type == XYZ || index in locationKeys) found += item
                    }
                }
                XYZ, "loci" -> found += child
            }
        }
        return true
    }

    /** The 1-based indexes of the keys that name a place; null when the `keys` box does not read. */
    private fun locationKeyIndexes(keys: IsoBmffBox): Set<Long>? {
        var p = keys.bodyStart + 4 // version and flags
        if (keys.end - p < 4) return null
        val count = u32(p)
        p += 4
        if (count > MAX_BOXES) return null
        val indexes = mutableSetOf<Long>()
        for (index in 1..count) {
            if (keys.end - p < 8) return null
            val size = u32(p)
            if (size < 8 || size > keys.end - p) return null
            val name = b.copyOfRange(p + 8, p + size.toInt()).decodeToString()
            if (name.startsWith("com.apple.quicktime.location.") || PLACE_TAG_NAME.containsMatchIn(name.uppercase())) indexes += index
            p += size.toInt()
        }
        return indexes
    }

    private companion object {
        const val XYZ = "©xyz"
        const val MAX_DEPTH = 16
        const val MAX_BOXES = 100_000
    }
}
