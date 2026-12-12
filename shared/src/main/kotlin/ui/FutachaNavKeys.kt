package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import kotlinx.serialization.Serializable

/**
 * The futacha mode's Navigation 3 destinations (11-4 (b), docs/archive/v2-phase11-design-11-4.md). The back stack is derived
 * from [FutachaNavigationState], which stays the one saved source of truth, so the two never disagree.
 */
@Serializable
internal sealed interface FutachaNavKey : NavKey {
    @Serializable data object BoardManagement : FutachaNavKey
    @Serializable data object SavedThreads : FutachaNavKey
    @Serializable data class Catalog(val boardId: String) : FutachaNavKey
    @Serializable data class Thread(val boardId: String, val threadId: String) : FutachaNavKey
    @Serializable data class MixCatalog(val mixId: String) : FutachaNavKey
    @Serializable data class MissingBoard(val boardId: String) : FutachaNavKey
    @Serializable data class MissingMix(val mixId: String) : FutachaNavKey
}

/**
 * The back stack for [destination]: the board list at the bottom, then what the screen on top returns to. A thread
 * sits on the saved threads it was opened from, the MIX it was opened from, or its board's catalog.
 */
internal fun futachaBackStack(state: FutachaNavigationState, destination: FutachaDestination): List<FutachaNavKey> {
    val root = FutachaNavKey.BoardManagement
    return when (destination) {
        FutachaDestination.BoardManagement -> listOf(root)
        FutachaDestination.SavedThreads -> listOf(root, FutachaNavKey.SavedThreads)
        is FutachaDestination.MissingBoard -> listOf(root, FutachaNavKey.MissingBoard(destination.missingBoardId))
        is FutachaDestination.MixCatalog -> listOf(root, FutachaNavKey.MixCatalog(destination.mix.definition.id))
        is FutachaDestination.MissingMix -> listOf(root, FutachaNavKey.MissingMix(destination.mixId))
        is FutachaDestination.Catalog -> listOf(root, FutachaNavKey.Catalog(destination.board.id))
        is FutachaDestination.Thread -> {
            val under = when {
                state.isSavedThreadsVisible -> FutachaNavKey.SavedThreads
                state.selectedMixId != null -> FutachaNavKey.MixCatalog(state.selectedMixId)
                else -> FutachaNavKey.Catalog(destination.board.id)
            }
            listOf(root, under, FutachaNavKey.Thread(destination.board.id, destination.threadId))
        }
    }
}

/**
 * One entry at a time, with no previous entries for NavDisplay to go back to: each futacha screen keeps its own Back
 * handling (drawer, search, then the screen's way back), as before NavDisplay. NavDisplay's own Back would only run
 * where no screen handler is enabled, and would then differ from today.
 */
internal class FutachaScreensOwnBackSceneStrategy : SceneStrategy<FutachaNavKey> {
    override fun SceneStrategyScope<FutachaNavKey>.calculateScene(entries: List<NavEntry<FutachaNavKey>>): Scene<FutachaNavKey> =
        FutachaSingleEntryScene(entries.last())
}

private class FutachaSingleEntryScene(private val entry: NavEntry<FutachaNavKey>) : Scene<FutachaNavKey> {
    override val key: Any get() = entry.contentKey
    override val entries: List<NavEntry<FutachaNavKey>> = listOf(entry)
    override val previousEntries: List<NavEntry<FutachaNavKey>> = emptyList()
    override val content: @Composable () -> Unit = { entry.Content() }

    override fun equals(other: Any?): Boolean = other is FutachaSingleEntryScene && other.entry == entry
    override fun hashCode(): Int = entry.hashCode()
}
