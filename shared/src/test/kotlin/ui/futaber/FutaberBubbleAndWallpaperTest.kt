package com.valoser.futacha.shared.ui.futaber

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** Audit 2026-11-08 A4・A7: the bubble's pointer and the wallpaper's bytes. */
class FutaberBubbleAndWallpaperTest {
    @Test fun aWindowNarrowerThanTheMarginsPutsThePointerInTheMiddle() {
        // Before the fix coerceIn threw on the empty range.
        assertEquals(10f, futaberBubblePointerX(anchorX = 3f, width = 20f, marginPx = 8f, pointerHalfPx = 6f))
        assertEquals(0f, futaberBubblePointerX(anchorX = 3f, width = 0f, marginPx = 8f, pointerHalfPx = 6f))
    }

    @Test fun aWideWindowKeepsThePointerUnderTheAnchorAndOffTheEdges() {
        assertEquals(150f, futaberBubblePointerX(150f, 400f, 8f, 6f))
        assertEquals(20f, futaberBubblePointerX(0f, 400f, 8f, 6f))
        assertEquals(380f, futaberBubblePointerX(999f, 400f, 8f, 6f))
    }

    @Test fun theWallpaperBytesAreKeptPerFileAndTheOldestGoes() {
        val cache = FutaberWallpaperBytesCache(2)
        val a = byteArrayOf(1)
        cache.put("a", a)
        cache.put("b", byteArrayOf(2))
        assertSame(a, cache.get("a"), "the same array comes back, so the image loader finds the decoded picture")
        cache.put("c", byteArrayOf(3))
        assertNull(cache.get("a"))
        assertEquals(2, cache.get("b")?.single()?.toInt())
    }

