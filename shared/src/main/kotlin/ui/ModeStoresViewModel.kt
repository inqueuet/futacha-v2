package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * A mode's stores as its host shows them (11-5F, 11-5T): the stored settings once loaded, the lightweight switch, the
 * boards, the history and the NG rules. Null means not read yet; the ふたばー and ふたったー hosts show their loading
 * screen until all four are there, as before. The owner is the Activity, which shows one mode, so the lifetime is the
 * mode's.
 */
internal class ModeStoresViewModel(
    stateStore: AppStateStore,
    compatibilityStore: ClassicStore?
) : ViewModel() {
    val preferences: StateFlow<Map<String, String>?> = flow {
        if (compatibilityStore == null) {
            emit(emptyMap())
        } else {
            compatibilityStore.isLoaded.first { it }
            compatibilityStore.preferences.collect { emit(it) }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val lightweight: StateFlow<Boolean?> = stateStore.isLightweightModeEnabled
        .map<Boolean, Boolean?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val boards: StateFlow<List<BoardSummary>?> = stateStore.observedBoards
        .map<List<BoardSummary>, List<BoardSummary>?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val history: StateFlow<List<ThreadHistoryEntry>?> = stateStore.observedHistory
        .map<List<ThreadHistoryEntry>, List<ThreadHistoryEntry>?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val ngRules: StateFlow<List<ClassicNgRule>> = (compatibilityStore?.ngRules ?: flowOf(emptyList()))
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    companion object {
        /** A test that hosts a mode twice with other stores must not get the first stores' model. */
        fun key(mode: String, stateStore: AppStateStore, compatibilityStore: ClassicStore?): String =
            "ModeStores:$mode:${System.identityHashCode(stateStore)}:${System.identityHashCode(compatibilityStore)}"
    }
}

@Composable
internal fun rememberModeStoresViewModel(
    mode: String,
    stateStore: AppStateStore,
    compatibilityStore: ClassicStore?
): ModeStoresViewModel =
    viewModel(key = ModeStoresViewModel.key(mode, stateStore, compatibilityStore)) {
        ModeStoresViewModel(stateStore, compatibilityStore)
    }
