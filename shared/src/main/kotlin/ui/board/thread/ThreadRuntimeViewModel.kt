package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Job
/**
 * A thread's loaded content and its refresh bookkeeping (11-5). In the futacha mode the owner is the thread's back
 * stack entry, which is always on top and leaves when the thread closes, so the lifetime is the screen's as before.
 * The jobs still run in the screen's scope; [releaseScreen] clears what they leave behind when the screen goes.
 */
internal class ThreadRuntimeViewModel : ViewModel() {
    val uiState: MutableState<ThreadUiState> = mutableStateOf(ThreadUiState.Loading)
    val isRefreshing: MutableState<Boolean> = mutableStateOf(false)
    val refreshThreadJob: MutableState<Job?> = mutableStateOf(null)
    val manualRefreshGeneration: MutableState<Long> = mutableLongStateOf(0L)

    fun releaseScreen() {
        refreshThreadJob.value?.cancel()
        refreshThreadJob.value = null
        isRefreshing.value = false
    }

    override fun onCleared() {
        refreshThreadJob.value?.cancel()
    }
}

@Composable
internal fun rememberThreadRuntimeViewModel(boardId: String, threadId: String): ThreadRuntimeViewModel {
    // An opened MHT file reuses this screen inside the saved threads entry: that entry outlives each file, so the
    // file's view keeps its holder with the screen, as before, and opening it again starts empty.
    val runtime: ThreadRuntimeViewModel = if (LocalFutachaStaticThreadView.current) {
        androidx.compose.runtime.remember(boardId, threadId) { ThreadRuntimeViewModel() }
    } else {
        viewModel(key = "ThreadRuntime:$boardId:$threadId") { ThreadRuntimeViewModel() }
    }
    DisposableEffect(runtime) {
        onDispose { runtime.releaseScreen() }
    }
    return runtime
}
