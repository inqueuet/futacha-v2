package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.writeJournalEntries
import com.valoser.futacha.shared.util.writeNewInPlace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A save cancelled half way leaves no partial file and no record: the write removes the very file it made (it used to
 * be removed by name afterwards, which could take a file another app had made under the name by then).
 */
class ThreadSaveCleanupCancellationTest {
    @Test fun aWriteInPlaceCancelledHalfWayLeavesNothing() = runBlocking {
        for (location in listOf(SaveLocation.Path("/data/saves"), SaveLocation.TreeUri("content://tree/x"))) {
            val fs = FaultyFileSystem()
            val halfWritten = CompletableDeferred<Unit>()
            val save = launch(start = CoroutineStart.UNDISPATCHED) {
                val _ = fs.writeNewInPlace(location, "media/partial.jpg") { sink ->
                    sink.write(ByteArray(10) { 1 })
                    halfWritten.complete(Unit)
                    awaitCancellation()
                }
            }
            halfWritten.await()
            save.cancelAndJoin()
            assertTrue(fs.snapshot().keys.none { it.endsWith("media/partial.jpg") }, "$location: ${fs.snapshot().keys}")
            assertEquals(emptyList(), fs.writeJournalEntries().map { it.entry.own }, "$location")
        }
    }
}
