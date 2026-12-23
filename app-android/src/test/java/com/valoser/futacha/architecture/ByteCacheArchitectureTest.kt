package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Byte arrays kept in a map that outlives a call (a property) are kept by the shared `SizedLru`, under a limit of bytes
 * as well as of entries: the futaber wallpapers' cache counted entries only, and four 8 MB pictures stayed for the life of
 * the process beside the image loader's decoded ones. A map made inside a function (gathered and returned) is not kept.
 */
class ByteCacheArchitectureTest {
    @Test fun keptBytesHaveALimitOfBytes() {
        val found = ProductionCode.files.flatMap { file -> keptByteMaps(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals("maps of byte arrays kept by count only", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            internal class FutaberWallpaperBytesCache(private val capacity: Int) {
                private val entries = LinkedHashMap<String, ByteArray>()
            }
            private val pictures: MutableMap<String, ByteArray> = mutableMapOf()
            fun gather(): Map<String, ByteArray> { val out = HashMap<String, ByteArray>(); return out }
        """.trimIndent()
        assertEquals(listOf("entries", "pictures"), keptByteMaps(earlier))
        val later = """
            private val entries = SizedLru<String, ByteArray>(4, 12L shl 20) { _, bytes -> bytes.size.toLong() }
        """.trimIndent()
        assertEquals(emptyList<String>(), keptByteMaps(later))
    }

    private companion object {
        private val PROPERTY = Regex(
            """(?m)^(?:[ \t]{0,4}|\t?)(?:(?:private|internal|public|protected)\s+)?(?:val|var)\s+(\w+)\s*(?::\s*[\w.]*Map<[^=\n]*ByteArray>)?\s*=\s*(?:[\w.]*(?:HashMap|LinkedHashMap|TreeMap|ConcurrentHashMap|mutableMapOf|hashMapOf|linkedMapOf)\s*<[^>\n]*ByteArray>|mutableMapOf\(\)|hashMapOf\(\)|linkedMapOf\(\))""",
        )

        /** The names of properties (top level or one indent: a class's member) that hold a map of byte arrays. */
        fun keptByteMaps(source: String): List<String> =
            PROPERTY.findAll(blankCommentsAndStrings(source))
                .filter { "ByteArray" in it.value }
                .map { it.groupValues[1] }.toList()
    }
}
