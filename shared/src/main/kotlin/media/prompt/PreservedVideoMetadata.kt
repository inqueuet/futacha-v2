package com.valoser.futacha.shared.media.prompt

import com.valoser.futacha.shared.util.decodeStored
import kotlinx.serialization.Serializable
import kotlinx.serialization.Required
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64

internal const val PRESERVED_VIDEO_METADATA_KEY = "com.valoser.futacha.generation"
internal const val LEGACY_PRESERVED_VIDEO_METADATA_KEY = "com.valoser.toshikari.generation"
internal const val MAX_PRESERVED_VIDEO_METADATA_BYTES = 2 * 1024 * 1024
internal const val VIDEO_PRESERVATION_SCAN_BUDGET = 8 * 1024 * 1024
internal fun isPreservedVideoMetadataKey(key: String) = key == PRESERVED_VIDEO_METADATA_KEY || key == LEGACY_PRESERVED_VIDEO_METADATA_KEY

/**
 * The source tags a mosaic export carries forward (MED-01): only the generation tags the reader interprets, plus XMP,
 * which holds the AI source declaration - rebuilt from that declaration alone (F-7 / S-4, below). Location (com.apple.quicktime.location.ISO6709), make, model, software,
 * creation date and every other tag are dropped. Playback needs none of them: rotation, duration and timing live in
 * the encoder's own boxes, which the appended moov does not touch.
 */
private val PRESERVABLE_VIDEO_GENERATION_KEYS = setOf(
    "prompt", "com.apple.quicktime.prompt", "parameters", "workflow",
    "comment", "©cmt", "com.apple.quicktime.comment",
    "description", "©des", "com.apple.quicktime.description",
    "com.adobe.xmp"
)
internal fun isPreservableVideoGenerationKey(key: String) = key.lowercase() in PRESERVABLE_VIDEO_GENERATION_KEYS

/** An unsigned source record. Reading this schema is not prompt/AI interpretation. */
@Serializable
internal data class PreservedVideoMetadata(
    @Required val version: Int = 1,
    // Retain Toshikari's previous opaque serialization verbatim; do not interpret it during export.
    val generation: String? = null,
    @Required val fields: List<Field> = emptyList(),
    @Required val sourceC2pa: List<String> = emptyList(),
    @Required val edits: List<Edit> = emptyList()
) {
    @Serializable data class Field(val key: String, val value: String)
    @Serializable data class Edit(
        val operation: String = "mosaic", val application: String = "Futacha", val atUtc: String, val regionCount: Int
    )

    fun encode(): String {
        validate()
        return codec.encodeToString(serializer(), this).also {
            require(it.encodeToByteArray().size <= MAX_PRESERVED_VIDEO_METADATA_BYTES) { "元動画の生成情報が保存上限を超えています" }
        }
    }

    private fun validate() {
        require(version == 1 && fields.size <= 256 && sourceC2pa.size <= 64 && edits.size <= 128)
        require(fields.none { isPreservedVideoMetadataKey(it.key) }) { "生成情報の保存記録が入れ子になっています" }
        require(edits.all { it.operation == "mosaic" && it.application.isNotBlank() && it.application.length <= 128 &&
            it.atUtc.length in 1..64 && it.regionCount in 1..16 })
        require(sourceC2pa.all { it.length <= MAX_PRESERVED_VIDEO_METADATA_BYTES && runCatching { Base64.decode(it) }.isSuccess })
    }

    companion object {
        private val codec = Json { encodeDefaults = true; explicitNulls = false }
        fun decode(text: String): PreservedVideoMetadata? = try {
            require(text.encodeToByteArray().size <= MAX_PRESERVED_VIDEO_METADATA_BYTES)
            // Opaque JSON strings can contain braces. Only structural nesting is counted.
            var depth = 0; var quoted = false; var escaped = false
            text.forEach { char ->
                if (quoted) {
                    if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
                } else when (char) {
                    '"' -> quoted = true
                    '{', '[' -> { depth++; require(depth <= 12) }
                    '}', ']' -> { depth--; require(depth >= 0) }
                }
            }
            require(!quoted && depth == 0)
            codec.decodeStored(serializer(), text).also { it.validate() }
        } catch (_: IllegalArgumentException) { null }

        /**
         * F-7 / S-4 (owner 2026-12-06: 「位置・機器を落とす」): the source's XMP and C2PA manifests are not carried as
         * they are - they can hold the place (`exif:GPS*`, `stds.exif`), the device, the author and file paths. The only
         * thing kept from them is the AI source declaration (IPTC DigitalSourceType), rebuilt as a one-property XMP; a
         * signed manifest cannot be cut down, so the manifests themselves go.
         */
        private fun withoutPlaceOrDevice(fields: List<Field>, c2pa: List<ByteArray>): List<Field> {
            val xmp = fields.filter { it.key.equals(XMP_KEY, ignoreCase = true) }
            val declaration = xmp.firstNotNullOfOrNull { field ->
                field.value.takeIf { "DigitalSourceType" in it }?.let { DIGITAL_SOURCE_TYPE.find(it)?.value }
            } ?: c2pa.firstNotNullOfOrNull { DIGITAL_SOURCE_TYPE.find(String(it, Charsets.ISO_8859_1))?.value }
            val rest = fields.filterNot { it.key.equals(XMP_KEY, ignoreCase = true) }
            return if (declaration == null) rest else rest + Field(XMP_KEY, declarationXmp(declaration))
        }

        private const val XMP_KEY = "com.adobe.xmp"
        private val DIGITAL_SOURCE_TYPE = Regex("""https?://cv\.iptc\.org/newscodes/digitalsourcetype/[A-Za-z]+""")

        internal fun declarationXmp(uri: String): String =
            """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""" +
                """<rdf:Description rdf:about="" xmlns:Iptc4xmpExt="http://iptc.org/std/Iptc4xmpExt/2008-02-29/" """ +
                """Iptc4xmpExt:DigitalSourceType="$uri"/></rdf:RDF></x:xmpmeta>"""

        fun fromScan(scan: VideoMetadataScan): PreservedVideoMetadata {
            require(scan.coverage in setOf(MetadataCoverage.MP4_METADATA, MetadataCoverage.WEBM_METADATA) &&
                scan.limitations.all { it == MetadataLimitation.C2PA }) {
                "元動画の生成情報を最後まで読み取れませんでした。情報を保持して保存するため、別の元ファイルを選んでください"
            }
            val previous = scan.fields.filter { isPreservedVideoMetadataKey(it.key) }
            if (previous.isNotEmpty()) {
                require(previous.size == 1) { "元動画の生成情報の保存記録が重複しています" }
                val record = requireNotNull(decode(previous.single().value)) { "元動画に保存された生成情報を読み取れません" }
                // An export written before MED-01 may still carry the source's location or device tags, and one
                // written before F-7 the source's whole XMP and manifests.
                val manifests = record.sourceC2pa.mapNotNull { runCatching { Base64.decode(it) }.getOrNull() }
                return record.copy(
                    fields = withoutPlaceOrDevice(record.fields.filter { isPreservableVideoGenerationKey(it.key) }, manifests),
                    sourceC2pa = emptyList(),
                )
            }
            return PreservedVideoMetadata(
                fields = withoutPlaceOrDevice(
                    scan.fields.filter { isPreservableVideoGenerationKey(it.key) }.map { Field(it.key, it.value) }.distinct(),
                    scan.sourceC2pa,
                ),
                sourceC2pa = emptyList(),
            )
        }
    }
}
