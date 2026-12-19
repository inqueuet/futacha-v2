package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The screens compare whole catalogs (up to thousands of items, several generations: the reply marks, the threads that
 * left, the generations kept for "前の状態に戻す") only off the main thread, inside `withContext(AppDispatchers.parsing)`.
 * Before 2026-12-15 ふたちゃ made them in its Compose effects, on the main thread.
 */
class CatalogWorkThreadArchitectureTest {
    private val heavy = Regex(
        """\b(buildCompatCatalogReplyDeltas|diffCompatCatalogGenerations|buildCatalogReplyIndicators)\(|\.distinctBy\s*\{\s*it\.content\.items\s*}"""
    )
    private val screens by lazy {
        ProductionCode.files.filter { "/ui/" in it.path.replace('\\', '/') }
            .map { it.nameWithExtension to blankCommentsAndStrings(it.text) }
    }

    @Test fun theScopeIsTheScreensCode() {
        assertTrue("the screens' code is read (${screens.size} files)", screens.size > 200)
        assertTrue("the heavy comparisons are found", screens.count { (_, code) -> heavy.containsMatchIn(code) } >= 3)
    }

    @Test fun theScreensCompareCatalogsOnlyOffTheMainThread() {
        val found = screens.flatMap { (name, code) -> onTheCallersThread(code).map { "$name:$it" } }
        assertEquals("catalog comparisons outside withContext(AppDispatchers.parsing)", emptyList<String>(), found)
    }

    @Test fun theCheckFindsWhatItLooksFor() {
        assertEquals(1, onTheCallersThread("fun f() {\n  val d = buildCompatCatalogReplyDeltas(a, b)\n}\n").size)
        assertEquals(0, onTheCallersThread("fun f() {\n  val d = withContext(AppDispatchers.parsing) {\n    if (x) { buildCompatCatalogReplyDeltas(a, b) } else y\n  }\n}\n").size)
        assertEquals(0, onTheCallersThread("val v = kotlinx.coroutines.withContext(AppDispatchers.parsing) { buildCatalogReplyIndicators(a, b, c) }").size)
        assertEquals(1, onTheCallersThread("fun f() {\n  withContext(AppDispatchers.io) { }\n  val p = xs.distinctBy { it.content.items }\n}\n").size)
    }

    /** The lines of the heavy calls in [code] no enclosing `withContext(AppDispatchers.parsing) {` block holds. */
    private fun onTheCallersThread(code: String): List<Int> = heavy.findAll(code).mapNotNull { call ->
        var depth = 0
        var i = call.range.first - 1
        var held = false
        while (i >= 0) {
            when (code[i]) {
                '}' -> depth++
                '{' -> if (depth > 0) depth-- else {
                    if (Regex("""withContext\(AppDispatchers\.parsing\)\s*$""").containsMatchIn(code.substring(maxOf(0, i - 80), i))) {
                        held = true
                        break
                    }
                }
            }
            i--
        }
        if (held) null else code.substring(0, call.range.first).count { it == '\n' } + 1
    }.toList()
}
