package com.valoser.futacha.shared.state.room.compat

import com.valoser.futacha.shared.state.room.rowset.OwnPostSource
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The copies kept under `pre-room/` before a source is emptied (the AppState board list, futacha's own-post marks): the
 * value comes back whole after a restore whatever was already under the copy's name, and what cannot be told is left
 * alone. On API 26 the copy used to be written by AtomicFile straight under its name, so a kill left a cut copy that
 * the next start took for done before it emptied the value.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class PreRoomCopyTest {
    /** One source over a value held in memory, as each source's own DataStore value. */
    private abstract inner class Subject(val base: File) {
        var value: String? = null
        val data = File(base, "data").apply { mkdirs() }
        val preRoom = File(base, "pre-room")
        val marker = File(base, "nobackup/marker")
        abstract val name: String
        abstract val relativeCopy: String
        abstract val original: String
        /** The value once moved aside. */
        abstract val moved: String
        /** Another value a copy could hold, in the copy's own form. */
        abstract val otherCopy: String
        abstract suspend fun moveAside()
        abstract suspend fun read(): String?
        abstract fun inPlace(): Boolean
        val root get() = File(preRoom, "n1/$name")
        val copy get() = File(root, relativeCopy)
    }

    private inner class Boards(base: File) : Subject(base) {
        override val name = AppBoardsSource.SOURCE
        override val relativeCopy = AppBoardsSource.RELATIVE_COPY
        override val original = """[{"id":"may","name":"虹裏","category":"","url":"https://may.2chan.net/b/","description":""}]"""
        override val moved = AppBoardsSource.MOVED
        override val otherCopy = AppBoardsSource.encode(AppBoardsSource.Copy(true, """[{"id":"img"}]"""))
        private val source get() = AppBoardsSource({ value }, { value = it }, { value = null }, data, preRoom, marker)
        override suspend fun moveAside() = source.moveAside("n1")
        override suspend fun read() = source.read()
        override fun inPlace() = source.inPlace()
    }

    private inner class OwnPosts(base: File) : Subject(base) {
        override val name = "own_post"
        override val relativeCopy = OwnPostSource.RELATIVE_COPY
        override val original = """{"https://may.2chan.net/b/res/1.htm":["12345"]}"""
        override val moved = OwnPostSource.EMPTY
        override val otherCopy = """{"https://img.2chan.net/b/res/9.htm":["9"]}"""
        private val source get() = OwnPostSource({ value }, { value = it }, data, preRoom, marker)
        override suspend fun moveAside() = source.moveAside("n1")
        override suspend fun read() = source.read()
        override fun inPlace() = source.inPlace()
    }

    private fun subjects(block: suspend (Subject) -> Unit) = runBlocking {
        listOf<(File) -> Subject>(::Boards, ::OwnPosts).forEach { make ->
            val base = Files.createTempDirectory("pre-room-copy").toFile()
            try { block(make(base)) } finally { base.deleteRecursively() }
        }
    }

    /** "控えから戻す" puts each file under `<number>/<source>/` back by its relative path (CompatDatabaseRestore). */
    private fun Subject.restore() {
        File(preRoom, "n1").listFiles().orEmpty().filter { it.isDirectory }.forEach { sourceDirectory ->
            sourceDirectory.walkBottomUp().filter { it.isFile }.forEach { kept ->
                val target = File(data, kept.relativeTo(sourceDirectory).path)
                target.parentFile?.mkdirs()
                check(kept.renameTo(target))
            }
        }
    }

    private val whatACopyNameMayHold = mapOf(
        "empty" to { _: Subject -> "" },
        "cut" to { s: Subject -> s.otherCopy.take(s.otherCopy.length / 2) },
        "another value" to { s: Subject -> s.otherCopy },
        "not ours" to { _: Subject -> "hello" },
    )

    @Test fun theValueComesBackAfterARestoreWhateverWasUnderTheCopysName() = subjects { s ->
        whatACopyNameMayHold.forEach { (what, content) ->
            s.preRoom.deleteRecursively(); s.data.deleteRecursively(); s.data.mkdirs(); s.marker.delete()
            s.value = s.original
            s.copy.parentFile!!.mkdirs()
            s.copy.writeText(content(s))
            s.moveAside()
            assertEquals(s.moved, s.value, "${s.name}, $what: moved")
            val left = s.preRoom.walkTopDown().filter { it.isFile }.map { it.readText() }.toList()
            if (content(s).isNotEmpty()) assertTrue(content(s) in left, "${s.name}, $what: what was there is kept, not deleted: $left")
            s.restore()
            assertEquals(s.original, s.read(), "${s.name}, $what: the value after a restore")
        }
    }

    /** Emptied already, and the copy under its name damaged: nothing proves what the value was, so nothing is touched. */
    @Test fun anEmptiedValueWithADamagedCopyIsLeftAloneAndKeepsPreRoom() = subjects { s ->
        s.value = s.moved
        s.copy.parentFile!!.mkdirs()
        s.copy.writeText("{\"cut")
        val failed = runCatching { s.moveAside() }.exceptionOrNull()
        assertTrue(failed != null, "${s.name}: undecidable is told")
        assertFalse(s.marker.exists(), "${s.name}: not marked done")
        assertTrue(s.inPlace(), "${s.name}: the source stays in place, so PreRoomCleanup keeps pre-room/")
        assertEquals("{\"cut", s.copy.readText(), "${s.name}: the copy as it was")
        assertEquals(s.moved, s.value)
    }

    /** An emptied value and no copy at all: the value is the person's own (an empty list), and its copy is written. */
    @Test fun anEmptiedValueWithNoCopyIsThePersonsOwn() = subjects { s ->
        s.value = s.moved
        s.moveAside()
        assertTrue(s.marker.exists())
        s.restore()
        s.value = s.moved
        assertEquals(s.moved, s.read() ?: s.moved, "${s.name}: still empty after a restore")
    }

    /** Restored copies of two values (276 named a second one `<copy>-<millis>`): neither is chosen, nothing is taken. */
    @Test fun restoredCopiesOfTwoValuesAreNotChosenBetween() = subjects { s ->
        s.value = s.moved
        val restored = File(s.data, s.relativeCopy).apply { parentFile!!.mkdirs() }
        val first = when (s) { is Boards -> AppBoardsSource.encode(AppBoardsSource.Copy(true, s.original)); else -> s.original }
        restored.writeText(first)
        File(restored.path + "-1700000000000").writeText(s.otherCopy)
        assertTrue(runCatching { s.read() }.isFailure, "${s.name}: undecidable is told")
        assertEquals(s.moved, s.value, "${s.name}: nothing taken")
    }

    /** A cut copy beside a whole `<copy>-<millis>` of the same source: the whole one is the copy (276 left this). */
    @Test fun aWholeCopyUnderAnotherNameIsTakenWhenTheNamedOneIsCut() = subjects { s ->
        s.value = s.moved
        val restored = File(s.data, s.relativeCopy).apply { parentFile!!.mkdirs() }
        val whole = when (s) { is Boards -> AppBoardsSource.encode(AppBoardsSource.Copy(true, s.original)); else -> s.original }
        restored.writeText(whole.take(5))
        File(restored.path + "-1700000000000").writeText(whole)
        assertEquals(s.original, s.read(), s.name)
    }

    /** A failure at every step of the copy's write leaves the value as it was and nothing marked; the next try keeps it. */
    @Test fun aFailedCopyNeverEmptiesTheValue() = subjects { s ->
        val steps = com.valoser.futacha.shared.util.StoredWriteStage.entries
        val injected = mutableSetOf<com.valoser.futacha.shared.util.StoredWriteStage>()
        steps.forEach { failing ->
            s.preRoom.deleteRecursively(); s.data.deleteRecursively(); s.data.mkdirs(); s.marker.delete()
            s.value = s.original
            com.valoser.futacha.shared.util.storedFileFaultForTest = { stage, _ ->
                if (stage == failing) { injected += stage; throw java.io.IOException("fault at $stage") }
            }
            val failed = try { runCatching { s.moveAside() }.isFailure } finally { com.valoser.futacha.shared.util.storedFileFaultForTest = null }
            assertTrue(failed, "${s.name}: a fault at $failing is told")
            assertEquals(s.original, s.value, "${s.name}: $failing left the value")
            s.moveAside()
            s.restore()
            s.value = s.moved
            assertEquals(s.original, s.read(), "${s.name}: after a fault at $failing and a second try")
        }
        assertEquals(steps.toSet(), injected, "a fault was made at every step")
    }
}
