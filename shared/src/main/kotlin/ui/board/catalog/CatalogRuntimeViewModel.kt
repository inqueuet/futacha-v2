package com.valoser.futacha.shared.ui.board.catalog

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.valoser.futacha.shared.model.CatalogItem
import kotlinx.coroutines.Job
/**
 * A board catalog's loaded content (11-5). In the futacha mode the owner is the catalog's back stack entry, so the
 * content outlives the screen while a thread is open above it and the catalog comes back as it was instead of
 * loading again. Leaving the catalog (popping its entry) clears it.
 *
 * The load jobs still run in the screen's scope: a load that has not finished when the screen leaves stops, and
 * [releaseScreen] puts the state back so the next visit loads.
 */
internal class CatalogRuntimeViewModel : ViewModel() {
    val uiState: MutableState<CatalogUiState> = mutableStateOf(CatalogUiState.Loading)
    val isRefreshing: MutableState<Boolean> = mutableStateOf(false)
    val catalogLoadJob: MutableState<Job?> = mutableStateOf(null)
    val catalogLoadGeneration: MutableState<Long> = mutableLongStateOf(0L)
    val lastCatalogItems: MutableState<List<CatalogItem>> = mutableStateOf(emptyList())

    /** The board, mode and repository the shown content was loaded for. */
    private var shownLoadKey: Any? = null

    /** True when the content on show is a finished load for [key]; the screen then skips its initial load. */
    fun hasFinishedLoadFor(key: Any): Boolean {
        val shown = uiState.value as? CatalogUiState.Success ?: return false
        return shownLoadKey == key && !shown.partial && catalogLoadJob.value == null
    }

    fun startedLoadFor(key: Any) {
        shownLoadKey = key
    }

    /** The screen left: its scope cancelled any running load, so nothing may look busy or finished on return. */
    fun releaseScreen() {
        val running = catalogLoadJob.value
        running?.cancel()
        catalogLoadJob.value = null
        isRefreshing.value = false
        if (running != null) shownLoadKey = null
    }

    override fun onCleared() {
        catalogLoadJob.value?.cancel()
    }
}

/**
 * One value per stay of the futacha mode's navigation in composition, part of the catalog's load key. The catalog's
 * ViewModel belongs to its back stack entry, and an entry is cleared when it is popped. When the whole navigation
 * leaves composition without popping (a mode switch that failed and was rolled back, the network error screen and
 * its retry) the entry's ViewModel stays in the Activity's store, and a board opened again showed the catalog from
 * before without loading it (Phase 11 audit). With this in the key, content loaded during another stay does not
 * count as loaded. Null outside that navigation (tests that host a screen directly, the other modes).
 */
internal val LocalFutachaNavigationStay = androidx.compose.runtime.staticCompositionLocalOf<Any?> { null }

@Composable
internal fun rememberCatalogRuntimeViewModel(saveableKey: String): CatalogRuntimeViewModel =
    viewModel(key = "CatalogRuntime:$saveableKey") { CatalogRuntimeViewModel() }
