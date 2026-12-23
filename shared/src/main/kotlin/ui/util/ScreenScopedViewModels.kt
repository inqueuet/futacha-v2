package com.valoser.futacha.shared.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import kotlin.reflect.KClass

/**
 * A ViewModel store that lives exactly as long as one screen's composition (11-5C, U-1): every composition of the
 * screen gets its own model, and leaving the composition clears it, as `remember` did. Two compositions of the same
 * screen (a key change swaps one for the other in the same frame) never share a model.
 *
 * Phase 12 replaces this owner with the Navigation 3 entry's store; the models stay the same.
 */
internal class ScreenScopedViewModelStore {
    private val store = ViewModelStore()

    fun <T : ViewModel> get(modelClass: KClass<T>, create: () -> T): T =
        ViewModelProvider.create(store, object : ViewModelProvider.Factory {
            override fun <V : ViewModel> create(modelClass: KClass<V>, extras: CreationExtras): V {
                @Suppress("UNCHECKED_CAST")
                return create() as V
            }
        })[modelClass]

    fun clear() = store.clear()
}

@Composable
internal inline fun <reified T : ViewModel> rememberScreenScopedViewModel(noinline create: () -> T): T {
    val scoped = remember { ScreenScopedViewModelStore() }
    DisposableEffect(scoped) {
        onDispose { scoped.clear() }
    }
    // [create] makes the model only the first time it is asked for, so the first composition's is the one meant.
    @Suppress("StaleCaptureInEffect")
    val model = remember(scoped) { scoped.get(T::class, create) }
    return model
}
