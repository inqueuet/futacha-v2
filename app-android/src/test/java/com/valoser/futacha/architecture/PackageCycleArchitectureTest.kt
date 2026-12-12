package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 14 stage 7 (design 9, 12-C3): the two-way dependencies between `:shared`'s top-level packages.
 *
 * A node is the package one step below `com.valoser.futacha.shared` (ui, compat, state, ...); a file under another
 * `com.valoser.futacha.*` package counts as `app:<name>`. An edge A -> B is a file of A that imports or writes the full
 * name of something in B (comments do not count). This is the count `tools/dev/package-cycles.py` prints, which also
 * names the files of each direction.
 *
 * There is none (Phase 14 stage 7: 29 pairs at the start, 0 after 12-C3 and the owner's 2026-12-11 request to clear
 * this debt). A new pair fails, with the files of both directions named; cut it by moving the part to where it belongs
 * or by turning the dependency around (an interface on the lower side, as SavedThreadIndexTable does), not by
 * allowing it here.
 */
class PackageCycleArchitectureTest {
    private val files: List<KoFileDeclaration> = Konsist.scopeFromProduction(moduleName = "shared", sourceSetName = "main").files

    private val packageRe = Regex("""^package\s+([\w.]+)""", RegexOption.MULTILINE)
    private val refRe = Regex("""\bcom\.valoser\.futacha\.(shared\.)?([a-z]\w*)""")
    private val commentRe = Regex("""/\*.*?\*/|//[^\n]*""", RegexOption.DOT_MATCHES_ALL)

    private fun pairs(): Map<String, Pair<Set<String>, Set<String>>> {
        val edges = mutableMapOf<Pair<String, String>, MutableSet<String>>()
        for (file in files) {
            val text = commentRe.replace(file.text, "")
            val parts = packageRe.find(text)?.groupValues?.get(1)?.split('.') ?: continue
            if (parts.take(3) != listOf("com", "valoser", "futacha")) continue
            val shared = parts.getOrNull(3) == "shared"
            val rest = if (shared) parts.drop(4) else parts.drop(3)
            val a = rest.firstOrNull()?.let { if (shared) it else "app:$it" } ?: continue
            for (match in refRe.findAll(text)) {
                val qualified = match.groupValues[1].isNotEmpty()
                val tail = match.groupValues[2]
                if (!qualified && tail == "shared") continue
                val b = if (qualified) tail else "app:$tail"
                if (b != a && (qualified || tail == "compat")) edges.getOrPut(a to b) { mutableSetOf() } += file.nameWithExtension
            }
        }
        return edges.keys.filter { (a, b) -> a < b && (b to a) in edges }
            .associate { (a, b) -> "$a<->$b" to (edges.getValue(a to b) to edges.getValue(b to a)) }
    }

    @Test fun theScopeIsSharedsProductionCode() {
        assertTrue("Konsist reads :shared's src/main (${files.size} files)", files.size > 1000)
    }

    @Test fun noTwoPackagesDependOnEachOther() {
        val found = pairs()
        val described = found.entries.sortedBy { it.key }.joinToString("\n") { (pair, sides) ->
            val (ab, ba) = sides
            val small = if (ab.size <= ba.size) ab else ba
            "$pair ${ab.size}:${ba.size} smaller side: ${small.sorted().take(6)}"
        }
        assertEquals("two-way package pairs (run tools/dev/package-cycles.py for the files):\n$described", emptySet<String>(), found.keys)
    }
}
