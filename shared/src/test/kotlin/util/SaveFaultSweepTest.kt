package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateHistoryFileStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Every save path, failed at each of its steps in turn (and with lookups that answer "no"), loses nothing that was
 * there and leaves no cut file (see [FaultyFileSystem], [sweepFileFaults]).
 */
class SaveFaultSweepTest {
    private val folder = SaveLocation.Path("/data/saves")
    private val old = ByteArray(300) { 1 }
    private val new = ByteArray(500) { 2 }

    @Test
    fun aNewFileNeverCostsAnother() = runBlocking {
        for (location in listOf(folder, SaveLocation.TreeUri("content://tree/x"))) {
            sweepFileFaults(
                setup = { fs ->
                    fs.writeBytes(location, "d/name.bin", old).getOrThrow()
                    fs.writeBytes(location, "d/name-2.bin", old).getOrThrow()
                },
                action = { fs ->
                    fs.writeNewFile(location, "d", "name", "bin", listOf("name.bin", "name-2.bin", "name-3.bin")) { it.write(new) }
                },
                check = { fs, before, good, failed ->
                    assertNothingLost(fs.snapshot(), before, good, failed) { it.contains("/d/name-w") }
                },
            )
        }
    }

    @Test
    fun aReplacedFileIsOldOrWholeNew() = runBlocking {
        for (location in listOf(folder, SaveLocation.TreeUri("content://tree/x"))) {
            sweepFileFaults(
                setup = { fs -> fs.writeBytes(location, "d/kept.zip", old).getOrThrow() },
                action = { fs -> fs.writeByteStreamReplacing(location, "d/kept.zip") { it.write(new) }.getOrThrow() },
                check = { fs, _, _, failed ->
                    // The old file, or the whole new one (where a location cannot swap in one step, the old file goes
                    // only once the new one is whole, which may then keep a dated name of its own). Nothing cut.
                    val after = fs.snapshot().filterKeys { it.contains("/d/") }
                    val cut = after.filterValues { it != old.toList() && it != new.toList() }
                        .filterKeys { !it.contains(".partial-") && !it.contains("-w") }
                    assertTrue(cut.isEmpty(), "with $failed cut: ${cut.keys}")
                    assertTrue(after.values.any { it == old.toList() || it == new.toList() }, "with $failed nothing holds the file: ${after.keys}")
                },
            )
        }
    }

