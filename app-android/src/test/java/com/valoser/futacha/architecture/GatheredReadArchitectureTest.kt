package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A whole file or stream is read into memory only through the shared bounded read (util/BoundedRead.kt): with the size
 * known it makes the array once at that size, and without it it joins its pieces once, its memory checked first. A loop
 * of its own that reads into an okio `Buffer` and copies it out with `readByteArray()` needs twice the size with no
 * check (a history archive's 32 MiB payload took 64 MiB); one is written only where [KEPT] says why.
 */
class GatheredReadArchitectureTest {
    @Test fun aWholeReadIsGatheredOnlyByTheSharedPart() {
        val found = ProductionCode.files.filter { it.nameWithExtension != "BoundedRead.kt" }.flatMap { file ->
            gatheredReads(file.text).map { "${file.nameWithExtension}#$it" }
        }.toSet()
        assertEquals("reads gathered into a buffer and copied out, outside the shared part", emptySet<String>(), found - KEPT.keys)
        assertEquals("places listed that are no longer there", emptySet<String>(), KEPT.keys - found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            internal suspend fun FileSystem.readHistoryArchiveBytes(path: String, maxBytes: Long): Result<ByteArray> =
                readByteStream(path) { source ->
                    val out = okio.Buffer()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val count = source.read(chunk, 0, chunk.size)
                        if (count < 0) break
                        out.write(chunk, 0, count)
                    }
                    out.readByteArray()
                }
            fun build(parts: List<String>): ByteArray {
                val out = Buffer()
                parts.forEach { out.writeUtf8(it) }
                return out.readByteArray()
            }
        """.trimIndent()
        assertEquals(listOf("readHistoryArchiveBytes"), gatheredReads(earlier))
    }

    private companion object {
        /** Gathered reads kept, and why. */
        val KEPT = mapOf(
            "FutachaHttp.kt#readBytesCapped" to "the HTTP part's whole read of a body, limited and read on IO in its own pieces",
            "ImagePickerSupport.kt#readUnknownSizePickedFile" to "a picked file of no known size, read through the picker's own " +
                "piece reader within its limit (the next to move onto the shared part)",
            "PngGenerationMetadataReader.kt#inflateBounded" to "inflated picture metadata, within its small budget",
            "Mp4GenerationMetadataWriter.kt#clean" to "builds the edited moov box from one already in memory, within its cap: not a read",
        )

        private val FUNCTION = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""")

        /** The functions of [source] that read a source into a `Buffer` and copy it out whole. */
        fun gatheredReads(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            val starts = FUNCTION.findAll(code).toList()
            return starts.mapIndexedNotNull { index, start ->
                val body = code.substring(start.range.last, starts.getOrNull(index + 1)?.range?.first ?: code.length)
                val gathers = Regex("""\bBuffer\(\)""").containsMatchIn(body) && ".readByteArray()" in body
                val reads = Regex("""\.read\(|\bcopyTo\w*\(|readByteStream\(|\bwhile\s*\(""").containsMatchIn(body)
                start.groupValues[1].takeIf { gathers && reads }
            }
        }
    }
}
