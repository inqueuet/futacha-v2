package com.valoser.futacha.shared.ui.compat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.valoser.futacha.shared.compat.CompatBoard
import com.valoser.futacha.shared.compat.CompatHistoryEntry
import com.valoser.futacha.shared.compat.CompatNgRule
import com.valoser.futacha.shared.compat.CompatibilityWorkspaceState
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
internal class CompatWorkspaceViewModel : ViewModel() {
    var state by mutableStateOf(CompatibilityWorkspaceState())
    var boards by mutableStateOf<List<CompatBoard>>(emptyList())
    var boardsLoaded by mutableStateOf(false)
    var histories by mutableStateOf<List<CompatHistoryEntry>>(emptyList())
    var historiesLoaded by mutableStateOf(false)
    var workspaceLoaded by mutableStateOf(false)
    var preferences by mutableStateOf<Map<String, String>>(emptyMap())
    var preferencesLoaded by mutableStateOf(false)
    var ngRules by mutableStateOf<List<CompatNgRule>>(emptyList())
}

@Composable
internal fun rememberCompatWorkspaceViewModel(): CompatWorkspaceViewModel =
    rememberScreenScopedViewModel { CompatWorkspaceViewModel() }
