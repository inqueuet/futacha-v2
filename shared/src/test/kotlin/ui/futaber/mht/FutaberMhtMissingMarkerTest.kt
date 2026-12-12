package com.valoser.futacha.shared.ui.futaber.mht

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A page whose posts lack the body's markers: the bodies are not mixed up, and reading it stays about linear. */
class FutaberMhtMissingMarkerTest {
    private fun article(no: Int, body: String) = "<article class=\"res\" data-no=\"$no\">$body</article>"

    @Test fun missingOpeningOrClosingMarkersDoNotMixTheBodies() {
        val page = article(1, "<!--msg-->one<!--/msg-->") +
            article(2, "no opening<!--/msg-->") +
            article(3, "<!--msg-->no closing") +
            article(4, "<!--msg-->four<!--/msg-->")
        val posts = FutaberMhtThreadHtml.parse(page)
        assertEquals(listOf("1", "2", "3", "4"), posts.map { it.id })
        assertEquals(listOf("one", "", "", "four"), posts.map { it.messageHtml })
    }

    private fun millisFor(count: Int): Long {
        val page = article(1, "a".repeat(2048)).repeat(count)
        val start = System.nanoTime()
        assertEquals(count, FutaberMhtThreadHtml.parse(page).size)
        return (System.nanoTime() - start) / 1_000_000
    }

    /** It took 0.9 s for 2,000 such posts (each one searched the rest of the page); twice the posts is now about twice the time. */
    @Test fun postsWithoutMarkersAreReadInTimeAboutLinearInTheirNumber() {
        repeat(3) { millisFor(500) } // warm-up
        val twoThousand = millisFor(2_000)
        val fourThousand = millisFor(4_000)
        assertTrue(fourThousand < 500, "4,000 posts took $fourThousand ms")
        assertTrue(fourThousand <= maxOf(4 * twoThousand, 100), "2,000 took $twoThousand ms, 4,000 took $fourThousand ms")
    }

    @Test fun aCancelledReadStopsAtTheNextCheck() {
        val page = article(1, "x").repeat(1_000)
        var checks = 0
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            FutaberMhtThreadHtml.parse(page) { if (++checks > 1) throw kotlinx.coroutines.CancellationException("stopped") }
        }
        assertEquals(2, checks)
    }
}
