package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Native code is loaded only inside a NativeOnce: a load in an object's initializer broke the object for the life of
 * the process after one failure (the ONNX Runtime environment, before Play had installed the AI feature module). A load
 * may also sit in a private function every call of which is inside a NativeOnce of the same file.
 */
class NativeLoadArchitectureTest {
    private val load = Regex("""\bSystem(?:\.load(?:Library)?\s*\(|::load\b)""")

    @Test fun everyNativeLoadIsInsideANativeOnce() {
        val files = ProductionCode.files.filter { load.containsMatchIn(blankCommentsAndStrings(it.text)) }
        assertTrue("no native load found: the rule looks at nothing", files.size >= 3)
        val outside = files.flatMap { file -> outsideNativeOnce(file.text).map { "${file.nameWithExtension}:$it" } }
        assertEquals("load these inside a NativeOnce", emptyList<String>(), outside)
    }

    @Test fun theRuleFindsTheEarlierInitializers() {
        val earlier = """
            private object CpuOrtEnvironment {
                val value: OrtEnvironment = run { preload(); OrtEnvironment.getEnvironment("x") }
            }
            private fun preload() { loader.findLibrary("onnxruntime")?.let(System::load) }
            internal object TrackingNative {
                init { System.loadLibrary("futacha_tracking_bridge") }
            }
        """.trimIndent()
        assertEquals(listOf(4, 6), outsideNativeOnce(earlier))
        val fixed = """
            private val environment = NativeOnce { preload(); OrtEnvironment.getEnvironment("x") }
            private fun preload() { loader.findLibrary("onnxruntime")?.let(System::load) }
            private val library = com.valoser.futacha.shared.util.NativeOnce { System.loadLibrary("futacha_tracking_bridge") }
        """.trimIndent()
        assertEquals(emptyList<Int>(), outsideNativeOnce(fixed))
    }

    /** Lines of native loads outside every NativeOnce block (and outside private functions only such blocks call). */
    private fun outsideNativeOnce(text: String): List<Int> {
        val code = blankCommentsAndStrings(text)
        val blocks = Regex("""\bNativeOnce\s*(?:<[^>]*>)?\s*\{""").findAll(code).map { it.range.last..close(code, it.range.last) }.toList()
        fun inBlock(at: Int) = blocks.any { at in it }
        val helpers = Regex("""\bprivate\s+fun\s+(\w+)\s*\([^)]*\)[^{]*\{""").findAll(code).mapNotNull { declared ->
            val name = declared.groupValues[1]
            val calls = Regex("""(?<![\w.])$name\s*\(""").findAll(code).filter { it.range.first !in declared.range }.toList()
            if (calls.isNotEmpty() && calls.all { inBlock(it.range.first) }) declared.range.last..close(code, declared.range.last) else null
        }.toList()
        return load.findAll(code).filter { found -> !inBlock(found.range.first) && helpers.none { found.range.first in it } }
            .map { found -> code.substring(0, found.range.first).count { it == '\n' } + 1 }.toList()
    }

    private fun close(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return code.length
    }
}
