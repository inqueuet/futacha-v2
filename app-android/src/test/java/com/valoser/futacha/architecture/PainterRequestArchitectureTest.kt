package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A request whose use of the network changes is drawn by `rememberViewerImagePainter`, which makes a painter for each
 * request. Coil compares two requests by their picture, size and cache keys only: given to a painter already there, one
 * that differs in the network alone is taken for the first. The original of a thumbnail was then never fetched when the
 * thumbnail came late, and its download went on when the line became metered.
 */
class PainterRequestArchitectureTest {
    private val decides = Regex("""\.networkCachePolicy\s*\(""")
    private val direct = Regex("""\b(?:rememberAsyncImagePainter|(?:Subcompose)?AsyncImage)\s*\(""")

    private fun keepsTheFirst(code: String) = blankCommentsAndStrings(code).let { decides.containsMatchIn(it) && direct.containsMatchIn(it) }

    @Test fun aRequestThatDecidesOnTheNetworkHasAPainterOfItsOwn() {
        val ui = ProductionCode.files.filter { "/ui/" in it.path }
        assertTrue("the requests that decide were found", ui.count { decides.containsMatchIn(it.text) } >= 2)
        assertEquals("draw it with rememberViewerImagePainter", emptyList<String>(), ui.filter { keepsTheFirst(it.text) }.map { it.nameWithExtension })
    }

    @Test fun theRuleSeesTheEarlierForm() {
        val built = "val request = ImageRequest.Builder(c).networkCachePolicy(if (now) CachePolicy.ENABLED else CachePolicy.DISABLED).build()\n"
        assertTrue(keepsTheFirst(built + "val painter = rememberAsyncImagePainter(model = request, imageLoader = loader)"))
        assertTrue(keepsTheFirst(built + "AsyncImage(request, null)"))
        assertFalse(keepsTheFirst(built + "val image = rememberViewerImagePainter(request, loader)"))
    }
}
