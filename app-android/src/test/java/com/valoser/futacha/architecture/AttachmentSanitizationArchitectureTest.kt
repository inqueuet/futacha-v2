package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SanitizedAttachment step 7 (docs/archive/v2-phase13-design-SanitizedAttachment.md 6): the rules that keep an attachment from
 * reaching a request body without the strip and the location check (owner 2026-12-07: no mode sends a location).
 *
 * Konsist reads `:shared`'s production code (src/main only, no test fixtures). Names are matched as tokens in the
 * code with comments and string literals blanked out, so a KDoc that names a function does not count and a `::`
 * reference does.
 */
class AttachmentSanitizationArchitectureTest {
    private val files: List<KoFileDeclaration> = Konsist.scopeFromProduction(moduleName = "shared", sourceSetName = "main").files

    /** File name → its code without comments and string literals (same length, so offsets stay). */
    private val code: Map<KoFileDeclaration, String> by lazy { files.associateWith { blankCommentsAndStrings(it.text) } }

    private fun file(name: String): KoFileDeclaration = files.single { it.nameWithExtension == name }

    private fun occurrences(pattern: Regex): List<Pair<String, String>> = code.flatMap { (file, text) ->
        pattern.findAll(text).map { file.nameWithExtension to it.value.trim() }.toList()
    }

    @Test fun theScopeIsSharedsProductionCode() {
        assertTrue("Konsist reads :shared's src/main (${files.size} files)", files.size > 1000)
        val outside = files.filterNot { "/shared/src/main/" in it.path }.map { it.path }
        assertTrue("only shared/src/main: $outside", outside.isEmpty())
    }

    // Rule 1: the constructor is private, the factories are the five of design 2, and each one but forTest ends with
    // the location check.
    @Test fun onlyTheFactoriesMakeASanitizedAttachmentAndEachEndsWithTheCheck() {
        val type = file("SanitizedAttachment.kt").classes().single { it.name == "SanitizedAttachment" }
        assertTrue("the constructor is private", type.primaryConstructor?.hasPrivateModifier == true)
        assertTrue("no other constructor", type.secondaryConstructors.isEmpty())
        val companion = type.objects(includeNested = false).single { it.hasCompanionModifier }
        val factories = companion.functions().filterNot { it.hasPrivateModifier }
        assertEquals(setOf("locationOnly", "picked", "video", "metadataDropped", "forTest"), factories.map { it.name }.toSet())
        factories.filter { it.name != "forTest" }.forEach { factory ->
            assertTrue("${factory.name} ends with the check", Regex("""\bchecked\s*\(""").containsMatchIn(blankCommentsAndStrings(factory.text)))
        }
        val checked = companion.functions().single { it.name == "checked" }
        assertTrue("checked is private", checked.hasPrivateModifier)
        assertTrue("checked runs the location check", "ensureNoCompatLocationReporting(" in blankCommentsAndStrings(checked.text))

        // Owner 2026-12-07 (external review 12-07): a multiple pick's attachments wait in temp files. The holder is made
        // only from a SanitizedAttachment and gives one back: the constructor is called in checked, forTest and the
        // holder's read, nowhere else.
        val stashed = type.classes().single { it.name == "Stashed" }
        assertTrue("Stashed's constructor is private", stashed.primaryConstructor?.hasPrivateModifier == true)
        assertTrue("Stashed has no other constructor", stashed.secondaryConstructors.isEmpty())
        val stashMakers = stashed.objects().single { it.hasCompanionModifier }.functions().filterNot { it.hasPrivateModifier }
        assertEquals(listOf("of"), stashMakers.map { it.name })
        assertTrue(
            "Stashed.of takes a SanitizedAttachment: ${stashMakers.single().parameters.map { it.type.name }}",
            stashMakers.single().parameters.any { it.type.name.substringAfterLast('.') == "SanitizedAttachment" },
        )
        val constructorCall = Regex("""(?<![\w.])SanitizedAttachment\s*\(""")
        val calls = constructorCall.findAll(code.getValue(file("SanitizedAttachment.kt"))).count { match ->
            !code.getValue(file("SanitizedAttachment.kt")).substring(0, match.range.first).trimEnd().endsWith("class")
        }
        val allowedCalls = listOf(checked.text, companion.functions().single { it.name == "forTest" }.text, stashed.functions().single { it.name == "read" }.text)
            .sumOf { constructorCall.findAll(blankCommentsAndStrings(it)).count() }
        assertEquals("SanitizedAttachment( is called only in checked, forTest and Stashed.read", allowedCalls, calls)
        assertEquals("one call in each of the three", 3, allowedCalls)
        val elsewhere = code.filterKeys { it.nameWithExtension != "SanitizedAttachment.kt" }
            .filterValues { constructorCall.containsMatchIn(it) }.keys.map { it.nameWithExtension }
        assertEquals("no other file calls the constructor", emptyList<String>(), elsewhere)
    }

