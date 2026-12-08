package com.valoser.futacha.shared.ui.board

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * audit2 S07B-01: ふたちゃ's thread image NG (pHash) hides posts as their hashes arrive (stored ones first), like the
 * viewer and the gallery, instead of waiting until every unknown picture was fetched.
 */
class FutachaThreadPhashProgressiveSourceTest {
    private val projection = File("src/main/kotlin/ui/board/FutachaThreadProjection.kt").readText()

    @Test
    fun theThreadUsesTheProgressiveHashCollection() {
        assertTrue("collectCompatImagePhashHiddenPostNos(" in projection)
        assertTrue("{ value = it }" in projection)
        assertTrue("value = compatImagePhashHiddenPostNos(" !in projection)
    }
}
