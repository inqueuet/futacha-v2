package com.valoser.futacha.shared.ui.ftutter

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * audit2 S14-01: ふたったー風's catalog scrolls only the grid it shows (the other gets a request). scrollToItem on the
 * grid not shown waits for a layout that never comes, so 上へ/下へ, TOP/BOTTOM and the return to the top after a pull
 * from the bottom stopped there.
 */
class FtutterCatalogScrollShownSourceTest {
    private val catalog = File("src/main/kotlin/ui/ftutter/FtutterCatalog.kt").readText()

    @Test
    fun onlyTheShownGridIsScrolledAndWaitedFor() {
        // The two suspending calls left are the ones inside scrollShownTo, each behind its own branch.
        assertEquals(1, Regex("""holder\.gridState\.scrollToItem|(?<![.\w])gridState\.scrollToItem\(""").findAll(catalog).count())
        assertEquals(1, Regex("""staggeredState\.scrollToItem\(""").findAll(catalog).count())
        assertEquals(5, Regex("""holder\.scrollShownTo\(settings\.sameHeight, """).findAll(catalog).count())
        val helper = catalog.substring(catalog.indexOf("suspend fun scrollShownTo("), catalog.indexOf("var scrolledBoardId"))
        assertTrue("staggeredState.requestScrollToItem(index)" in helper && "gridState.requestScrollToItem(index)" in helper)
    }
}
