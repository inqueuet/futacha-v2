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
        )
    }

    /**
     * The shared font (all modes): changed from TTF to OTF with the setting saved, failed anywhere. Afterwards the old
     * font with the old name, or the new font with the new name; never a cut file, two fonts, or no font under a name.
     */
    @Test
    fun theSharedFontIsTheOldOrTheNewAfterAnyFailure() = runBlocking {
        val ttf = "/data/private/compat_font/font.ttf"
        val otf = "/data/private/compat_font/font.otf"
        var saved: String? = null
        val store = java.lang.reflect.Proxy.newProxyInstance(
            com.valoser.futacha.shared.classic.ClassicStore::class.java.classLoader,
            arrayOf(com.valoser.futacha.shared.classic.ClassicStore::class.java)
        ) { _, method, args ->
            if (method.name == "savePreference") { saved = args[1] as String; Unit } else error(method.name)
        } as com.valoser.futacha.shared.classic.ClassicStore
        sweepFileFaults(
            setup = { fs -> saved = "old.ttf"; fs.writeBytes("private/compat_font/font.ttf", old).getOrThrow() },
            action = { fs ->
                com.valoser.futacha.shared.ui.futaber.futaberSaveCustomFont(store, fs, ImageData(new, "new.otf")).getOrThrow()
            },
            check = { fs, _, _, failed ->
                val files = fs.snapshot().filterKeys { it.startsWith("/data/private/compat_font/") }
                val oldState = files == mapOf(ttf to old.toList()) && saved == "old.ttf"
                val newState = files == mapOf(otf to new.toList()) && saved == "new.otf"
                assertTrue(oldState || newState, "with $failed: name $saved, files ${files.mapValues { it.value.size }}; ${fs.log}")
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
                val post = com.valoser.futacha.shared.model.Post(id, 0, null, null, "test", null, "hello $now", null, null)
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
                },
                action = { fs ->
                    fs.saveThread("324989", 300L)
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
}