    // Rule 2: forTest is named nowhere in src/main but its definition.
    @Test fun forTestIsNotUsedInProductionCode() {
        val uses = occurrences(Regex("""(?:::|\b)forTest\b"""))
        assertEquals(listOf("SanitizedAttachment.kt" to "forTest"), uses)
        assertTrue(Regex("""fun\s+forTest\s*\(""").containsMatchIn(code.getValue(file("SanitizedAttachment.kt"))))
    }

    // Rule 3: only six files build a request body that carries bytes; toRequestBody stays in the OkHttp adapter; the
    // body types are never renamed by an alias.
    @Test fun onlySixFilesBuildABodyWithBytes() {
        val allowed = setOf(
            "HttpBoardApiPostingSupport.kt",
            "HttpBoardApiPostExecutionSupport.kt",
            "AimogeWrite.kt",
            "FutaboardApi.kt",
            "ToshiakiUpsUpload.kt",
            "ToshiakiImageSearch.kt", // out of scope (design 1-1): the image search sends what the user chose to search
        )
        val builders = code.filter { (file, text) -> constructions(file, text) > 0 }.keys.map { it.nameWithExtension }.toSet()
        assertTrue("files that build a body with bytes: $builders", (builders - allowed).isEmpty())
        assertTrue("the six are still found (the patterns still match): $builders", builders == allowed)

        val toRequestBody = occurrences(Regex("""\btoRequestBody\s*\(""")).map { it.first }.toSet()
        assertEquals(setOf("OkHttpFutachaHttp.kt"), toRequestBody)

        val aliases = occurrences(Regex("""\bimport\s+[\w.]*\b(?:HttpBodySpec|MultipartPart)\b[\w.]*\s+as\s+\w+"""))
        assertEquals("no import of the body types under another name", emptyList<Pair<String, String>>(), aliases)
        val typealiases = occurrences(Regex("""\btypealias\s+\w+(?:<[^=]*>)?\s*=\s*[\w.]*\b(?:HttpBodySpec|MultipartPart|Bytes|Multipart|Stream|Binary)\b"""))
        assertEquals("no typealias of the body types", emptyList<Pair<String, String>>(), typealiases)
    }

    /**
     * Construction calls and constructor references of the bodies that carry bytes (type checks and declarations do not
     * count). HttpBodySpec.Stream is added to design 6's three: it streams a file and nothing in src/main builds one today.
     */
    private fun constructions(file: KoFileDeclaration, text: String): Int {
        val qualified = Regex("""\bHttpBodySpec\s*\.\s*(?:Bytes|Multipart|Stream)\s*\(|\bMultipartPart\s*\.\s*Binary\s*\(|\b(?:HttpBodySpec|MultipartPart)\s*::\s*(?:Bytes|Multipart|Stream|Binary)\b""")
        var count = qualified.findAll(text).count()
        val declaring = file.nameWithExtension == "FutachaHttp.kt"
        val imports = file.imports.map { it.name }
        val shortNames = buildList {
            if (declaring || imports.any { it.endsWith("HttpBodySpec.Bytes") || it.endsWith("HttpBodySpec.*") }) add("Bytes")
            if (declaring || imports.any { it.endsWith("HttpBodySpec.Multipart") || it.endsWith("HttpBodySpec.*") }) add("Multipart")
            if (declaring || imports.any { it.endsWith("HttpBodySpec.Stream") || it.endsWith("HttpBodySpec.*") }) add("Stream")
            if (declaring || imports.any { it.endsWith("MultipartPart.Binary") || it.endsWith("MultipartPart.*") }) add("Binary")
        }
        shortNames.forEach { name ->
            count += Regex("""(?<![\w.:])$name\s*\(|(?<![\w.]):: *$name\b""").findAll(text).count { match ->
                !text.substring(0, match.range.first).trimEnd().endsWith("class")
            }
        }
        return count
    }

