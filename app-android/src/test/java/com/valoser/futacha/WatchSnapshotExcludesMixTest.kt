package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The watch snapshot is built from boards, history, watch words and the watch's list (the watch-word matches, the
 * patrol's results, the lock and the delete answers) only; まとめカタログ definitions are never an input.
 */
class WatchSnapshotExcludesMixTest {
    @Test
    fun snapshotInputsCarryOnlyBoardsHistoryWatchWordsAndTheList() {
        val inputs = Class.forName("com.valoser.futacha.WatchSyncManager\$WatchSnapshotInputs")
        assertEquals(setOf("boards", "history", "watchWords", "watchList"), inputs.declaredFields.map { it.name }.toSet())
        assertEquals(
            setOf("watchWordMatches", "patrol", "titlesHidden", "removeAnswers"),
            // Instance fields only: the Compose compiler adds a static `$stable` to a public class.
            WatchListInputs::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet(),
        )
    }

    @Test
    fun theWatchSyncSourceNeverTouchesMixDefinitions() {
        for (name in listOf("WatchSyncManager.kt", "WatchListSources.kt")) {
            val src = java.io.File("src/main/java/com/valoser/futacha/$name").readText()
            assertEquals(name, false, src.contains("compat.mix", ignoreCase = true) || src.contains("MixStore") || src.contains("MIX_DEFINITIONS"))
        }
    }
}
