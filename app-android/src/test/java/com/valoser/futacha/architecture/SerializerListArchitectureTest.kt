package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The saved classes the code declares (`@Serializable` classes, read from the sources) are the ones recorded in
 * quality/identifiers/serializers*.txt. The gate's verifyIdentifiers reads those names from the built reference app, so a saved
 * class added or renamed passed every commit and was found only by the gate (the watch's read-aloud order, 2026-12-20).
 * Read from the sources, the same list is checked before each commit.
 *
 * As the reference app record holds them: classes with a generated serializer of their own, so neither an enum, a sealed type,
 * an interface nor an object (their serializers are made elsewhere); nested ones as `Outer$Inner`.
 */
class SerializerListArchitectureTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

    @Test fun theSavedClassesAreTheRecordedOnes() {
        for ((record, modules) in RECORDS) {
            val declared = ProductionCode.files
                .filter { file -> modules.any { "/$it/src/main/" in file.path } }
                .flatMap { serializableClasses(it.text) }.toSortedSet()
            val recorded = File(root, "quality/identifiers/$record").readLines().map(String::trim).filter(String::isNotEmpty).toSortedSet()
            assertTrue("$record: the saved classes were found (${declared.size})", declared.size >= 10)
            assertEquals(
                "$record: a saved class added, renamed or removed (record it with tools/verify-identifiers.py --write " +
                    "once the change is meant)",
                recorded, declared,
            )
        }
    }

    @Test fun theRuleReadsTheFormsTheRecordHolds() {
        val source = """
            package com.example.saved

            @Serializable
            data class Order(val a: Long, val b: Long)

            @kotlinx.serialization.Serializable
            private data class Probe(val id: String)

            @Serializable
            enum class Kind { A, B }

            @Serializable
            sealed interface Key {
                @Serializable data object Root : Key
                @Serializable data class Thread(val id: String) : Key
            }

            data class NotSaved(val x: Int)

            @Serializable
            internal class Outer(val inner: Inner) {
                @Serializable
                data class Inner(val y: Int)
            }
        """.trimIndent()
        assertEquals(
            setOf("com.example.saved.Order", "com.example.saved.Probe", "com.example.saved.Key\$Thread",
                "com.example.saved.Outer", "com.example.saved.Outer\$Inner"),
            serializableClasses(source).toSet(),
        )
    }

    private companion object {
        val RECORDS = listOf(
            "serializers.txt" to listOf("shared", "app-android", "core-wearable"),
            "serializers-wear.txt" to listOf("app-wear", "core-wearable"),
        )
        private val DECLARATION = Regex(
            """(?m)^[ \t]*(?:@[\w.]+(?:\([^)]*\))?\s+)*(?:(?:public|private|internal|protected|data|enum|sealed|abstract|open|value|inner|annotation)\s+)*(class|object|interface)\s+(\w+)""",
        )
        private val SERIALIZABLE = Regex("""@(?:kotlinx\.serialization\.)?Serializable\b""")

        private class Declared(val start: Int, val end: Int, val name: String, val header: String, val kind: String)

        /** The fully qualified names of the classes in [source] with a generated serializer of their own. */
        fun serializableClasses(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            val pkg = Regex("""(?m)^package\s+([\w.]+)""").find(code)?.groupValues?.get(1).orEmpty()
            val declared = DECLARATION.findAll(code).map { m ->
                Declared(m.range.first, bodyEnd(code, m.range.last + 1), m.groupValues[2], m.value, m.groupValues[1])
            }.toList()
            return declared.filter { d ->
                if (d.kind != "class" || Regex("""\b(enum|sealed|annotation)\b""").containsMatchIn(d.header)) return@filter false
                val above = code.substring(0, d.start).trimEnd('\n', ' ', '\t').split('\n').takeLastWhile { it.trim().startsWith("@") }
                SERIALIZABLE.containsMatchIn(d.header) || above.any { SERIALIZABLE.containsMatchIn(it) }
            }.map { d ->
                val outer = declared.filter { it.start < d.start && it.end > d.start }.sortedBy { it.start }.map { it.name }
                (if (pkg.isEmpty()) "" else "$pkg.") + (outer + d.name).joinToString("$")
            }
        }

        /** The end of the body of a declaration whose name ends at [from]; [from] itself when it has no body. */
        private fun bodyEnd(code: String, from: Int): Int {
            var parens = 0
            var at = from
            while (at < code.length) {
                when (code[at]) {
                    '(' -> parens++
                    ')' -> parens--
                    '{' -> if (parens == 0) {
                        var depth = 0
                        var end = at
                        while (end < code.length) {
                            when (code[end]) { '{' -> depth++; '}' -> depth-- }
                            if (depth == 0) return end
                            end++
                        }
                        return end
                    }
                    '}' -> if (parens == 0) return from
                    '\n' -> if (parens == 0) {
                        val before = code.substring(from, at).trimEnd()
                        val after = code.substring(at + 1).trimStart()
                        val continues = before.endsWith(",") || before.endsWith(":") || before.endsWith("(") ||
                            listOf(":", ",", ")", "{", "where").any(after::startsWith)
                        if (!continues) return from
                    }
                }
                at++
            }
            return from
        }
    }
}
