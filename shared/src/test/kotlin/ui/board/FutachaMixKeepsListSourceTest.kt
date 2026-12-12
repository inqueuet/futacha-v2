package com.valoser.futacha.shared.ui.board

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.mix.FutachaMixScreen

/**
 * audit2 S06-02: each batch of resolved titles re-ran the MIX list's producers, which emptied the list first, so
 * 「表示できるスレッドがありません」 flashed and the grid left composition. The last list now stays until the next is
 * ready; only another MIX's list is cleared.
 */
class FutachaMixKeepsListSourceTest {
    private val screen = File("src/main/kotlin/ui/board/mix/FutachaMixScreen.kt").readText()

    private fun producer(name: String): Pair<String, String> {
        val start = screen.indexOf("val $name by produceState<List<MixEntry>>(")
        assertTrue(start >= 0, name)
        val bodyStart = screen.indexOf("{\n", start) + 2
        return screen.substring(start, bodyStart) to screen.substring(bodyStart, bodyStart + 120).trimStart()
    }

    @Test
    fun theListProducersDoNotEmptyTheListBeforeTheNextIsReady() {
        for (name in listOf("ruleFiltered", "entries")) {
            val (header, body) = producer(name)
            assertTrue("definition.id" in header, header)
            assertTrue(!body.startsWith("value = emptyList()"), body)
            assertTrue(body.startsWith("if (") && "!= definition.id) value = emptyList()" in body.lineSequence().first(), body)
        }
    }
}
