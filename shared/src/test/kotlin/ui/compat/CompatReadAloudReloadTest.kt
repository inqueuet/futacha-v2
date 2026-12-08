package com.valoser.futacha.shared.ui.compat

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** audit2 S17B-03: after a read-aloud reload brings new replies, they are read at once, not after the 30 s timer. */
class CompatReadAloudReloadTest {
    @Test
    fun newRepliesAreThoseBeyondTheLastOneSpoken() {
        assertTrue(compatReadAloudReloadBroughtNewPosts(loadedPostCount = 11, cursor = 10))
        assertFalse(compatReadAloudReloadBroughtNewPosts(loadedPostCount = 10, cursor = 10))
        assertFalse(compatReadAloudReloadBroughtNewPosts(loadedPostCount = 0, cursor = 0))
    }

    @Test
    fun theWaitDecisionReadsTheLoadedSnapshotNotTheSpeechCopy() {
        val app = File("src/main/kotlin/ui/compat/CompatibilityApp.kt").readText()
        assertTrue("if (speechSnapshot.posts.size <= readAloudCursor) {" !in app)
        assertTrue("compatReadAloudReloadBroughtNewPosts(snapshot?.posts?.size ?: 0, readAloudCursor)" in app)
    }
}
