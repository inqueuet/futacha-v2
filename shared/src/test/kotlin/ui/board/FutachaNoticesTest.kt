package com.valoser.futacha.shared.ui.board

import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

/** The end of lasting work is told when no screen shows a snackbar of its own any more, and telling it waits for nothing. */
class FutachaNoticesTest {
    @Test
    fun anEndToldAfterItsScreenIsGoneWaitsForTheNextScreen() = runBlocking {
        val waiting = mutableListOf<String>()
        val notices = futachaNotices(FutachaSharedSnackbar(waiting), SnackbarHostState())
        withTimeout(1_000) {
            notices("エクスポートに失敗しました")
            notices("エクスポートに失敗しました")
            notices("板を追加しました")
        }
        assertEquals(listOf("エクスポートに失敗しました", "板を追加しました"), waiting)
    }
}
