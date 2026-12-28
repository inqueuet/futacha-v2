package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sites say different things under the same names, so a reader of one has to say what it was given. ふたボード's was read
 * as Futaba's: its 50px pictures were stretched over the catalog, and its originals' sizes kept as the thumbnails'.
 *
 * - The folders of the two thumbnails are named only in `ThumbnailAddress.kt`.
 * - A thumbnail's size is copied from another one, or is a `ThumbnailSize`, which says whose size it was made from.
 * - The readers that make a catalog's row or a post are the ones below, each tried on its site's own answer.
 */
class ThumbnailMeaningArchitectureTest {
    private val folderNamed = Regex(""""/(?:cat|thumb)/"""")
    private val sizeGiven = Regex("""(?<!val )\bthumbnail(Width|Height) = ([^,\n]+)""")
    private val sizeAllowed = Regex(
        """null|thumbnailSize\?\.(?:width|height)|(?:\w+\.)?thumbnail(?:Width|Height)(?: \?: (?:\w+\.)?thumbnail(?:Width|Height))?|""" +
            """if \(\w+\) (?:\w+\.)?(?:thumbnail(?:Width|Height)|width|height) else (?:\w+\.)?thumbnail(?:Width|Height)"""
    )
    private val rowMade = Regex("""(?<![\w.])(?:CatalogItem|Post)\(\s*\n?\s*id = """)

    /** Where the readers' answers are tried. */
    private val readers = mapOf(
        "CatalogHtmlParserCore.kt" to "CatalogHtmlParserCoreTest: Futaba's catalog",
        "ThreadHtmlParserCore.kt" to "ThreadHtmlParserCoreTest: Futaba's threads and the archives' copies",
        "AimogeJsonDecoder.kt" to "ThumbnailSizeTest and the decoder's own tests: the originals' sizes",
        "FutaboardJson.kt" to "FutaboardReadTest: the catalog's 50px picture and the thread's originals' sizes",
        "FutabaServerSearch.kt" to "the post searches: Futaba's has no picture, ふたボード's names /thumb/",
    )

    private fun String.withoutComments() = lineSequence()
        .filterNot { line -> line.trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") } }.joinToString("\n")

    private val code by lazy { ProductionCode.files.filterNot { "/mock/" in it.path || "Fixtures" in it.name }.map { it.nameWithExtension to it.text.withoutComments() } }

    @Test fun theThumbnailFoldersAreNamedInOnePlace() {
        assertEquals(setOf("ThumbnailAddress.kt"), code.filter { folderNamed.containsMatchIn(it.second) }.map { it.first }.toSet())
    }

    @Test fun aThumbnailsSizeSaysWhoseSizeItWasMadeFrom() {
        val given = code.flatMap { (name, text) -> sizeGiven.findAll(text).map { name to it.groupValues[2] } }
        assertTrue("the rule reads the code: ${given.size}", given.size > 30)
        assertEquals(emptyList<Pair<String, String>>(), given.filterNot { sizeAllowed.matches(it.second.trim()) })
    }

    @Test fun everyReaderOfASiteIsKnown() {
        val found = ProductionCode.files.filter { ("/network/" in it.path || "/parser/" in it.path) && rowMade.containsMatchIn(it.text) }
        assertEquals(readers.keys, found.map { it.nameWithExtension }.toSet())
    }

    @Test fun theRulesFindTheEarlierCode() {
        assertTrue(folderNamed.containsMatchIn("raw.replace(\"/cat/\", \"/thumb/\")"))
        for (line in listOf("thumbnailWidth = row.positive(\"w\"),", "thumbnailWidth = if (hasFile) row.positive(\"w\") else null,", "thumbnailHeight = first.height,",
            "thumbnailWidth = item.stringValue(\"e\")?.toIntOrNull(),")) assertTrue(line, sizeGiven.find(line)!!.let { !sizeAllowed.matches(it.groupValues[2].trim()) })
    }
}
