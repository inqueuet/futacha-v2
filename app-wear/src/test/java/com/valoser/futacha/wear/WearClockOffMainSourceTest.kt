package com.valoser.futacha.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Audit 19: the view model's field initializer read the clock preferences on the main thread before the first frame.
class WearClockOffMainSourceTest {
    private val source = listOf(
        "src/main/java/com/valoser/futacha/wear/WearViewModel.kt",
        "app-wear/src/main/java/com/valoser/futacha/wear/WearViewModel.kt"
    ).map(::File).first { it.isFile }.readText()

    @Test fun theClockOffsetIsReadOnlyOffTheMainThread() {
        assertTrue(source.contains("private val _nowMillis = MutableStateFlow(System.currentTimeMillis())"))
        // The one read left is the helper that runs it on Dispatchers.IO.
        assertEquals(1, Regex("""WatchClockOffsetStore\.phoneNowMillis\(""").findAll(source).count())
        assertTrue(source.contains("withContext(Dispatchers.IO) { WatchClockOffsetStore.phoneNowMillis(appContext) }"))
    }
}