    // Rule 4: one caller each for the form builder and the あいもげ upload; AimogeAttachmentInput is made only by from().
    @Test fun theSendersHaveOneWayIn() {
        val formData = occurrences(Regex("""(?:::|\b)buildHttpBoardApiPostFormData\b"""))
        assertEquals(
            "buildHttpBoardApiPostFormData: its definition and HttpBoardApi.kt only",
            listOf("HttpBoardApi.kt", "HttpBoardApiPostingSupport.kt"),
            formData.map { it.first }.sorted(),
        )
        assertTrue(Regex("""fun\s+buildHttpBoardApiPostFormData\s*\(""").containsMatchIn(code.getValue(file("HttpBoardApiPostingSupport.kt"))))

        // Outside AimogeWrite.kt nobody holds an AimogeWriteApi: it is imported and built straight into the repository.
        code.filterKeys { it.nameWithExtension != "AimogeWrite.kt" }.forEach { (file, text) ->
            Regex("""\bAimogeWriteApi\b""").findAll(text).forEach { match ->
                val line = text.lineAround(match.range.first)
                val ok = line.trimStart().startsWith("import ") || Regex("""AimogeWriteRepository\s*\(\s*AimogeWriteApi\s*\(""").containsMatchIn(line)
                assertTrue("${file.nameWithExtension}: AimogeWriteApi used outside AimogeWrite.kt: ${line.trim()}", ok)
            }
        }
        // Inside it, upload is called only from the repository's upload, which takes an AimogeAttachmentInput.
        val write = file("AimogeWrite.kt")
        val uploads = occurrences(Regex("""(?:\.|::)\s*upload\s*\(|::\s*upload\b""")).filter { it.first == "AimogeWrite.kt" }
        assertEquals("upload calls in AimogeWrite.kt: $uploads", 1, uploads.size)
        val caller = write.classes().single { it.name == "AimogeWriteRepository" }.functions().single { it.name == "upload" }
        assertTrue("the repository's upload is private", caller.hasPrivateModifier)
        assertTrue("it takes an AimogeAttachmentInput: ${caller.parameters.map { it.type.name }}", caller.parameters.any { it.type.name.substringAfterLast('.') == "AimogeAttachmentInput" })
        assertTrue("api.upload( is inside it", Regex("""\bapi\s*\.\s*upload\s*\(""").containsMatchIn(blankCommentsAndStrings(caller.text)))

        val input = write.classes().single { it.name == "AimogeAttachmentInput" }
        assertTrue("AimogeAttachmentInput's constructor is private", input.primaryConstructor?.hasPrivateModifier == true)
        assertTrue("no other constructor", input.secondaryConstructors.isEmpty())
        val makers = input.objects().single { it.hasCompanionModifier }.functions()
        assertEquals(listOf("from"), makers.map { it.name })
        assertTrue("from takes a SanitizedAttachment: ${makers.single().parameters.map { it.type.name }}", makers.single().parameters.any { it.type.name.substringAfterLast('.') == "SanitizedAttachment" })
    }

    // Rule 5: the places that set the handwriting flag (it changes how a post is sent: futaba checks baseform, あいもげ
    // sends oekaki). Design 4-3's four, and the location check, which clears it before a strip or redraw and keeps it
    // only on a PNG redraw (design 2-1, version 3's N6).
    @Test fun theHandwritingFlagIsSetOnlyAtTheKnownPlaces() {
        val expected = mapOf(
            "AimogeKeptExtras.kt" to 2, // one call, counted by its name and by its three arguments: the flag its manifest kept of a drawing beside an あいもげ post
            "FutaberStoredState.kt" to 1,
            "ToshiakiPostDrawingScreen.kt" to 1,
            "ToshiakiPostPlatformActions.kt" to 2, // the drawing itself, as it is encoded (named, as the third argument)
            "EditSessionFiles.kt" to 2, // a kept attachment comes back as the drawing it was (named, as the third argument)
            "ClassicPostAttachmentFiles.kt" to 1, // restoring a kept draft attachment (moved from ToshiakiPostPlatformActions.kt in 12-C3)
            "FutachaDraftPersistence.kt" to 1,
            "CompatLocationCheck.kt" to 3,
        )
        val named = Regex("""(?<![\w.])isHandwriting\s*=(?!=)""") // a named argument (not a property read or `==`)
        // A picture built as "no drawing" marks nothing (PictureDataArchitectureTest asks every one to say it).
        val saysNo = Regex(""",\s*isHandwriting\s*=\s*false\b""")
        val found = code.mapNotNull { (file, whole) ->
            val text = saysNo.replace(whole, "")
            val count = named.findAll(text).count() + threeArgumentImageData(text)
            if (count > 0) file.nameWithExtension to count else null
        }.sumByName()
        assertEquals(expected, found)
    }

