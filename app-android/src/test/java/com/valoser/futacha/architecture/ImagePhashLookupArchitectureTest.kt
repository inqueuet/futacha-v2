package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Image NG limits what it fetches, never what it knows. Stored hashes are read only by `lookUpImagePhashes` (through
 * `storedImagePhashReader`), which reads them for every picture of the list and cuts only the unknown ones to the fetch
 * limit; every fetch of hashes is fed from its answer. Before, every mode cut its list to 256 pictures first, so a stored
 * NG match at the 257th picture was never hidden in the futacha, futaber, toshiaki and MIX catalogs, the toshiaki
 * thread or its gallery.
 */
class ImagePhashLookupArchitectureTest {
    private val storeRead = Regex("""\.loadImagePhashes\(""")
    private val fetch = Regex("""\bcollectCompatImagePhashes(Concurrently)?\(""")
    private val cap = Regex("""\.take\(\s*(256|[A-Z_]*PHASH[A-Z_]*)\s*\)|\.take\(TOSHIAKI_CATALOG_PHASH""")

    @Test fun storedHashesAreReadOnlyByTheLookup() {
        val callers = ProductionCode.files.filter { storeRead.containsMatchIn(it.text) }.map { it.nameWithExtension }.toSet()
        assertEquals(setOf("ImagePhashLookups.kt"), callers)
    }

    @Test fun everyFetchOfHashesIsFedByTheLookup() {
        var fetches = 0
        for (file in ProductionCode.files) {
            val lines = file.text.lines()
            lines.forEachIndexed { index, line ->
                if (!fetch.containsMatchIn(line) || "fun collectCompatImagePhashes" in line) return@forEachIndexed
                val before = lines.subList(maxOf(0, index - 40), index).joinToString("\n")
                // The plain collector's own body hands over to the concurrent one.
                if ("fun collectCompatImagePhashes(" in before && "lookUpImagePhashes(" !in before) return@forEachIndexed
                fetches++
                assertTrue("${file.nameWithExtension}:${index + 1} fetches without the lookup", "lookUpImagePhashes(" in before)
                assertTrue("${file.nameWithExtension}:${index + 1} fetches more than the lookup's toFetch", ".toFetch" in before)
            }
        }
        // futacha, futaber, toshiaki and MIX catalogs, the toshiaki thread, and the gallery's two: none means nothing was looked at.
        assertEquals(7, fetches)
    }

    @Test fun noImageNgListIsCutBeforeTheLookup() {
        // The files that handle image hashes (a 256 elsewhere, such as a regex check, is no image NG list).
        val imageNg = ProductionCode.files.filter { it.nameWithExtension != "ImagePhashLookups.kt" && "phash" in it.text.lowercase() }
        assertTrue(imageNg.size >= 6)
        val found = imageNg.flatMap { file ->
            file.text.lines().mapIndexedNotNull { index, line -> if (cap.containsMatchIn(line)) "${file.nameWithExtension}:${index + 1}" else null }
        }
        assertEquals(emptyList<String>(), found)
        // The rule sees the earlier forms.
        assertTrue(cap.containsMatchIn("items.take(256).mapNotNull {"))
        assertTrue(cap.containsMatchIn(".take(TOSHIAKI_THREAD_PHASH_MAX_CANDIDATES)"))
        assertTrue(cap.containsMatchIn(".take(FUTABER_CATALOG_PHASH_MAX_CANDIDATES)"))
    }
}
