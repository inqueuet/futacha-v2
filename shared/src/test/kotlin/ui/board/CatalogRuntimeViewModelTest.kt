package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.CatalogPageContent
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.catalog.CatalogRuntimeViewModel
import com.valoser.futacha.shared.ui.board.catalog.catalogInitialLoadKey
import com.valoser.futacha.shared.ui.board.catalog.CatalogUiState

class CatalogRuntimeViewModelTest {
    private val key = listOf("https://may.2chan.net/b/", "Catalog")

    @Test
    fun aFinishedLoadForTheSameKeyIsKept() {
        val runtime = CatalogRuntimeViewModel()
        assertFalse(runtime.hasFinishedLoadFor(key))

        runtime.startedLoadFor(key)
        runtime.uiState.value = CatalogUiState.Success(CatalogPageContent(emptyList()))

        assertTrue(runtime.hasFinishedLoadFor(key))
        assertFalse(runtime.hasFinishedLoadFor(listOf("https://may.2chan.net/b/", "New")))
    }

    @Test
    fun aPartialOrRunningLoadIsNotKept() {
        val runtime = CatalogRuntimeViewModel()
        runtime.startedLoadFor(key)
        runtime.uiState.value = CatalogUiState.Success(CatalogPageContent(emptyList()), partial = true)
        assertFalse(runtime.hasFinishedLoadFor(key))

        runtime.uiState.value = CatalogUiState.Success(CatalogPageContent(emptyList()))
        runtime.catalogLoadJob.value = Job()
        assertFalse(runtime.hasFinishedLoadFor(key))
    }

    @Test
    fun leavingDuringALoadStopsItAndTheNextVisitLoads() {
        val runtime = CatalogRuntimeViewModel()
        runtime.startedLoadFor(key)
        runtime.uiState.value = CatalogUiState.Success(CatalogPageContent(emptyList()))
        val refresh = Job()
        runtime.catalogLoadJob.value = refresh
        runtime.isRefreshing.value = true

        runtime.releaseScreen()

        assertTrue(refresh.isCancelled)
        assertFalse(runtime.isRefreshing.value)
        assertFalse(runtime.hasFinishedLoadFor(key))
    }

    @Test
    fun leavingAfterAFinishedLoadKeepsIt() {
        val runtime = CatalogRuntimeViewModel()
        runtime.startedLoadFor(key)
        runtime.uiState.value = CatalogUiState.Success(CatalogPageContent(emptyList()))

        runtime.releaseScreen()

        assertTrue(runtime.hasFinishedLoadFor(key))
    }

    @Test
    fun backFromAThreadMatchesTheFinishedLoadThoughTheSharedWrapperIsNew() {
        // audit2 S06-01: the shared-board wrapper is created again when the catalog comes back; keyed on it, every
        // return from a thread missed the finished load and reloaded.
        val repository = com.valoser.futacha.shared.repo.mock.FakeBoardRepository()
        val store = java.lang.reflect.Proxy.newProxyInstance(
            com.valoser.futacha.shared.classic.ClassicStore::class.java.classLoader,
            arrayOf(com.valoser.futacha.shared.classic.ClassicStore::class.java)
        ) { _, method, _ -> error("Unexpected call: ${method.name}") } as com.valoser.futacha.shared.classic.ClassicStore
        val firstWrapper = FutachaSharedBoardRepository(repository, store, null)
        val returnWrapper = FutachaSharedBoardRepository(repository, store, null)
        kotlin.test.assertNotEquals<Any>(firstWrapper, returnWrapper)

        val runtime = CatalogRuntimeViewModel()
        runtime.startedLoadFor(catalogInitialLoadKey("https://may.2chan.net/b/", "Catalog", repository, null))
        runtime.uiState.value = CatalogUiState.Success(CatalogPageContent(emptyList()))
        runtime.releaseScreen()

        assertTrue(runtime.hasFinishedLoadFor(catalogInitialLoadKey("https://may.2chan.net/b/", "Catalog", repository, null)))
        // The real repository replacing Android's startup placeholder is still a new load.
        assertFalse(
            runtime.hasFinishedLoadFor(
                catalogInitialLoadKey(
                    "https://may.2chan.net/b/", "Catalog", com.valoser.futacha.shared.repo.mock.FakeBoardRepository(), null
                )
            )
        )
    }
}
