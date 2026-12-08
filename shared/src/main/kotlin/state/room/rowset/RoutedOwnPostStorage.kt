package com.valoser.futacha.shared.state.room.rowset

import com.valoser.futacha.shared.state.PlatformStateStorage
import com.valoser.futacha.shared.util.Logger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 12-S4 (design part 2, 1-3's table and 5-1): the app's settings storage with futacha's own-post marks kept by
 * whichever store the source's state says, chosen the first time they are needed - after the user's database opened:
 *
 * - not imported (the database at 14, an import that failed or gave up): DataStore, as before ([delegate]);
 * - imported (room_import has the mark): own_post ([RoomOwnPostStore]). DataStore's value is never read again then.
 *
 * Everything else is [delegate]'s. [choose] throwing (the database stopped or failed to open) chooses nothing: a write
 * fails, and the flow waits and asks again (it shows nothing meanwhile rather than a value that may be stale).
 */
internal class RoutedOwnPostStorage(
    private val delegate: PlatformStateStorage,
    private val choose: suspend () -> RoomOwnPostStore?,
) : PlatformStateStorage by delegate {
    private val choosing = Mutex()
    @Volatile private var decided = false
    @Volatile private var room: RoomOwnPostStore? = null

    private suspend fun decide(): RoomOwnPostStore? {
        if (decided) return room
        return choosing.withLock {
            if (!decided) {
                room = choose()
                decided = true
            }
            room
        }
    }

    override val selfPostIdentifiersJson: Flow<String?> = flow {
        var chosen: RoomOwnPostStore?
        while (true) {
            try {
                chosen = decide()
                break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w(TAG, "The own-post marks wait for the database: ${failure.message}")
                delay(RETRY_MILLIS)
            }
        }
        val store = chosen
        if (store == null) emitAll(delegate.selfPostIdentifiersJson) else emitAll(store.json)
    }

    override suspend fun updateSelfPostIdentifiersJson(value: String) {
        val store = decide()
        if (store == null) delegate.updateSelfPostIdentifiersJson(value) else store.write(value)
    }

    private companion object {
        const val TAG = "RoutedOwnPostStorage"
        const val RETRY_MILLIS = 1_000L
    }
}
