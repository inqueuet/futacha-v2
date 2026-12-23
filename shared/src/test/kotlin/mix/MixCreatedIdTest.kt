package com.valoser.futacha.shared.mix

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.ui.board.mix.MixOpenResult
import com.valoser.futacha.shared.ui.board.mix.firstMixIdOrCreate
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A new MIX is opened by the id its create wrote, never by its place in a list read again: another create while the
 * first waited for its confirmation, a move just after it, or a read that fails after the write each opened another
 * MIX or nothing.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class MixCreatedIdTest {
    private val may = "https://may.2chan.net/b/"
    private val img = "https://img.2chan.net/b/"

    private fun withStore(block: suspend (AndroidCompatibilityStore) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("mix-created-id").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try { store.initialize(); block(store) } finally { store.close(); root.deleteRecursively() }
    }

    private suspend fun idNamed(store: ClassicStore, name: String) =
        (MixStore(store).load() as MixLoadResult.Ok).mixes.single { it.name == name }.id

    @Test fun theCreateAnswersTheIdOfWhatItWrote() = withStore { store ->
        val first = assertIs<MixCreateResult.Created>(MixStore(store).create("A", listOf(may), MixOrderKind.NEW, 1))
        val second = assertIs<MixCreateResult.Created>(MixStore(store).create("B", listOf(may), MixOrderKind.NEW, 1))
        assertEquals(idNamed(store, "A"), first.id)
        assertEquals(idNamed(store, "B"), second.id)
    }

    @Test fun anotherCreateWhileTheFirstWaitsForItsConfirmationDoesNotChangeWhatOpens() = withStore { store ->
        val opened = firstMixIdOrCreate(store, listOf(may, img), 5) {
            // Another screen makes a MIX while this one asks.
            assertIs<MixCreateResult.Created>(MixStore(store).create("other", listOf(img), MixOrderKind.NEW, 4))
            true
        }
        assertEquals(idNamed(store, "まとめ"), assertIs<MixOpenResult.Opened>(opened).id)
    }

    /** Both taps read the list before either had written: each made a MIX of its own. */
    @Test fun aDoubleTapMakesOneMixAndBothOpenIt() = withStore { store ->
        var later: MixOpenResult? = null
        val first = firstMixIdOrCreate(store, listOf(may, img), 5) {
            later = firstMixIdOrCreate(store, listOf(may, img), 6) { true }
            true
        }
        assertEquals(assertIs<MixOpenResult.Opened>(later).id, assertIs<MixOpenResult.Opened>(first).id)
        assertEquals(1, (MixStore(store).load() as MixLoadResult.Ok).mixes.size)
    }

    @Test fun aMoveRightAfterTheCreateDoesNotChangeWhatOpens() = withStore { store ->
        assertIs<MixCreateResult.Created>(MixStore(store).create("before", listOf(img), MixOrderKind.NEW, 1))
        val created = assertIs<MixCreateResult.Created>(MixStore(store).create("new", listOf(may), MixOrderKind.NEW, 2))
        assertEquals(MixWriteResult.Ok, MixStore(store).move(idNamed(store, "before"), 1))
        assertEquals(idNamed(store, "new"), created.id)
    }

    @Test fun aReadFailingAfterTheWriteStillOpensTheNewMix() = withStore { store ->
        var writes = 0
        val readFailsAfterTheWrite = object : ClassicStore by store {
            override suspend fun loadPreference(key: String): String? =
                if (key == MIX_DEFINITIONS_KEY && writes > 0) throw IOException("cannot read") else store.loadPreference(key)
            override suspend fun savePreference(key: String, value: String) { store.savePreference(key, value); writes++ }
        }
        val opened = firstMixIdOrCreate(readFailsAfterTheWrite, listOf(may, img), 5) { true }
        assertEquals(idNamed(store, "まとめ"), assertIs<MixOpenResult.Opened>(opened).id)
    }
}
