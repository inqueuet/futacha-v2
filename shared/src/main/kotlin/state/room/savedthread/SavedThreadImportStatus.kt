package com.valoser.futacha.shared.state.room.savedthread

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 12-S2: the auto-save index import's state for the settings' notice (design 1-3's table, per source: "移せていません"
 * with the count, and "もう一度試す" after [SavedThreadIndexImporter.MAX_FAILURES]). Null while nothing failed.
 */
object SavedThreadImportStatus {
    data class Failure(val failures: Int, val gaveUp: Boolean)

    private val state = MutableStateFlow<Failure?>(null)
    val failure: StateFlow<Failure?> = state

    @Volatile internal var resetFailures: (suspend () -> Boolean)? = null

    internal fun report(outcome: SavedThreadIndexImporter.Outcome) {
        state.value = when (outcome) {
            is SavedThreadIndexImporter.Outcome.Failed -> Failure(outcome.failures, gaveUp = outcome.failures >= SavedThreadIndexImporter.MAX_FAILURES)
            is SavedThreadIndexImporter.Outcome.GaveUp -> Failure(outcome.failures, gaveUp = true)
            else -> null
        }
    }

    /** "もう一度試す": the count goes back to 0, so the next start tries again. False when there is nothing to reset. */
    suspend fun retry(): Boolean {
        val reset = resetFailures ?: return false
        if (!reset()) return false
        state.value = Failure(0, gaveUp = false)
        return true
    }
}
