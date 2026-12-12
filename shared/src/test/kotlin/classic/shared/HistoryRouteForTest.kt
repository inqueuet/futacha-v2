package com.valoser.futacha.shared.classic.shared

import org.junit.rules.ExternalResource

/**
 * 12-S7 (docs/archive/v2-phase13-design-12-S7.md 8-1): today's characterization tests on an imported device's history - the
 * compatibility stores made by androidCompatibilityStore() keep としあき(仮)'s history on history_entry's rows (taken
 * as imported before their first read) and are not tied to the statement log (design 8-8: the rows' statements are
 * pinned by the tests' expectations and the comparison tests, not by a log).
 */
object HistoryRouteForTest {
    @Volatile var onTable: Boolean = false

    /** Sets [onTable] around each test of the class that holds it as a rule. */
    class OnTable : ExternalResource() {
        override fun before() { onTable = true }
        override fun after() { onTable = false }
    }
}
