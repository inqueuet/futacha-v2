package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.saved.SavedThreadsListViewModel

class SavedThreadsListViewModelTest {
    private fun repository() = SavedThreadRepository(InMemoryFileSystem(), baseDirectory = "saved_threads")

    @Test
    fun theSameRepositoryKeepsTheLoadedList() {
        val repository = repository()
        val list = SavedThreadsListViewModel()
        list.bind(repository)
        list.totalSize = 42L
        list.isLoading = false
        list.loaded()

        list.bind(repository)

        assertTrue(list.hasLoaded)
        assertEquals(42L, list.totalSize)
    }

    @Test
    fun anotherRepositoryStartsOver() {
        val list = SavedThreadsListViewModel()
        list.bind(repository())
        list.totalSize = 42L
        list.isLoading = false
        list.loadError = "x"
        list.loaded()

        list.bind(repository())

        assertFalse(list.hasLoaded)
        assertTrue(list.isLoading)
        assertEquals(0L, list.totalSize)
        assertNull(list.loadError)
    }
}
