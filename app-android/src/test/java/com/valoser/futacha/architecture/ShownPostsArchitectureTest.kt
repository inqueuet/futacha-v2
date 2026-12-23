package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a summary may read is decided where the screen decides what it hides: each place that makes the shown posts is
 * listed with the posts it keeps out, a `WithheldPosts` (made only with what picture NG answered). A new one has to say
 * which posts its screen hides.
 */
class ShownPostsArchitectureTest {
    @Test fun theShownPostsAreMadeOnlyWhereTheHiddenOnesAreKnown() {
        val made = ProductionCode.files.flatMap { file ->
            Regex("""ShownPosts\.(?:of|received)\(.*""").findAll(file.text).map { "${file.nameWithExtension}: ${it.value.substringAfter("ShownPosts.").trim()}" }
        }.sorted()
        assertEquals(
            listOf(
                "FutaberThreadAi.kt: of(page.posts, out)) }",
                "OnDeviceAiService.kt: received(toPosts())",
                "ThreadScreenContentHost.kt: of(aiSourcePosts, it) }",
                // The posts the NG filter left (the AI's own hiding is not in it), without the ones with a picture not judged.
                "ToshiakiThreadHiding.kt: of(snapshot.copy(posts = left.left).toThreadPage(tabKey).posts, withheld))",
            ),
            made
        )
    }
}
