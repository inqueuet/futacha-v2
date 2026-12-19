package com.valoser.futacha.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every reader of a stored list (a function giving a `StoredListRead`) is in the round-trip table of
 * StoredFormatRoundTripTest, which writes generated values as the app does and reads them back whole and the same. A list
 * the writer cut so the reader could not take it back (a folder pushed out before its rows) passed the reader-side tests;
 * a new list without the round trip fails here.
 */
class StoredFormatRoundTripArchitectureTest {
    private val table = listOf("shared", "../shared").map { File(it, "src/test/kotlin/classic/StoredFormatRoundTripTest.kt") }
        .first { it.isFile }.readText()

    @Test fun everyStoredListReaderIsRoundTripped() {
        val readers = ProductionCode.files.flatMap { file -> READER.findAll(file.text).map { it.groupValues[1] }.toList() }.toSet()
        assertTrue("the readers are seen", "readFutaberPasteboard" in readers && "readFtutterHiddenThreads" in readers)
        val listed = Regex("""Format\(\s*"(\w+)"""").findAll(table).map { it.groupValues[1] }.toSet()
        assertEquals("stored-list readers not in the round-trip table", emptySet<String>(), readers - listed)
        assertEquals("names in the round-trip table that are no reader", emptySet<String>(), listed - readers)
    }

    @Test fun theCheckFindsAReader() {
        val code = "internal fun readThings(raw: String?): com.valoser.futacha.shared.classic.StoredListRead<Thing> {\n" +
            "internal fun readOther(raw: String?): StoredListRead<Pair<String, Draft>> =\n"
        assertEquals(listOf("readThings", "readOther"), READER.findAll(code).map { it.groupValues[1] }.toList())
    }

    private val READER = Regex("""\bfun\s+(\w+)\s*\([^)]*\)\s*:\s*(?:[\w.]+\.)?StoredListRead<""")
}
