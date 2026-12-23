package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SQLite puts every number before every text, and the store's arguments are bound as text. A column compares by its own
 * type; an expression (`COALESCE(..)`, `length(..)`) has none, so `COALESCE(a,b)<=?` was always true and took back every
 * batch still being sent. Such a compare names the type: `CAST(? AS INTEGER)`.
 */
class SqlTypedCompareArchitectureTest {
    private companion object {
        val COMPARE = Regex("""\b(\w+)\([^()?"]*\)\s*(?:<=|>=|<>|!=|<|>|=|BETWEEN \d+ AND)\s*\?(?![\w.(])""")
        /**
         * `length(..)` limits that have never held anything back, for the same reason. Left so on purpose: held to now,
         * they would hide rows an earlier version stored and this one reads. Every writer keeps to its limit itself.
         */
        const val LENGTH = "length"
        /** Compares a text with a text. */
        const val SUBSTR = "substr"
    }

    @Test fun anExpressionComparedWithAnArgumentNamesItsType() {
        val found = ProductionCode.files.flatMap { file ->
            COMPARE.findAll(file.text).filter { it.groupValues[1] !in setOf(LENGTH, SUBSTR) }.map { "${file.nameWithExtension}: ${it.value}" }
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun theCheckSeesTheFormThatWasWrong() {
        assertEquals("COALESCE", COMPARE.find("state='sending' AND COALESCE(sending_started_at,next_attempt_at)<=?\"")!!.groupValues[1])
        assertEquals(null, COMPARE.find("COALESCE(a,b)<=CAST(? AS INTEGER)"))
    }
}
