package com.valoser.futacha.shared.ui.futaber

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
            previous = "catalog-1.png", decodes = { false }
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
                previous = null, decodes = { true }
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
            previous = "catalog-1.png", decodes = { true }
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
            previous = "catalog-1.png", decodes = { true }
        ).getOrThrow()
        assertEquals(listOf(name), folder.names())
        assertEquals(listOf("${FutaberWallpaperSlot.Catalog.fileKey}=$name"), saved)
        assertNull(futaberWallpaperBytesCache.get("catalog-1.png"), "the replaced picture's bytes are not kept")
        // Taken away (「選択なし」): the file and its bytes go.
        futaberWallpaperBytesCache.put(name, byteArrayOf(4, 5, 6))
        futaberClearWallpaper(store { k, v -> saved += "$k=$v" }, files, FutaberWallpaperSlot.Catalog, name).getOrThrow()
        assertEquals(emptyList<String>(), folder.names())
        assertNull(futaberWallpaperBytesCache.get(name))
    }
}
