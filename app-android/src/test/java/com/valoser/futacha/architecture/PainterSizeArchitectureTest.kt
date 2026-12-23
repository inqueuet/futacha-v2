package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The request of every `rememberAsyncImagePainter` says its size (`.size(…)`, `Size.ORIGINAL` too when the original is
 * meant). Unlike `AsyncImage`, the painter takes no size from its layout: a request without one is decoded at the
 * picture's own size, and an extra attachment shown at 64 dp decoded the whole original (a 4000×4000 picture is 64 MB)
 * into the memory cache. A raw model (a URL, bytes) has no size at all and is not given.
 *
 * The request is looked at where the painter is called (a builder there, or a `remember { }` that builds it) or where the
 * name it is given is declared in the same file. A request handed in from elsewhere is listed with the reason.
 */
class PainterSizeArchitectureTest {
    @Test fun everyPainterRequestSaysItsSize() {
        val calls = ProductionCode.files.sumOf { PAINTER.findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("the painters were found: $calls", calls >= 10)
        val builders = sizedBuilders(ProductionCode.files.flatMap { requestBuilderBodies(it.text).entries }.associate { it.key to it.value })
        val unsized = ProductionCode.files.flatMap { file -> unsized(file.text, builders).map { "${file.nameWithExtension}: $it" } }
        assertEquals("painters whose request has no size", emptyList<String>(), unsized.filterNot { it in KEPT })
        assertEquals("stale entries", emptyList<String>(), KEPT.keys.filterNot { it in unsized })
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            @Composable fun Extra(previewUrl: String, size: Dp) {
                Image(
                    painter = rememberAsyncImagePainter(
                        model = ImageRequest.Builder(context).data(previewUrl).build(),
                        imageLoader = imageLoader
                    ),
                    modifier = Modifier.size(size)
                )
                Image(painter = rememberAsyncImagePainter(image.bytes, imageLoader = loader), modifier = Modifier.size(48.dp))
                val sized = remember(url) { ImageRequest.Builder(context).data(url).size(px, px).build() }
                Image(painter = rememberAsyncImagePainter(model = sized, imageLoader = loader))
                val named = ImageRequest.Builder(context).data(url).build()
                Image(painter = rememberAsyncImagePainter(model = named, imageLoader = loader))
            }
        """.trimIndent()
        assertEquals(listOf("an unsized builder", "a raw model image.bytes", "named has no size"), unsized(earlier, emptyMap()))
        val throughABuilder = """
            fun buildPreviewRequest(context: Context, url: String, px: Int) = ImageRequest.Builder(context).data(url).size(px, px).build()
            fun buildLooseRequest(context: Context, url: String) = ImageRequest.Builder(context).data(url).build()
            @Composable fun Two(url: String) {
                val sized = remember(url) { buildPreviewRequest(context, url, 64) }
                val thumbnail = rememberViewerImagePainter(request = sized, imageLoader = loader)
                val loose = remember(url) { buildLooseRequest(context, url) }
                Image(painter = rememberAsyncImagePainter(model = loose, imageLoader = loader))
            }
        """.trimIndent()
        assertEquals(listOf("loose has no size"), unsized(throughABuilder, sizedBuilders(requestBuilderBodies(throughABuilder))))
        val throughTheHelper = """
            @Composable fun rememberImageRequestWithin(data: Any, width: Dp): ImageRequest = rememberImageRequestWithinPx(data, 1)
            @Composable fun rememberImageRequestWithinPx(data: Any, px: Int): ImageRequest = remember { ImageRequest.Builder(c).data(data).size(px, px).build() }
            @Composable fun Three(url: String) {
                Image(painter = rememberAsyncImagePainter(model = rememberImageRequestWithin(url, 44.dp), imageLoader = loader))
                Image(painter = rememberAsyncImagePainter(model = com.app.rememberImageRequestWithin(url, 44.dp), imageLoader = loader))
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), unsized(throughTheHelper, sizedBuilders(requestBuilderBodies(throughTheHelper))))
    }