    /**
     * Read back by its usual name after a replace failed or killed at any step (and the next start), the file is the old
     * one or the whole new one, and no cut file is under a name: in a chosen folder a cut between removing the old file
     * and renaming the new one left the new file only under its dated name, and a killed copy into the name (a provider
     * that cannot rename) left a cut file there that was read as the saved one.
     */
    @Test
    fun aReplacedFileReadsAsOldOrWholeNewAfterAnyCut() = runBlocking {
        for (location in listOf(folder, SaveLocation.TreeUri("content://tree/x"))) {
            // A storage that renames, and one whose provider cannot (the new file is copied into the name).
            for (renames in listOf(true, false)) {
                fun on(fs: FaultyFileSystem): FileSystem = if (renames) fs else object : FileSystem by fs {
                    override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String) =
                        Result.success<RenameOutcome>(RenameOutcome.Unsupported)
                }
                sweepFileFaults(
                    setup = { fs -> fs.writeBytes(location, "d/kept.json", old).getOrThrow() },
                    action = { fs -> on(fs).writeByteStreamReplacing(location, "d/kept.json") { it.write(new) }.getOrThrow() },
                    check = { fs, _, _, failed ->
                        on(fs).finishInterruptedWrites()
                        val read = on(fs).readBytesWithin(location, "d/kept.json", 1_000_000).getOrNull()?.toList()
                        // The one step this allows, and why: killed after the copy made its empty file and before the
                        // record said who that file is. An empty file under the name cannot be told from one another
                        // app made, so it is left (never removed on its bytes), and the whole new file is kept beside it
                        // under a dated name: nothing is lost, the name holds an empty file.
                        val unsaidCopy = !renames && read == emptyList<Byte>() && failed?.contains("write-journal") == true &&
                            fs.snapshot().any { (path, bytes) -> bytes == new.toList() && "/d/kept-" in path }
                        assertTrue(read == old.toList() || read == new.toList() || unsaidCopy,
                            "$location (renames $renames) with $failed: read ${read?.size} bytes; ${fs.snapshot().mapValues { it.value.size }}")
                        val cut = fs.snapshot().filterValues { it != old.toList() && it != new.toList() }.keys
                            .filterNot { it.contains(".partial-") }
                            .filterNot { unsaidCopy && it.endsWith("/d/kept.json") }
                        assertTrue(cut.isEmpty(), "$location (renames $renames) with $failed a cut file: $cut")
                    },
                )
            }
        }
    }

    /**
     * The sweep itself: a save that changed a file and then said it failed is caught (a step after a commit turned
     * into the save's failure, as the MHT save's picture folders did).
     */
    @Test
    fun aSaveThatChangedAFileAndSaidItFailedIsCaught() = runBlocking {
        val caught = kotlin.test.assertFailsWith<AssertionError> {
            sweepFileFaults(
                setup = { fs -> fs.writeBytes("private/kept.bin", old).getOrThrow() },
                // The file is written (the commit), then a step after it fails the save when it fails.
                action = { fs ->
                    fs.writeBytes("private/kept.bin", new).getOrThrow()
                    val _ = fs.readBytes("private/kept.bin").getOrThrow()
                },
                check = { _, _, _, _ -> },
            )
        }
        assertTrue("changed /data/private/kept.bin" in caught.message.orEmpty(), caught.message)
    }

    @Test
    fun theHistoryIsTheOldOrTheNewAfterAnyFailure() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        fun entry(id: String, visited: Long) = ThreadHistoryEntry(id, "b", "title-$id", "", "board",
            "https://may.2chan.net/b/", lastVisitedEpochMillis = visited, replyCount = 1)
        val first = listOf(entry("1", 100), entry("2", 200))
        val second = listOf(entry("3", 300), entry("1", 150))
        sweepFileFaults(
            setup = { fs -> AppStateHistoryFileStore(fs, json, "seed").persistHistorySnapshot(first) },
            action = { fs -> AppStateHistoryFileStore(fs, json, "save").persistHistorySnapshot(second) },
            check = { fs, _, _, failed ->
                val read = runCatching { AppStateHistoryFileStore(fs, json, "read").readHistorySnapshot { "[]" } }
                val ids = read.getOrNull()?.map { it.threadId }?.toSet()
                assertTrue(ids == setOf("1", "2") || ids == setOf("3", "1"),
                    "with $failed the history read back as $ids (${read.exceptionOrNull()?.message}); ${fs.log.takeLast(3)}")
            },
            // The entries are read only through the manifest, written last: a failed save's entries are not read as a
            // history (the check above reads it back). An entry both lists keep is written over in place.
            readOnlyOnceNamed = { "/history_store/entries/" in it },
        )
    }

    /**
     * The shared font (all modes): changed from TTF to OTF with the setting saved, failed or killed anywhere. Afterwards
     * the old font with the old name, or the new font with the new name, as every mode loads it; never a cut file or no
     * font under a name.
     */
    @Test
    fun theSharedFontIsTheOldOrTheNewAfterAnyFailure() = sharedFontSweep("new.otf")

    /** The same, from old.ttf to new.ttf: the same extension, once the same file (font.ttf) replaced before the name. */
    @Test
    fun theSharedFontOfTheSameExtensionIsTheOldOrTheNewAfterAnyFailure() = sharedFontSweep("new.ttf")

    private fun sharedFontSweep(newName: String) = runBlocking {
        // Whole fonts: anything else is refused before the first step.
        val old = com.valoser.futacha.shared.ui.toshiaki.testFont(1)
        val new = com.valoser.futacha.shared.ui.toshiaki.testFont(2)
        var saved: String? = null
        val store = java.lang.reflect.Proxy.newProxyInstance(
            com.valoser.futacha.shared.classic.ClassicStore::class.java.classLoader,
            arrayOf(com.valoser.futacha.shared.classic.ClassicStore::class.java)
        ) { _, method, args ->
            when (method.name) {
                "savePreference" -> { saved = args[1] as String; Unit }
                "loadPreference" -> saved
                else -> error(method.name)
            }
        } as com.valoser.futacha.shared.classic.ClassicStore
        sweepFileFaults(
            setup = { fs -> saved = "old.ttf"; fs.writeBytes("private/compat_font/font.ttf", old).getOrThrow() },
            action = { fs ->
                com.valoser.futacha.shared.ui.futaber.futaberSaveCustomFont(store, fs, ImageData(new, newName), com.valoser.futacha.shared.ui.toshiaki.newSharedFontChange()).getOrThrow()
            },
            check = { fs, _, _, failed ->
                // What every mode shows: the font file the saved name points to. A file of the other kind may be left
                // behind (a killed process, a failed removal); it is never loaded, and the next change removes it.
                val files = fs.snapshot().filterKeys { it.startsWith("/data/private/compat_font/") }
                val loaded = com.valoser.futacha.shared.ui.toshiaki.sharedCustomFontFile(fs, saved.orEmpty())
                    ?.let { files[fs.resolveAbsolutePath(it)] }
                val oldState = saved == "old.ttf" && loaded == old.toList()
                val newState = saved == newName && loaded == new.toList()
                assertTrue(oldState || newState, "with $failed: name $saved, files ${files.mapValues { it.value.size }}; ${fs.log}")
                assertTrue(files.values.all { it == old.toList() || it == new.toList() }, "with $failed a cut font: ${files.keys}")
            },
        )
    }

    /**
     * futaber's MHT files: this thread saved again over its own earlier file, and a file taken in under a name that is
     * taken, failed anywhere. Nothing that was there is lost or cut; a temporary file left by a failed removal is
     * only ever a whole one or a marked partial one.
     */
    @Test
    fun mhtSavesAndImportsLoseNothing() = runBlocking {
        val fake = com.valoser.futacha.shared.network.http.testing.FakeHttp(
            com.valoser.futacha.shared.network.http.testing.HttpStack.OkHttp
        ) { respond("", 404) }
        try {
            val board = com.valoser.futacha.shared.model.BoardSummary("may27", "test", "", "https://may.2chan.net/27/", "")
            suspend fun FaultyFileSystem.saveThread(id: String, now: Long) {
                val ref = com.valoser.futacha.shared.ui.futaber.FutaberThreadRef("may27", id, "Thread $id", "", 1)
                val post = com.valoser.futacha.shared.model.Post(id, 0, null, null, "test", null, "hello", null, null)
                com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(this, fake.http)
                    .save(board, ref, com.valoser.futacha.shared.model.ThreadPage(id, null, null, null, listOf(post)), false, now)
                    .getOrThrow()
            }
            var outside = ByteArray(0)
            sweepFileFaults(
                setup = { fs ->
                    fs.saveThread("324989", 100L)
                    fs.saveThread("123456", 150L)
                    outside = fs.snapshot().entries.first { it.key.endsWith("123456.mht") }.value.toByteArray()
                    com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(fs, fake.http).import(outside, "outside.mht", 200L).getOrThrow()
                    // Opened once: the viewer's picture folder is there, which the save removes after its commit.
                    val library = com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(fs, fake.http)
                    library.open(library.list().first { it.fileName.endsWith("324989.mht") }).getOrThrow()
                },
                // The save alone: a save that said it failed changed nothing (the sweep's own check), also when a step
                // after its file was in place (a cache folder, the last progress) failed.
                action = { fs -> fs.saveThread("324989", 300L) },
                check = { fs, before, good, failed ->
                    val after = fs.snapshot()
                    assertNothingLost(after, before, good, failed) { path -> path.contains(".partial-") }
                },
            )
            sweepFileFaults(
                setup = { fs ->
                    fs.saveThread("324989", 100L)
                    fs.saveThread("123456", 150L)
                    outside = fs.snapshot().entries.first { it.key.endsWith("123456.mht") }.value.toByteArray()
                    com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(fs, fake.http).import(outside, "outside.mht", 200L).getOrThrow()
                    fs.saveThread("324989", 300L)
                },
                action = { fs ->
                    com.valoser.futacha.shared.ui.futaber.mht.FutaberMhtLibrary(fs, fake.http).import(outside, "outside.mht", 400L).getOrThrow()
                },
                check = { fs, before, good, failed ->
                    val after = fs.snapshot()
                    assertNothingLost(after, before, good, failed) { path ->
                        path.contains(".partial-") || (path.contains("-w") && after[path]?.isNotEmpty() == true &&
                            good.values.any { it == after[path] })
                    }
                },
            )
        } finally {
            fake.close()
        }
    }

    /** toshiaki's settings backup written again, failed anywhere: the earlier backup or the whole new one, never cut. */
    @Test
    fun theSettingsBackupIsTheOldOrTheNew() = runBlocking {
        for (location in listOf(folder, SaveLocation.TreeUri("content://tree/x"))) {
            sweepFileFaults(
                setup = { fs -> fs.writeString(location, "futaba_settings.txt", "old backup").getOrThrow() },
                action = { fs ->
                    com.valoser.futacha.shared.ui.toshiaki.toshiakiWriteBackupFile(fs, location, "futaba_settings.txt", "new backup")
                },
                check = { fs, _, _, failed ->
                    val texts = fs.snapshot().filterKeys { !it.contains(".partial-") }.values.map { it.toByteArray().decodeToString() }
                    assertTrue(texts.all { it == "old backup" || it == "new backup" }, "with $failed: $texts")
                    assertTrue(texts.isNotEmpty(), "with $failed no backup is left")
                },
            )
        }
    }

    /**
     * A new file written in place (the media of a saved thread): any step failing, the record's removal too. A save that
     * reported success keeps its file after the next start; before, a record whose removal failed still said the file
     * was being written, and the next start removed the finished file.
     */
    @Test
    fun aFileWrittenInPlaceThatWasSavedStays() = runBlocking {
        for (location in listOf(folder, SaveLocation.TreeUri("content://tree/x"))) {
            sweepFileFaults(
                setup = { _ -> },
                action = { fs -> fs.writeNewInPlace(location, "d/media.jpg") { it.write(new) }.getOrThrow() },
                // A failed write is its caller's to clean up (the thread save removes its media); what is checked here
                // is the sweep's own: a save that reported success keeps its file.
                check = { _, _, _, _ -> },
            )
        }
    }
}
