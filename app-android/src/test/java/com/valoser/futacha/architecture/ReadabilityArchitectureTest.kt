package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 14 (owner 2026-12-11, readability): what was made readable stays readable.
 *
 * - Names say which mode they belong to. `compat` once meant three things; the packages became `mode`, `classic`
 *   (what the three original-app modes share), `ui/toshiaki` and `state/classicstore`, and their declarations lost
 *   the `Compat` prefix. A new `Compat*` declaration there would bring the vague word back.
 * - Short audit and plan IDs in comments (`L-B8`, `12-S2`, `M11`) mean little on their own: many come from documents
 *   outside this repository and the same ID is reused by several audits (docs/comment-ids.md). Their number in
 *   production comments may only go down; `quality/audit-id-comments.txt` holds it, and is lowered when it does.
 *   A new comment says in words what it is about.
 *
 * Function length and nesting are detekt's (config/detekt/detekt.yml); package cycles are PackageCycleArchitectureTest's.
 */
class ReadabilityArchitectureTest {
    private val shared: List<KoFileDeclaration> = Konsist.scopeFromProduction(moduleName = "shared", sourceSetName = "main").files
    private val app: List<KoFileDeclaration> = Konsist.scopeFromProduction(moduleName = "app-android", sourceSetName = "main").files

    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }

    @Test fun theScopesAreTheProductionCode() {
        assertTrue("Konsist reads :shared's src/main (${shared.size} files)", shared.size > 1000)
        assertTrue("Konsist reads :app-android's src/main (${app.size} files)", app.size > 30)
    }

    @Test fun classicAndToshiakiDeclarationsDoNotSayCompat() {
        val packages = listOf(".shared.classic", ".shared.ui.toshiaki", ".shared.state.classicstore")
        val declaration = Regex(
            """^\s*(?:(?:private|internal|public|protected|inline|suspend|data|sealed|enum|abstract|open|value|const|operator|infix|tailrec)\s+)*""" +
                """(?:fun\s+(?:<[^>]+>\s+)?(?:[\w.<>?, *]+\.)?|class\s+|object\s+|interface\s+|typealias\s+|(?<=^)(?:const\s+)?val\s+)""" +
                """((?:Compat|Compatibility|compat|COMPAT_)\w*)""",
            RegexOption.MULTILINE,
        )
        val found = shared
            .filter { file -> packages.any { file.packagee?.name?.let { name -> name.endsWith(it) || name.contains("$it.") } == true } }
            .flatMap { file ->
                val named = if (Regex("^(Compat|Compatibility)[A-Z]").containsMatchIn(file.name)) listOf("${file.nameWithExtension}: file name") else emptyList()
                named + declaration.findAll(blankCommentsAndStrings(file.text))
                    .filterNot { it.value.contains("override ") }
                    .map { "${file.nameWithExtension}: ${it.groupValues[1]}" }
            }
        assertEquals("classic / toshiaki names say what they are, not Compat", emptyList<String>(), found)
    }

    @Test fun auditIdsInCommentsDoNotGrow() {
        // Every module with production code (ProductionCode), 2026-12-18: the count read :shared and :app-android only.
        val count = ProductionCode.files.sumOf { auditIdsInComments(it.text) }
        val recorded = File(root, "quality/audit-id-comments.txt").readLines()
            .first { it.isNotBlank() && !it.startsWith("#") }.trim().toInt()
        assertTrue(
            "audit IDs in production comments went up: $count > $recorded. Say in words what the comment is about " +
                "(docs/comment-ids.md explains the old IDs)",
            count <= recorded,
        )
        assertEquals(
            "audit IDs in production comments went down to $count: lower quality/audit-id-comments.txt to it",
            recorded,
            count,
        )
    }

    /** Both forms are counted, and dates, words that only look like IDs, and code are not. */
    @Test fun theCountFindsTheShortAndTheWordForms() {
        assertEquals(1, auditIdsInComments("// The former pack is kept (audit 35)."))
        assertEquals(1, auditIdsInComments("/** Audit 70: shipping builds do not look for the data. */"))
        assertEquals(2, auditIdsInComments("// 監査4 and 再監査 3"))
        assertEquals(1, auditIdsInComments("// While the data is replaced (L8)."))
        assertEquals(0, auditIdsInComments("// An audit of 2026-11-20 found it; the R8 rules keep it.\nval audit5 = 1"))
    }

    private companion object {
        // Full dates and month-day dates (12-07) are not IDs; plan items keep a one-digit tail or a letter (12-8, 12-S2).
        val date = Regex("""\b\d{4}-\d{2}-\d{2}\b|\b1[0-2]-[0-3]\d\b""")
        val id = Regex(
            """\b(?:1[0-4]-[A-Z]{1,2}\d+[a-z]?|1[0-4]-\d[a-z]?|[A-Z]{1,2}-B\d+[a-z]?|P12-\d+|R2-[HM]\d+|[A-Z]{1,2}\d{1,3}[a-z]?(?:-\d+)?)\b""",
        )

        // Words that look like IDs but are not.
        val notIds = setOf("R8", "R18", "MP4", "H264", "H265", "V8", "X509", "A11", "W3C", "E2E", "I18N", "SHA1", "SHA256")

        /**
         * The word form of an audit number ("audit 35", "Audit 70", "監査4", "再監査 3"), 2026-12-18: the short IDs above
         * did not count it, and a comment with one was added without failing anything.
         */
        val wordId = Regex("""(?i)\baudit\s*#?\d+|再?監査\s*\d+""")

        fun auditIdsInComments(text: String): Int = scan(text).comments.sumOf { comment ->
            val undated = date.replace(comment, " ")
            id.findAll(undated).count { it.value !in notIds } + wordId.findAll(undated).count()
        }

        /** The shared blanking, which keeps a string's template code (KotlinTextBlankingTest). */
        fun blankCommentsAndStrings(text: String): String = AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(text)

        class Scanned(val code: String, val comments: List<String>)

        /**
         * One pass over Kotlin text: the code with comments and string literals blanked (same length), and the
         * comments. A scan, not a regex: a regex over a long literal overflows its stack.
         */
        fun scan(text: String): Scanned {
            val code = StringBuilder(text)
            val comments = mutableListOf<String>()
            fun blank(from: Int, to: Int) { for (k in from until to) if (text[k] != '\n') code.setCharAt(k, ' ') }
            fun end(found: Int, plus: Int) = if (found < 0) text.length else found + plus
            var i = 0
            while (i < text.length) {
                val next = when {
                    text.startsWith("//", i) -> end(text.indexOf('\n', i), 0).also { comments += text.substring(i, it) }
                    text.startsWith("/*", i) -> end(text.indexOf("*/", i + 2), 2).also { comments += text.substring(i, it) }
                    text.startsWith("\"\"\"", i) -> end(text.indexOf("\"\"\"", i + 3), 3)
                    text[i] == '"' -> {
                        var e = i + 1
                        while (e < text.length && text[e] != '"' && text[e] != '\n') e += if (text[e] == '\\') 2 else 1
                        minOf(e + 1, text.length)
                    }
                    // A char literal ('"', '\'', '"') is skipped so its quote does not open a string.
                    text[i] == '\'' && text.indexOf('\'', i + 1).let { it in (i + 2)..(i + 8) } ->
                        { i = (if (text[i + 1] == '\\') text.indexOf('\'', i + 2) else text.indexOf('\'', i + 1)) + 1; continue }
                    else -> { i++; continue }
                }
                blank(i, next)
                i = next
            }
            return Scanned(code.toString(), comments)
        }
    }
}
