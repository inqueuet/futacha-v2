package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.ui.util.rememberScreenScopedViewModel

/**
 * The としあき mode's workspace and its copies of the store (11-5C, first stage): the screen state the reducer changes,
 * and the boards, histories, settings and NG rules with their loaded flags. The mode's screen still fills and changes
 * them exactly as before.
 *
 * The mode's screens and behaviour must not change (U-1), so the owner is the screen's own store: each composition of
 * the mode gets a fresh model and leaving it clears the model, as `remember` did. Phase 12 changes the owner when the
 * mode moves to Navigation 3.
 */
internal class ToshiakiWorkspaceViewModel : ViewModel() {
    val stateState = mutableStateOf(ClassicWorkspaceState())
    var state by stateState
    val boardsState = mutableStateOf<List<ClassicBoard>>(emptyList())
    var boards by boardsState
    val boardsLoadedState = mutableStateOf(false)
    var boardsLoaded by boardsLoadedState
    val historiesState = mutableStateOf<List<ClassicHistoryEntry>>(emptyList())
    var histories by historiesState
    val historiesLoadedState = mutableStateOf(false)
    var historiesLoaded by historiesLoadedState
    val workspaceLoadedState = mutableStateOf(false)
    var workspaceLoaded by workspaceLoadedState
    val preferencesState = mutableStateOf<Map<String, String>>(emptyMap())
    var preferences by preferencesState
    val preferencesLoadedState = mutableStateOf(false)
    var preferencesLoaded by preferencesLoadedState
    val ngRulesState = mutableStateOf<List<ClassicNgRule>>(emptyList())
    var ngRules by ngRulesState
}

@Composable
internal fun rememberCompatWorkspaceViewModel(): ToshiakiWorkspaceViewModel =
    rememberScreenScopedViewModel { ToshiakiWorkspaceViewModel() }
