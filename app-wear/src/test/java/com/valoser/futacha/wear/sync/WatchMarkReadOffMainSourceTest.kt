package com.valoser.futacha.wear.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Audit 18: marking a thread read on the watch encoded the whole snapshot on the main thread (viewModelScope).
class WatchMarkReadOffMainSourceTest {
    private val source = listOf(
        "src/main/java/com/valoser/futacha/wear/sync/WatchSnapshotStore.kt",
        "app-wear/src/main/java/com/valoser/futacha/wear/sync/WatchSnapshotStore.kt"
    ).map(::File).first { it.isFile }.readText()

    @Test fun theSnapshotIsEncodedOffTheMainThread() {
        val body = source.substring(source.indexOf("suspend fun markThreadRead("))
            .substringBefore("\n    private suspend fun loadBaselines(")
        val beforeDefault = body.substringBefore("withContext(Dispatchers.Default)")
        assertTrue(body.contains("withContext(Dispatchers.Default)"))
        assertFalse("encoded before leaving the main thread", beforeDefault.contains("encodeToString("))
        assertFalse("marked before leaving the main thread", beforeDefault.contains("markWatchThreadRead("))
    }
}
