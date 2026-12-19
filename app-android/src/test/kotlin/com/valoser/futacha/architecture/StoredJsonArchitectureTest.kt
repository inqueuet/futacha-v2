package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A stored format with a version (a `@Serializable` class with `val version: Int`) is decoded only through
 * `decodeStored` (util/StoredJson.kt), which refuses a key given twice in one object: the JSON reader keeps the last
 * copy, so `{"version":2,"version":1}` read as version 1 and was then written over as if it were this build's.
 *
 * The formats come from the production code itself: a new versioned format falls under this test without being listed.
 * One reads its text field by field and checks the repeated keys itself, named below with its reason.
 */
class StoredJsonArchitectureTest {
    @Test fun aVersionedStoredFormatIsDecodedOnlyThroughTheStrictDecoder() {
        val formats = versionedFormats()
        val breaking = ProductionCode.files.flatMap { file ->
            breaches(file.text, formats).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("a versioned stored format decoded without decodeStored", emptyList<String>(), breaking)
    }

    /** Each versioned format is read somewhere through decodeStored, or is one that checks repeated keys itself. */
    @Test fun everyVersionedFormatIsReadThroughTheStrictDecoder() {
        val all = ProductionCode.files.joinToString("\n") { it.text }
        val unread = versionedFormats().filter { name ->
            name !in OWN_CHECK && !Regex("""decodeStored(<$name>|\($name\.serializer\(\))""").containsMatchIn(all) &&
                ProductionCode.files.none { it.text.contains("class $name") && it.text.contains("decodeStored(serializer()") }
        }
        assertEquals(emptyList<String>(), unread)
        OWN_CHECK.keys.forEach { name ->
            val file = ProductionCode.files.single { it.text.contains("class $name(") }
            assertTrue("$name checks repeated keys itself", file.text.contains("firstRepeatedJsonKey("))
        }
    }

    /** The test finds the versioned formats there are now (a broken search would check nothing). */
    @Test fun theSearchFindsTheVersionedFormats() {
        val found = versionedFormats()
        for (name in listOf("MixFile", "StoredCookieFile", "PersistedHistoryTombstones", "SavedThreadMetadata", "MediaFeatureSettings")) {
            assertTrue("$name in $found", name in found)
        }
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val formats = setOf("MixFile", "SavedThreadMetadata", "PreservedImageMetadata")
        val earlier = """
            mixJson.decodeFromString(MixFile.serializer(), raw)
            json.decodeFromString<SavedThreadMetadata>(jsonString)
            class PreservedImageMetadata(@Required val version: Int = 1) { fun read() = codec.decodeFromString(serializer(), text) }
        """
        assertEquals(3, breaches(earlier, formats).size)
        val now = """
            mixJson.decodeStored(MixFile.serializer(), raw)
            json.decodeStored<SavedThreadMetadata>(jsonString)
            json.decodeFromString<OtherThing>(text)
        """
        assertEquals(emptyList<String>(), breaches(now, formats))
    }

    /** Each `@Serializable` class's text up to the next top-level declaration, kept when it has `val version: Int`. */
    private fun versionedFormats(): Set<String> = ProductionCode.files.flatMap { file ->
        file.text.split("@Serializable").drop(1).mapNotNull { part ->
            val name = SERIALIZABLE_CLASS.find(part)?.groupValues?.get(1) ?: return@mapNotNull null
            val declaration = NEXT_TOP_LEVEL.find(part, 1)?.let { part.substring(0, it.range.first) } ?: part
            name.takeIf { VERSION.containsMatchIn(declaration) }
        }
    }.toSet()

    private fun breaches(code: String, formats: Set<String>): List<String> {
        val lines = code.lines().map { it.substringBefore("//") }
        val named = lines.filter { line ->
            formats.any { name -> Regex("""decodeFromString(<$name>|\($name\.serializer\(\))""").containsMatchIn(line) }
        }
        // A format's own companion decoding itself with serializer().
        val own = if (formats.any { code.contains("class $it") }) lines.filter { it.contains("decodeFromString(serializer()") } else emptyList()
        return (named + own).map { it.trim() }
    }

    private companion object {
        /** A `@Serializable` class and its constructor's parameters (up to the closing parenthesis). */
        /** The class right after `@Serializable` (its own annotations and modifiers between). */
        val SERIALIZABLE_CLASS = Regex("""^\s*(?:@\w+(?:\([^)]*\))?\s+)*(?:(?:private|internal|public)\s+)?(?:data\s+)?class\s+(\w+)""")
        val NEXT_TOP_LEVEL = Regex("""\n(?:(?:private|internal|public)\s+)?(?:data\s+|enum\s+|sealed\s+|abstract\s+|open\s+)?(?:class|object|fun|val|interface|const)\s""")
        val VERSION = Regex("""\bval\s+version\s*:\s*Int\b""")

        val OWN_CHECK = mapOf(
            // Read field by field (a wrong field falls back alone), so it parses to a tree and checks the keys itself.
            "MediaFeatureSettings" to "field by field",
        )
    }
}
