package com.valoser.futacha.shared.state.room.rowset

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * 12-S4: the row sets' imports, per source, for the settings' notice (design 1-3's table, per source: "移せていません"
 * with the count, and "もう一度試す" after 10). [failure] is the worst source's (the most failures); null while
 * nothing failed.
 */
object RowSetImportStatus {
    data class Failure(val failures: Int, val gaveUp: Boolean)

    private val sources = MutableStateFlow<Map<String, Failure>>(emptyMap())
    private val state = MutableStateFlow<Failure?>(null)
    val failure: StateFlow<Failure?> = state

    /** Per source: resets its count on the open database; false when there is nothing to reset. */
    private val resets = java.util.concurrent.ConcurrentHashMap<String, suspend () -> Boolean>()

    internal fun setReset(source: String, reset: suspend () -> Boolean) {
        resets[source] = reset
    }

    internal fun report(source: String, failures: Int, gaveUp: Boolean) {
        sources.update { current -> if (failures == 0 && !gaveUp) current - source else current + (source to Failure(failures, gaveUp)) }
        state.value = sources.value.values.maxByOrNull { it.failures }
    }

    /** "もう一度試す": every source that failed starts again from 0 at the next start. False when nothing was reset. */
    suspend fun retry(): Boolean {
        var any = false
        sources.value.keys.forEach { source ->
            val reset = resets[source] ?: return@forEach
            if (reset()) {
                any = true
                sources.update { it + (source to Failure(0, gaveUp = false)) }
            }
        }
        if (any) state.value = sources.value.values.maxByOrNull { it.failures }
        return any
    }

    /** Tests: forgets every source. */
    internal fun clearForTest() {
        sources.value = emptyMap()
        state.value = null
        resets.clear()
    }
}