    private companion object {
        val KEPT = mapOf(
            "ViewerImagePainter.kt: request is handed in" to
                "rememberViewerImagePainter is a painter of this rule too: its request is looked at where it is called",
        )

        val PAINTER = Regex("""\b(?:rememberAsyncImagePainter|rememberViewerImagePainter)\(""")
        private val BUILDER = Regex("""\bfun\s+(?:[\w.]+\.)?(\w*Request\w*)\s*\(""")
        private val BUILDER_CALL = Regex("""\b(\w*Request\w*)\s*\(""")

        /** Whether [text] says the size itself or through a builder of the app that does. */
        private fun sized(text: String, builders: Map<String, Boolean>): Boolean =
            SIZE.containsMatchIn(text) || BUILDER_CALL.findAll(text).any { builders[it.groupValues[1]] == true }

        /** The functions named with `Request` of [source], each with its body. */
        fun requestBuilderBodies(source: String): Map<String, String> {
            val code = blankCommentsAndStrings(source)
            return BUILDER.findAll(code).associate { it.groupValues[1] to statementFrom(code, it.range.last) }
        }

        /** Whether each builder says the size, in its body or through another builder that does. */
        fun sizedBuilders(bodies: Map<String, String>): Map<String, Boolean> {
            val sized = bodies.filterValues { SIZE.containsMatchIn(it) }.keys.toMutableSet()
            do {
                val more = bodies.filter { (name, body) ->
                    name !in sized && BUILDER_CALL.findAll(body).any { it.groupValues[1] in sized }
                }.keys
                sized += more
            } while (more.isNotEmpty())
            return bodies.keys.associateWith { it in sized }
        }
        private val SIZE = Regex("""\.size\(""")

        fun unsized(source: String, builders: Map<String, Boolean>): List<String> {
            val code = blankCommentsAndStrings(source)
            return PAINTER.findAll(code).filterNot { code.substring(0, it.range.first).trimEnd().endsWith("fun") }.mapNotNull { call ->
                val arguments = between(code, call.range.last)
                val model = Regex("""^\s*(?:\w+\s*=(?!=)\s*)?""").find(arguments)!!.let { arguments.substring(it.range.last + 1) }
                    .let { firstArgument(it) }.trim().replace(Regex("""^(?:[a-z]\w*\.)+(?=[A-Za-z]\w*\()"""), "")
                when {
                    sized(model, builders) -> null
                    model.startsWith("ImageRequest.Builder") || model.startsWith("remember") ->
                        if (sized(model, builders)) null else "an unsized builder"
                    Regex("""^\w+$""").matches(model) -> {
                        val declared = Regex("""\bval\s+$model\b[^=]*=""").findAll(code.substring(0, call.range.first)).lastOrNull()
                            ?: return@mapNotNull "$model is handed in"
                        val initializer = statementFrom(code, declared.range.last + 1)
                        when {
                            sized(initializer, builders) -> null
                            "ImageRequest" in initializer || "Builder" in initializer ||
                                BUILDER_CALL.findAll(initializer).any { it.groupValues[1] in builders } -> "$model has no size"
                            else -> "a raw model $model"
                        }
                    }
                    else -> "a raw model $model"
                }
            }.toList()
        }

        /** The text inside the brackets that open at [open]. */
        private fun between(code: String, open: Int): String {
            var depth = 0
            var at = open
            while (at < code.length) {
                when (code[at]) { '(', '{', '[' -> depth++; ')', '}', ']' -> depth-- }
                if (depth == 0) break
                at++
            }
            return code.substring(open + 1, at)
        }

        /** The first argument of a list of them: up to the first comma outside brackets. */
        private fun firstArgument(arguments: String): String {
            var depth = 0
            arguments.forEachIndexed { index, char ->
                when (char) { '(', '{', '[' -> depth++; ')', '}', ']' -> depth--; ',' -> if (depth == 0) return arguments.substring(0, index) }
            }
            return arguments
        }

        /** One statement from [from]: up to a line end outside brackets that no `.` continues. */
        private fun statementFrom(code: String, from: Int): String {
            var depth = 0
            var at = from
            while (at < code.length) {
                when (code[at]) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> depth--
                    '\n' -> if (depth <= 0 && !code.substring(at + 1).trimStart().startsWith(".")) break
                }
                at++
            }
            return code.substring(from, at)
        }
    }
}
