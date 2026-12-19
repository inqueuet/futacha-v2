package com.valoser.futacha.shared.ui.aimoge

import com.valoser.futacha.shared.util.currentThreadName
import com.valoser.futacha.shared.repo.aimoge.AimogeBoardRepository
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/** Audit 2026-11-11 L4: the board picker's HTTP client is built off the calling (UI) thread. */
class AimogeAddBoardsClientThreadTest {
    @Test
    fun theClientIsNotBuiltOnTheCallersThread() = runBlocking {
        val ui = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
        try {
            var builtOn: String? = null
            val fake = FakeHttp(HttpStack.OkHttp) { respond("""{"boards":[]}""", 200) }
            val repository = AimogeBoardRepository.owningClient({
                builtOn = currentThreadName()
                fake.http
            }, onClose = fake::close)
            withContext(ui.asCoroutineDispatcher()) { runCatching { loadAimogeBoardsOffMain(repository) } }
            repository.close()
            assertNotNull(builtOn)
            assertNotEquals("fake-main", builtOn)
        } finally {
            ui.shutdown()
        }
    }
}
