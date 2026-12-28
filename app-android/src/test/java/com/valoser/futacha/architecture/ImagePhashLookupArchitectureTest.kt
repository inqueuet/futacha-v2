package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Image NG looks at every picture of a list. Stored hashes are read only by `lookUpImagePhashes` (through
 * `storedImagePhashReader`), and every fetch of hashes is `findImagePhashes`, fed from its answer, which tries all the
 * unknown ones in one pass. Before, every mode cut its list to 256 pictures first, so a stored NG match at the 257th
 * picture was never hidden in the futacha, futaber, toshiaki and MIX catalogs, the toshiaki thread or its gallery; later
 * a pass fetched 256 of the unknown ones, and the rest were shown until the thread was opened again.
 *
 * A hash is compared with the rules' only by `SimilarPictures`, which remembers its answers and judges a list off the
 * main thread: each place compared every picture with every rule again for each group of 16 that arrived.
 */
class ImagePhashLookupArchitectureTest {
    private val storeRead = Regex("""\.loadImagePhashes\(""")
    private val fetch = Regex("""\bcollectCompatImagePhashes(Concurrently)?\(""")
    private val cap = Regex("""\.take\(\s*(256|[A-Z_]*PHASH[A-Z_]*)\s*\)|\.take\(TOSHIAKI_CATALOG_PHASH""")

    @Test fun storedHashesAreReadOnlyByTheLookup() {
        val callers = ProductionCode.files.filter { storeRead.containsMatchIn(it.text) }.map { it.nameWithExtension }.toSet()
        assertEquals(setOf("ImagePhashLookups.kt"), callers)
    }

    /**
     * Every screen's pass is `findImagePhashes`: it answers for every id of a repeated picture, tries the pictures that
     * failed after the others, publishes in groups and saves what a cut-short pass found. A caller of the collector had to
     * do each of these itself, and each left out another one.
     */
    @Test fun hashesAreFetchedOnlyByTheSharedPass() {
        val fetchers = ProductionCode.files.filter { file ->
            file.text.lines().any { fetch.containsMatchIn(it) && "fun collectCompatImagePhashes" !in it && !it.trim().startsWith("*") }
        }.map { it.nameWithExtension }.toSet()
        // ToshiakiMediaSupport.kt holds the collector: its plain form hands over to the concurrent one.
        assertEquals(setOf("ImagePhashLookups.kt", "ToshiakiMediaSupport.kt"), fetchers)
        val collector = ProductionCode.files.single { it.nameWithExtension == "ToshiakiMediaSupport.kt" }.text
        assertEquals("only the plain form's own hand-over", 1, collector.lines().count { fetch.containsMatchIn(it) && "fun " !in it && !it.trim().startsWith("*") })
        val passes = ProductionCode.files.sumOf { file -> Regex("""(?<!fun )\bfindImagePhashes\(""").findAll(file.text).count() }
        // futacha, futaber, toshiaki and MIX catalogs, the window over several あいもげ boards, and the one for threads, viewers and
        // galleries (judgeCompatPictures).
        assertEquals(6, passes)
    }

    private val compared = Regex("""\bisSimilar\(""")

    @Test fun aPictureIsComparedWithTheRulesOnlyByTheSharedMatcher() {
        val places = ProductionCode.files.filter { file ->
            file.text.lines().any { compared.containsMatchIn(it) && "fun isSimilar(" !in it && !it.trim().startsWith("*") }
        }.map { it.nameWithExtension }.toSet()
        assertEquals(setOf("SimilarPictures.kt"), places)
        assertTrue(compared.containsMatchIn("rules.any { ClassicImagePhash.isSimilar(hash, it.normalizedValue, threshold) }"))
    }

    /** No list of pictures drops the repeated ones before the lookup: only the first post of a repeated picture was hidden. */
    @Test fun noPictureListDropsTheRepeatedOnes() {
        val found = ProductionCode.files.filter { "phash" in it.text.lowercase() }.flatMap { file ->
            Regex("""(?s)fun \w*Phash\w*Candidates\(.*?(?=\n\n|\z)""").findAll(file.text).map { file.nameWithExtension to it.value }
        }
        assertTrue("no list of candidates found", found.size >= 2)
        assertEquals(emptyList<String>(), found.filter { ".distinct" in it.second }.map { it.first })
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
