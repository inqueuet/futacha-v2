package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Nothing is written or asked for while composing (2026-12-15: a catalog marked a list as seen and asked for a scroll
 * during composition, behind Snapshot.withoutReadObservation; a composition thrown away kept the mark). Such work goes
 * into SideEffect, LaunchedEffect or a callback, so the escape that hides reads during composition is not used at all.
 */
class CompositionSideEffectArchitectureTest {
    private val escape = Regex("""\bwithoutReadObservation\b""")

    private fun findings(name: String, text: String) = if (escape.containsMatchIn(blankCommentsAndStrings(text))) listOf(name) else emptyList()

    @Test fun noProductionCodeHidesReadsDuringComposition() {
        val found = ProductionCode.files.flatMap { findings(it.nameWithExtension, it.text) }
        assertEquals("files using withoutReadObservation (do the work in a SideEffect instead)", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            fun KeepCatalogPlaceOnNewItems(items: List<*>) {
                Snapshot.withoutReadObservation { grid?.requestScrollToItem(0) }
            }
        """.trimIndent()
        assertEquals(listOf("CatalogPlaceOnNewItems.kt"), findings("CatalogPlaceOnNewItems.kt", earlier))
    }
}