    /** A store whose only working call is savePreference, which [save] decides. */
    private fun store(save: (String, String) -> Unit): com.valoser.futacha.shared.classic.ClassicStore =
        java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(com.valoser.futacha.shared.classic.ClassicStore::class.java)
        ) { _, method, args ->
            check(method.name == "savePreference") { "not used here: ${method.name}" }
            save(args[0] as String, args[1] as String)
            Unit
        } as com.valoser.futacha.shared.classic.ClassicStore

    private fun withFolder(block: suspend (com.valoser.futacha.shared.util.FileSystem, java.io.File) -> Unit) {
        val root = java.nio.file.Files.createTempDirectory("futaber-wallpaper").toFile()
        try {
            kotlinx.coroutines.runBlocking { block(com.valoser.futacha.shared.util.JvmFileSystem(root), java.io.File(root, FUTABER_WALLPAPER_DIRECTORY)) }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun java.io.File.names() = list()?.sorted().orEmpty()

    @Test fun aPictureThatDoesNotDecodeIsRefusedAndTheOldOneStays() = withFolder { files, folder ->
        folder.mkdirs()
        java.io.File(folder, "catalog-1.png").writeBytes(byteArrayOf(1, 2, 3))
        val saved = mutableListOf<String>()
        val result = futaberSaveWallpaper(
            store { k, v -> saved += "$k=$v" }, files, FutaberWallpaperSlot.Catalog, "broken.png", byteArrayOf(9, 9, 9),
            current = { "catalog-1.png" }, commit = com.valoser.futacha.shared.util.ChangeCommit.Always, decodes = { false }
        )
        assertEquals(FUTABER_WALLPAPER_UNREADABLE_MESSAGE, result.exceptionOrNull()?.message)
        assertEquals(listOf("catalog-1.png"), folder.names(), "the old picture stays and nothing new is written")
        assertEquals(emptyList<String>(), saved)
    }

    /** Cancelled as the name is stored: the stored name points at the new file, so the new file stays. */
    @Test fun aCancellationAsTheNameIsStoredKeepsTheFileTheNamePointsAt() = withFolder { files, folder ->
        var stored: String? = null
        lateinit var saving: kotlinx.coroutines.Job
        saving = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            futaberSaveWallpaper(
                store { _, v -> stored = v; saving.cancel() }, files, FutaberWallpaperSlot.Catalog, "new.png", byteArrayOf(4, 5, 6),
                current = { null }, commit = com.valoser.futacha.shared.util.ChangeCommit.Always, decodes = { true }
            )
        }
        saving.join()
        val name = kotlin.test.assertNotNull(stored)
        assertEquals(listOf(name), folder.names(), "the file the stored name points at is still there")
    }

    @Test fun aNameThatCannotBeStoredLeavesNoNewFileAndTheOldOneStays() = withFolder { files, folder ->
        folder.mkdirs()
        java.io.File(folder, "catalog-1.png").writeBytes(byteArrayOf(1, 2, 3))
        futaberWallpaperBytesCache.put("catalog-1.png", byteArrayOf(1, 2, 3))
        val result = futaberSaveWallpaper(
            store { _, _ -> error("database full") }, files, FutaberWallpaperSlot.Catalog, "new.png", byteArrayOf(4, 5, 6),
            current = { "catalog-1.png" }, commit = com.valoser.futacha.shared.util.ChangeCommit.Always, decodes = { true }
        )
        assertEquals("database full", result.exceptionOrNull()?.message)
        // Before: the new file stayed in the folder with nothing pointing at it.
        assertEquals(listOf("catalog-1.png"), folder.names())
        kotlin.test.assertNotNull(futaberWallpaperBytesCache.get("catalog-1.png"), "the old picture is still the one shown")
        futaberWallpaperBytesCache.remove("catalog-1.png")
    }

    @Test fun aReplacedPictureGoesFromTheFolderAndTheCache() = withFolder { files, folder ->
        folder.mkdirs()
        java.io.File(folder, "catalog-1.png").writeBytes(byteArrayOf(1, 2, 3))
        futaberWallpaperBytesCache.put("catalog-1.png", byteArrayOf(1, 2, 3))
        val saved = mutableListOf<String>()
        val name = futaberSaveWallpaper(
            store { k, v -> saved += "$k=$v" }, files, FutaberWallpaperSlot.Catalog, "new.png", byteArrayOf(4, 5, 6),
            current = { "catalog-1.png" }, commit = com.valoser.futacha.shared.util.ChangeCommit.Always, decodes = { true }
        ).getOrThrow()
        assertEquals(listOf(name), folder.names())
        assertEquals(listOf("${FutaberWallpaperSlot.Catalog.fileKey}=$name"), saved)
        assertNull(futaberWallpaperBytesCache.get("catalog-1.png"), "the replaced picture's bytes are not kept")
        // Taken away (「選択なし」): the file and its bytes go.
        futaberWallpaperBytesCache.put(name, byteArrayOf(4, 5, 6))
        futaberClearWallpaper(store { k, v -> saved += "$k=$v" }, files, FutaberWallpaperSlot.Catalog, { name },
            com.valoser.futacha.shared.util.ChangeCommit.Always).getOrThrow()
        assertEquals(emptyList<String>(), folder.names())
        assertNull(futaberWallpaperBytesCache.get(name))
    }

    /** A store holding what was saved, read back as the settings are. */
    private fun keepingStore(held: kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>): com.valoser.futacha.shared.classic.ClassicStore =
        java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(com.valoser.futacha.shared.classic.ClassicStore::class.java)
        ) { _, method, args ->
            when (method.name) {
                "savePreference" -> { held.value = held.value + (args[0] as String to args[1] as String); Unit }
                "getPreferences" -> held
                else -> error("not used here: ${method.name}")
            }
        } as com.valoser.futacha.shared.classic.ClassicStore

    /** A decoder that throws is a picture refused, given as a failure: before, the error went past the caller's onFailure. */
    @Test fun aDecoderThatThrowsRefusesThePictureAsAFailure() = withFolder { files, folder ->
        val result = futaberSaveWallpaper(
            store { _, _ -> error("not stored") }, files, FutaberWallpaperSlot.Catalog, "new.png", byteArrayOf(4, 5, 6),
            current = { null }, commit = com.valoser.futacha.shared.util.ChangeCommit.Always,
            decodes = { throw IllegalArgumentException("decoder") }
        )
        assertEquals(FUTABER_WALLPAPER_UNREADABLE_MESSAGE, result.exceptionOrNull()?.message)
        assertEquals(emptyList<String>(), folder.names())
    }

    /** Where change A is when the person does something else. */
    private enum class Stage { Reading, Decoding, Writing, Storing, AfterStored, Cleanup }

    /** What the person does then: another picture, 「選択なし」, closing the screen (or changing the mode), and both. */
    private enum class Later { Picture, Clear, ScreenGone, ScreenGoneThenClear }

    /** Holds change A at [stage]: the first call that reaches it waits until [release]. */
    private class Gate(private val stage: Stage) {
        val reached = java.util.concurrent.CountDownLatch(1)
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        private val hit = java.util.concurrent.atomic.AtomicBoolean()

        suspend fun at(here: Stage) {
            if (here == stage && hit.compareAndSet(false, true)) { reached.countDown(); release.await() }
        }

        fun blockAt(here: Stage) {
            if (here == stage && hit.compareAndSet(false, true)) { reached.countDown(); kotlinx.coroutines.runBlocking { release.await() } }
        }
    }

    /**
     * Every stage of a wallpaper change A (the picked file still being read, decoded, written, its name stored, the
     * menu set, the old file removed) x every later action. What the person did last stays, and the folder holds
     * exactly the file the stored name points at. The change is asked for as the picker opens: a picture read after
     * 「選択なし」 used to start a change of its own then and came back.
     */
    @Test fun everyStageOfAChangeAgainstEveryLaterActionKeepsWhatWasDoneLast() {
        val failures = mutableListOf<String>()
        for (stage in Stage.entries) for (later in Later.entries) withFolder { files, folder ->
            folder.mkdirs()
            java.io.File(folder, "catalog-1.png").writeBytes(byteArrayOf(1, 2, 3))
            val key = FutaberWallpaperSlot.Catalog.fileKey
            val held = kotlinx.coroutines.flow.MutableStateFlow(mapOf(key to "catalog-1.png"))
            val gate = Gate(stage)
            val store = java.lang.reflect.Proxy.newProxyInstance(
                javaClass.classLoader, arrayOf(com.valoser.futacha.shared.classic.ClassicStore::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "savePreference" -> { gate.blockAt(Stage.Storing); held.value = held.value + (args[0] as String to args[1] as String); Unit }
                    "getPreferences" -> held
                    else -> error("not used here: ${method.name}")
                }
            } as com.valoser.futacha.shared.classic.ClassicStore
            val gated = object : com.valoser.futacha.shared.util.FileSystem by files {
                override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> {
                    gate.at(Stage.Writing); return files.writeBytes(path, bytes)
                }
                override suspend fun delete(path: String): Result<Unit> {
                    gate.at(Stage.Cleanup); return files.delete(path)
                }
            }
            val slot = FutaberWallpaperSlot.Catalog
            val current: suspend () -> String? = { futaberStoredWallpaper(store, slot) }
            val changes = com.valoser.futacha.shared.util.LatestChanges<FutaberWallpaperSlot>()
            val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default + kotlinx.coroutines.Job())
            val afterwards = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default + kotlinx.coroutines.Job())
            val a = changes.ask(slot) // the picker opens
            fun saveA() = changes.start(screen, a) { commit ->
                val _ = futaberSaveWallpaper(store, gated, slot, "a.png", byteArrayOf(10), current, commit,
                    decodes = { gate.blockAt(Stage.Decoding); true }, afterStored = { gate.at(Stage.AfterStored) })
            }
            var aJob: kotlinx.coroutines.Job? = null
            if (stage != Stage.Reading) {
                aJob = saveA()
                check(gate.reached.await(5, java.util.concurrent.TimeUnit.SECONDS)) { "$stage was not reached" }
            }
            fun clear() = changes.start(afterwards, changes.ask(slot)) { commit ->
                val _ = futaberClearWallpaper(store, gated, slot, current, commit)
            }
            val bJob = when (later) {
                Later.Picture -> changes.start(afterwards, changes.ask(slot)) { commit ->
                    val _ = futaberSaveWallpaper(store, gated, slot, "b.png", byteArrayOf(20), current, commit,
                        decodes = { Thread.sleep(5); true }) // not in A's millisecond: the names differ
                }
                Later.Clear -> clear()
                Later.ScreenGone -> { screen.cancel(); null }
                Later.ScreenGoneThenClear -> { screen.cancel(); clear() }
            }
            if (stage == Stage.Reading) aJob = saveA() // the picked file is read only now
            gate.release.complete(Unit)
            kotlinx.coroutines.withTimeout(10_000) { aJob?.join(); bJob?.join() }
            val stored = held.value[key].orEmpty()
            val names = folder.names()
            val expected = when (later) {
                Later.Picture -> names.size == 1 && stored == names.single() &&
                    java.io.File(folder, stored).readBytes().toList() == byteArrayOf(20).toList()
                Later.Clear, Later.ScreenGoneThenClear -> stored == "" && names.isEmpty()
                Later.ScreenGone -> names == listOf(stored)
            }
            if (!expected) failures += "$stage x $later: stored=$stored folder=$names"
            screen.cancel(); afterwards.cancel()
        }
        assertEquals(emptyList<String>(), failures)
    }
}
