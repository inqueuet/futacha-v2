package com.valoser.futacha.shared.ui.board.saved

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.repository.SavedThreadRepository

/**
 * The saved threads list as last loaded (11-5). The futacha mode keeps it with the saved threads back stack entry,
 * so back from a thread opened from the list shows the list at once and reloads it quietly. Elsewhere the screen makes
 * a fresh one each time, which loads as before.
 */
class SavedThreadsListViewModel : ViewModel() {
    var threads by mutableStateOf<List<SavedThread>>(emptyList())
    var isLoading by mutableStateOf(true)
    var totalSize by mutableLongStateOf(0L)
    var loadError by mutableStateOf<String?>(null)

    /** True once a load for [repository] has finished without an error. */
    var hasLoaded by mutableStateOf(false)
        private set
    private var repository: SavedThreadRepository? = null

    /** Starts over when the screen is given another repository. */
    fun bind(repository: SavedThreadRepository) {
        if (this.repository === repository) return
        this.repository = repository
        threads = emptyList()
        isLoading = true
        totalSize = 0L
        loadError = null
        hasLoaded = false
    }

    fun loaded() {
        hasLoaded = true
    }
}