    /** `ImageData(` calls with three arguments (the third is the flag) and `::ImageData` references. */
    private fun threeArgumentImageData(text: String): Int {
        var count = Regex("""::\s*ImageData\b""").findAll(text).count()
        Regex("""(?<!\w)ImageData\s*\(""").findAll(text).forEach { match ->
            if (text.substring(0, match.range.first).trimEnd().endsWith("class")) return@forEach
            var depth = 0
            var commas = 0
            var nonBlank = false
            var i = match.range.last + 1
            while (i < text.length) {
                when (text[i]) {
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> { if (depth == 0) break; depth-- }
                    ',' -> if (depth == 0) commas++
                }
                if (!text[i].isWhitespace()) nonBlank = true
                i++
            }
            // A trailing comma before ')' does not add an argument.
            val inside = text.substring(match.range.last + 1, i).trimEnd()
            val arguments = if (!nonBlank) 0 else commas + 1 - (if (inside.endsWith(",")) 1 else 0)
            if (arguments >= 3) count++
        }
        return count
    }

    private fun String.lineAround(offset: Int): String {
        val start = lastIndexOf('\n', offset).let { if (it < 0) 0 else it + 1 }
        val end = indexOf('\n', offset).let { if (it < 0) length else it }
        return substring(start, end)
    }

    companion object {
        /**
         * [source] with comments and string/char literals replaced by spaces (same length, newlines kept), except the code
         * of a string's templates (`${'$'}{…}`), which is code and stays: a cut, a call or a lock written inside
         * `"${'$'}{comment.cutText(1000)}"` was blanked, and every rule built on this missed it (the あぷ小 comment was cut
         * there unseen). A template's own strings, comments and nested templates are handled the same way.
         * KotlinTextBlankingTest holds the cases.
         */
        fun blankCommentsAndStrings(source: String): String {
            val out = StringBuilder(source)
            val n = source.length
            fun blank(from: Int, to: Int) { for (k in from until minOf(to, n)) if (source[k] != '\n') out.setCharAt(k, ' ') }
            lateinit var string: (Int, Boolean) -> Int

            /** Code from [start]; in a template, up to the `}` that closes it (its index is returned). */
            fun code(start: Int, inTemplate: Boolean): Int {
                var i = start
                var depth = 0
                while (i < n) {
                    val c = source[i]
                    when {
                        source.startsWith("//", i) -> { val e = source.indexOf('\n', i).let { if (it < 0) n else it }; blank(i, e); i = e }
                        source.startsWith("/*", i) -> {
                            var nesting = 0
                            var j = i
                            while (j < n) {
                                if (source.startsWith("/*", j)) { nesting++; j += 2 }
                                else if (source.startsWith("*/", j)) { nesting--; j += 2; if (nesting == 0) break }
                                else j++
                            }
                            blank(i, j); i = j
                        }
                        source.startsWith("\"\"\"", i) -> i = string(i, true)
                        c == '"' -> i = string(i, false)
                        c == '\'' -> {
                            var j = i + 1
                            while (j < n && source[j] != '\'' && source[j] != '\n') { if (source[j] == '\\') j++; j++ }
                            blank(i, j + 1); i = minOf(j + 1, n)
                        }
                        c == '{' -> { depth++; i++ }
                        c == '}' -> { if (inTemplate && depth == 0) return i; depth--; i++ }
                        else -> i++
                    }
                }
                return n
            }
            string = { start, raw ->
                var i = start + if (raw) 3 else 1
                blank(start, i)
                var end = n
                while (i < n) {
                    if (!raw && source[i] == '\\') { blank(i, i + 2); i += 2; continue }
                    if (!raw && source[i] == '\n') { end = i; break }
                    if (raw && source.startsWith("\"\"\"", i)) {
                        var e = i + 3
                        // A raw string can end in more quotes ("""a"""" is a + one quote).
                        while (e < n && source[e] == '"') e++
                        blank(i, e); end = e; break
                    }
                    if (!raw && source[i] == '"') { blank(i, i + 1); end = i + 1; break }
                    if (source.startsWith("${'$'}{", i)) {
                        blank(i, i + 2)
                        val close = code(i + 2, true)
                        blank(close, close + 1)
                        i = close + 1
                        continue
                    }
                    blank(i, i + 1); i++
                }
                end
            }
            code(0, false)
            return out.toString()
        }
    }
}
