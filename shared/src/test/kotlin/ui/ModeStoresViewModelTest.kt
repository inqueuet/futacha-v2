package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

// 11-5F/11-5T: the ふたばー and ふたったー hosts read its stores with collectAsState(null); the mode's ViewModel now reads them, and the
// hosts still wait until all four are there.
@OptIn(ExperimentalCoroutinesApi::class)
class ModeStoresViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    @Test fun theStoresAreNullUntilReadThenFollowTheStore() = runTest(dispatcher) {
        val store = AppStateStore(BaseInMemoryPlatformStateStorage())
        val viewModel = ModeStoresViewModel(store, compatibilityStore = null)
        assertNull(viewModel.preferences.value)
        assertNull(viewModel.boards.value)
        assertNull(viewModel.history.value)
        assertNull(viewModel.lightweight.value)

        advanceUntilIdle()
        // Without a compatibility store the settings are empty at once, as before.
        assertEquals(emptyMap(), viewModel.preferences.value)
        assertEquals(emptyList(), viewModel.ngRules.value)

        val board = BoardSummary("b", "二次元裏", "test", "https://may.2chan.net/b/futaba.php", "")
        store.setBoards(listOf(board))
        // The store publishes from its own dispatcher; the model collects on the test's.
        val deadline = System.nanoTime() + 5_000_000_000L
        while (viewModel.boards.value != listOf(board) && System.nanoTime() < deadline) {
            advanceUntilIdle()
            Thread.sleep(10)
        }
        assertEquals(listOf(board), viewModel.boards.value)
    }

    @Test fun anotherStoreGetsAnotherModel() {
        val first = AppStateStore(BaseInMemoryPlatformStateStorage())
        val second = AppStateStore(BaseInMemoryPlatformStateStorage())
        assertNotEquals(ModeStoresViewModel.key("Futaber", first, null), ModeStoresViewModel.key("Futaber", second, null))
        assertEquals(ModeStoresViewModel.key("Futaber", first, null), ModeStoresViewModel.key("Futaber", first, null))
        assertNotEquals(ModeStoresViewModel.key("Futaber", first, null), ModeStoresViewModel.key("Ftutter", first, null))
    }
}
