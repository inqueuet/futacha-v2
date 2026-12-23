package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A field of a process-wide object (an `object` or a companion object) that holds its own value is `@Volatile`: any
 * thread may read it, and a plain field set on one thread may never be seen on another. The あいもげ switches were set on
 * the main thread and read by the repositories on the IO threads with nothing to make the change seen. A field kept as
 * an atomic, a Compose state (`by mutableStateOf`) or a property with its own getter holds no plain value and is not
 * one.
 */
class ObjectFieldArchitectureTest {
    @Test fun aPlainFieldOfAProcessWideObjectIsVolatile() {
        val objects = ProductionCode.files.sumOf { OBJECT.findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("the objects were found: $objects", objects > 50)
        val found = ProductionCode.files.flatMap { file -> plainFields(file.text).map { "${file.nameWithExtension}#$it" } }
        assertEquals("plain fields of a process-wide object", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            object AimogeAvailability {
                var sitesEnabled: Boolean = false
                @Volatile var fine: Boolean = false
                @Volatile
                var fineAbove: Boolean = false
                var state: Boolean by mutableStateOf(false)
                var computed: Boolean
                    get() = configured ?: false
                    set(value) { configured = value }
                fun inner() { var local = 0 }
            }
            class Holder {
                companion object {
                    private var instance: Holder? = null
                }
                private val listener = object : Listener { var count = 0 }
            }
        """.trimIndent()
        assertEquals(listOf("AimogeAvailability.sitesEnabled", "Companion.instance"), plainFields(earlier))
    }

    private companion object {
        val OBJECT = Regex("""(?m)^[ \t]*(?:(?:private|internal|public|data)\s+)*(?:companion\s+)?object\s*(\w*)[^{\n=]*\{""")
        private val FIELD = Regex(
            """^(\s*)((?:@[\w.]+(?:\([^)]*\))?\s+)*)(?:(?:private|internal|public|protected|override)\s+)*(?:lateinit\s+)?var\s+(\w+)([^\n]*)""",
        )

        /** The direct plain fields of the declared objects of [source], as `Object.field`. */
        fun plainFields(source: String): List<String> {
            val code = blankCommentsAndStrings(source)
            return OBJECT.findAll(code).flatMap { declared ->
                var at = declared.range.last + 1
                var depth = 1
                while (at < code.length && depth > 0) {
                    when (code[at]) { '{' -> depth++; '}' -> depth-- }
                    at++
                }
                val body = code.substring(declared.range.last + 1, (at - 1).coerceAtLeast(declared.range.last + 1))
                val name = declared.groupValues[1].ifEmpty { "Companion" }
                var level = 0
                var offset = 0
                buildList {
                    body.split('\n').forEach { line ->
                        if (level == 0) {
                            FIELD.find(line)?.let { field ->
                                val rest = body.substring((offset + line.length + 1).coerceAtMost(body.length)).trimStart()
                                // Its annotations, on its line or on the lines just above.
                                val above = body.substring(0, offset).trimEnd().split('\n').takeLastWhile { it.trim().startsWith("@") }
                                val volatile = "Volatile" in field.groupValues[2] || above.any { "@Volatile" in it }
                                val plain = !volatile && " by " !in field.groupValues[4] &&
                                    !rest.startsWith("get(") && !rest.startsWith("get =")
                                if (plain) add("$name.${field.groupValues[3]}")
                            }
                        }
                        level += line.count { it == '{' } - line.count { it == '}' }
                        offset += line.length + 1
                    }
                }
            }.toList()
        }
    }
}
