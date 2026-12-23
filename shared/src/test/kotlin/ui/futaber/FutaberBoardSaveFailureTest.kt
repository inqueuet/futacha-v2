package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.FakePlatformStateStorage
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_LEGACY_DEFAULT_BOARD_MENU_URL
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Rule

/** Board changes the store did not save are not reported as made in futaber, and leave nothing waiting to open. */
class FutaberBoardSaveFailureTest {
    @get:Rule val never = NeverCalled()

    private val existing = BoardSummary(
        id = "b", name = "二次元裏", category = "", url = "https://may.2chan.net/b/futaba.php", description = ""
    )
    private val request = FutaberBoardAddRequest(name = "趣味", canonicalBoardUrl = "https://may.2chan.net/hobby/", threadId = "1")

    private suspend fun store(failWrites: Boolean): Pair<AppStateStore, FakePlatformStateStorage> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        store.setBoards(listOf(existing))
        storage.failBoardsUpdate = failWrites
        return store to storage
    }

    @Test fun aRequestedBoardThatIsNotSavedIsDroppedAndSaidSo() = runBlocking {
        val (store, _) = store(failWrites = true)
        val controller = FutaberBoardAddController().apply { pending = request }
        val notices = mutableListOf<String>()
        futaberSaveRequestedBoard(controller, request, store, notices::add)
        assertNull(controller.pending)
        assertEquals(listOf(FUTABER_BOARD_NOT_ADDED_NOTICE), notices)
        assertEquals(listOf(existing), store.boards.first())
    }

    /** Only the failed request is dropped: one asked for since stays waiting. */
    @Test fun aNewerRequestIsLeftWaitingWhenAnOlderOneIsNotSaved() = runBlocking {
        val (store, _) = store(failWrites = true)
        val newer = request.copy(threadId = "2")
        val controller = FutaberBoardAddController().apply { pending = newer }
        futaberSaveRequestedBoard(controller, request, store) {}
        assertSame(newer, controller.pending)
    }

    @Test fun aSavedBoardStaysWaitingToOpen() = runBlocking {
        val (store, _) = store(failWrites = false)
        val controller = FutaberBoardAddController().apply { pending = request }
        val notices = mutableListOf<String>()
        futaberSaveRequestedBoard(controller, request, store, notices::add)
        assertSame(request, controller.pending)
        assertTrue(notices.isEmpty())
        assertTrue(store.boards.first().any { it.url == request.boardUrl })
    }

    /** A board already in the list changes nothing and is still a success. */
    @Test fun aBoardAlreadyThereIsStillASuccess() = runBlocking {
        val (store, storage) = store(failWrites = false)
        val there = FutaberBoardAddRequest(name = "二次元裏", canonicalBoardUrl = "https://may.2chan.net/b/", threadId = null)
        val controller = FutaberBoardAddController().apply { pending = there }
        storage.failBoardsUpdate = true // nothing is written for a list that does not change
        futaberSaveRequestedBoard(controller, there, store) { never("no notice: $it") }
        assertSame(there, controller.pending)
    }

    @Test fun aBulkAddThatIsNotSavedReturnsNoCount() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            check(request.url == TOSHIAKI_LEGACY_DEFAULT_BOARD_MENU_URL)
            respond(
                body = """<a href="https://may.2chan.net/hobby/futaba.htm">趣味</a>""",
                status = 200,
                headers = mapOf("Content-Type" to "text/html; charset=UTF-8")
            )
        }
        try {
            val (store, storage) = store(failWrites = true)
            val services = FutaberMediaServices(unusedStore(), client.http, null, null)
            val action = checkNotNull(futaberBulkAddBoardsAction(listOf(existing), services, store))
            assertTrue(action().isFailure)
            assertEquals(listOf(existing), store.boards.first())
            storage.failBoardsUpdate = false
            assertTrue(action().getOrThrow() > 0)
        } finally {
            client.close()
        }
    }

    private fun unusedStore(): com.valoser.futacha.shared.classic.ClassicStore =
        java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(com.valoser.futacha.shared.classic.ClassicStore::class.java)
        ) { _, method, _ -> error("not used here: ${method.name}") } as com.valoser.futacha.shared.classic.ClassicStore
}
