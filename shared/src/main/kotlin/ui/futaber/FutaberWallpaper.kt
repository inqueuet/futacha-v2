@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.util.writeNewFile
import com.valoser.futacha.shared.util.readBytesWithin
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import coil3.compose.AsyncImage
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.ui.image.LocalFutachaImageLoader
import com.valoser.futacha.shared.ui.startOn
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Clock

/*
 * L-B12 (C14〜C17): futaber's wallpapers. A picture the person picks is copied into the app's own folder (not in the
 * settings backup: it lives under `private/`), and drawn faintly over the catalog (0.10), the thread (0.10) and the writing
 * screen (0.20); the board list (futaber's 「メニュー」) takes it behind its rows at 0.65, or keeps the dark polygons
 * (デフォルト) or the blue gradient (デフォルト(旧)).
 */

internal const val FUTABER_WALLPAPER_DIRECTORY = "private/futaber_wallpaper"
internal const val FUTABER_WALLPAPER_MAX_BYTES = 8L * 1024 * 1024
private val FUTABER_WALLPAPER_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

/** The screens that can have a wallpaper. [defaultOpacityPercent] is futaber's 透過度 for it (0.10 / 0.20 / 0.65). */
internal enum class FutaberWallpaperSlot(val id: String, val label: String, val defaultOpacityPercent: Int) {
    Catalog("catalog", "カタログの壁紙", 10),
    Thread("thread", "スレッドの壁紙", 10),
    Post("post", "書き込み画面の壁紙", 20),
    Menu("menu", "メニューの壁紙", 65);

    val fileKey: String get() = "compat.futaber.wallpaper.$id"
    val opacityKey: String get() = "compat.futaber.wallpaper.$id.opacity"
}

/** futaber's 「メニュー」 background: the polygons, the old blue gradient, or the picked picture. */
internal enum class FutaberMenuBackground(val persisted: String, val label: String) {
    Default("default", "デフォルト"), Old("old", "デフォルト(旧)"), Image("image", "画像");

    companion object {
        fun from(stored: String?): FutaberMenuBackground = entries.firstOrNull { it.persisted == stored } ?: Default
    }
}

internal const val FUTABER_MENU_BACKGROUND_KEY = "compat.futaber.wallpaper.menuKind"
internal const val FUTABER_WALLPAPER_STEP_PERCENT = 5

/** What the settings hold about the wallpapers. */
internal data class FutaberWallpapers(
    val files: Map<FutaberWallpaperSlot, String> = emptyMap(),
    val opacityPercent: Map<FutaberWallpaperSlot, Int> = emptyMap(),
    val menuBackground: FutaberMenuBackground = FutaberMenuBackground.Default
) {
    fun file(slot: FutaberWallpaperSlot): String? = files[slot]
    fun opacity(slot: FutaberWallpaperSlot): Int = opacityPercent[slot] ?: slot.defaultOpacityPercent

    companion object {
        fun from(preferences: Map<String, String>): FutaberWallpapers = FutaberWallpapers(
            files = FutaberWallpaperSlot.entries.mapNotNull { slot ->
                preferences[slot.fileKey]?.takeIf { futaberWallpaperFileNameIsValid(it) }?.let { slot to it }
            }.toMap(),
            opacityPercent = FutaberWallpaperSlot.entries.mapNotNull { slot ->
                preferences[slot.opacityKey]?.toIntOrNull()?.takeIf { it in 0..100 }?.let { slot to it }
            }.toMap(),
            menuBackground = FutaberMenuBackground.from(preferences[FUTABER_MENU_BACKGROUND_KEY])
        )
    }
}

/** A stored name is one we wrote: `<slot>-<time>.<ext>` and nothing that leaves the folder. */
internal fun futaberWallpaperFileNameIsValid(name: String): Boolean =
    name.isNotEmpty() && name.length <= 80 && '/' !in name && '\\' !in name && ".." !in name &&
        name.substringAfterLast('.', "").lowercase() in FUTABER_WALLPAPER_EXTENSIONS

/** The opacity after a − (−1) or ＋ (+1) step, kept inside 0〜100. */
internal fun futaberWallpaperOpacityStep(percent: Int, direction: Int): Int =
    (percent + direction * FUTABER_WALLPAPER_STEP_PERCENT).coerceIn(0, 100)

/** futaber's 透過度 as it is shown ("0.10"). */
internal fun futaberWallpaperOpacityShown(percent: Int): String = "${percent / 100}.${(percent % 100).toString().padStart(2, '0')}"

/**
 * Copies [bytes] (named [pickedName]) to the wallpaper folder as the picture of [slot] and stores its name; the file it
 * replaces ([current], read as the name is stored) is removed after the new one is stored. A name or size that is not a
 * picture, or bytes that do not decode as one (or whose decoding fails), are refused before anything is written. When
 * the name cannot be stored, or [commit] finds a newer change of the slot (a later picture, 「選択なし」), the new file
 * is removed and what is stored stays. [alsoStore] is stored with the name in the same single write: a second write after
 * it (the menu's kind) failed on its own, and the person was told the save failed with the name already stored, the
 * replaced file never removed.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun futaberSaveWallpaper(
    store: ClassicStore,
    fileSystem: FileSystem,
    slot: FutaberWallpaperSlot,
    pickedName: String,
    bytes: ByteArray,
    current: suspend () -> String?,
    commit: com.valoser.futacha.shared.util.ChangeCommit,
    decodes: (ByteArray) -> Boolean = ::futaberWallpaperDecodes,
    alsoStore: Map<String, String> = emptyMap(),
    /** The wall clock of the file's name (tests set it back or fix it: the name is only a hint, never an owner). */
    nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
): Result<String> = com.valoser.futacha.shared.util.resultCatching {
    val extension = pickedName.substringAfterLast('.', "").lowercase()
    if (extension !in FUTABER_WALLPAPER_EXTENSIONS) return Result.failure(IllegalArgumentException("壁紙にできる画像はJPEG・PNG・WebPです"))
    if (bytes.isEmpty() || bytes.size > FUTABER_WALLPAPER_MAX_BYTES) {
        return Result.failure(IllegalArgumentException("壁紙の画像が大きすぎます（8MBまで）"))
    }
    // A small decode of the whole picture, off the screen's thread.
    val readable = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.parsing) {
        try {
            decodes(bytes)
        } catch (@Suppress("TooGenericExceptionCaught") _: RuntimeException) { // a decoder's own error: not a picture
            false
        }
    }
    if (!readable) return Result.failure(IllegalArgumentException(FUTABER_WALLPAPER_UNREADABLE_MESSAGE))
    var written: String? = null
    return try {
        // A new file, never over one that is there: the same slot, time and extension (a clock set back or fixed) named the
        // file the stored name pointed at, which was replaced before the name was stored and removed when storing failed.
        val stem = "${slot.id}-${nowMillis()}"
        futaberWallpapersMadeThisRun.note(stem) // before it is written: never taken for a leftover in this run
        fileSystem.createDirectory(FUTABER_WALLPAPER_DIRECTORY).getOrThrow()
        val name = fileSystem.writeNewFile(
            com.valoser.futacha.shared.model.SaveLocation.Path(FUTABER_WALLPAPER_DIRECTORY), "", stem, extension,
            listOf("$stem.$extension") + (2..WALLPAPER_NAME_TRIES).map { "$stem-$it.$extension" },
        ) { sink -> sink.write(bytes, 0, bytes.size) }
        written = name
        // Not cut short by a cancellation: once the name is stored, the file is never taken for an unstored one.
        // written is cleared in the same block, so a cancellation seen as the block returns finds nothing to remove.
        val previous = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            commit.ifLatest {
                val previous = current()
                store.savePreferences(alsoStore + (slot.fileKey to name))
                written = null
                previous ?: ""
            }
        }
        if (previous == null) {
            // A newer change of the slot was started: it decides, and this picture is not kept.
            throw CancellationException("a newer wallpaper change of ${slot.id} was started")
        }
        if (previous != name) removeReplacedWallpaper(fileSystem, previous)
        Result.success(name)
    } catch (cancelled: CancellationException) {
        written?.let { cleanUpAfter(cancelled) { removeUnstoredWallpaper(fileSystem, it) } }
        throw cancelled
    } catch (failure: Throwable) {
        written?.let { cleanUpAfter(failure) { removeUnstoredWallpaper(fileSystem, it) } }
        Result.failure(failure)
    }
}

internal const val FUTABER_WALLPAPER_UNREADABLE_MESSAGE = "壁紙にできる画像として読めませんでした"

/** Names tried before a file takes a name of its own (`<slot>-<time>-w<random>`). */
private const val WALLPAPER_NAME_TRIES = 4

/**
 * The saves and 「選択なし」 of each wallpaper, newest asked for first. One for the app, not one per screen: a picture
 * still being read when the テーマ page closed, or when the mode changed, cannot come back after a later change.
 */
internal val futaberWallpaperChanges = com.valoser.futacha.shared.util.LatestChanges<FutaberWallpaperSlot>()

/** A wallpaper pick's change as a picker's purpose, and back: only this process's requests come back. */
internal fun encodeFutaberWallpaperPick(request: com.valoser.futacha.shared.util.ChangeRequest<FutaberWallpaperSlot>): String =
    "${request.key.name}|${futaberWallpaperChanges.encode(request)}"

internal fun decodeFutaberWallpaperPick(purpose: String?): com.valoser.futacha.shared.util.ChangeRequest<FutaberWallpaperSlot>? {
    val separator = purpose?.indexOf('|')?.takeIf { it > 0 } ?: return null
    val slot = FutaberWallpaperSlot.entries.firstOrNull { it.name == purpose.substring(0, separator) } ?: return null
    return futaberWallpaperChanges.decode(slot, purpose.substring(separator + 1))
}

/** The file name [slot] holds now in [store] (read as a change commits, not when it was started). */
internal suspend fun futaberStoredWallpaper(store: ClassicStore, slot: FutaberWallpaperSlot): String? =
    store.preferences.first()[slot.fileKey]?.takeIf { futaberWallpaperFileNameIsValid(it) }

/**
 * The file a stored change replaced. Not cut short by a cancellation (a later change of the slot, the screen closing):
 * the name no longer points at it, and nothing would remove it afterwards.
 */
private suspend fun removeReplacedWallpaper(fileSystem: FileSystem, previous: String) {
    if (!futaberWallpaperFileNameIsValid(previous)) return
    futaberWallpaperBytesCache.remove(previous)
    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        fileSystem.delete("$FUTABER_WALLPAPER_DIRECTORY/$previous")
            .onFailure { com.valoser.futacha.shared.util.Logger.w("FutaberWallpaper", "The replaced wallpaper stays: ${it.message}") }
    }
}

/** A new file whose name was not stored: nothing points at it, so it goes (it was left in the folder before). */
private suspend fun removeUnstoredWallpaper(fileSystem: FileSystem, name: String) {
    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        fileSystem.delete("$FUTABER_WALLPAPER_DIRECTORY/$name")
    }
}

/**
 * Whether [bytes] decode as a whole picture: a header with a size is not enough, the body is decoded too (made small,
 * at most [WALLPAPER_CHECK_SIDE_PX] on its longer side, so no full-size picture is made). From Android 9 a picture
 * that decodes only in part (a cut-off file) is refused; before it, one that decodes to nothing is.
 */
internal fun futaberWallpaperDecodes(bytes: ByteArray): Boolean {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
    val sample = wallpaperCheckSample(bounds.outWidth, bounds.outHeight)
    return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
        wholePictureDecodes(bytes, sample)
    } else {
        val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { it.recycle(); true } ?: false
    }
}

private const val WALLPAPER_CHECK_SIDE_PX = 512

/** The power of two that brings the longer side of [width] × [height] to [WALLPAPER_CHECK_SIDE_PX] or less. */
internal fun wallpaperCheckSample(width: Int, height: Int): Int {
    var sample = 1
    while (maxOf(width, height) / sample > WALLPAPER_CHECK_SIDE_PX) sample *= 2
    return sample
}

@androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.P)
private fun wholePictureDecodes(bytes: ByteArray, sample: Int): Boolean = try {
    val source = android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
    android.graphics.ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
        decoder.setTargetSampleSize(sample)
        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        // A picture cut off part way: refused (returning false makes the decode throw).
        decoder.setOnPartialImageListener { false }
    }.recycle()
    true
} catch (_: java.io.IOException) {
    false
}

/**
 * Takes [slot]'s picture away (「選択なし」): the name ([current], read as it is cleared) is cleared first, then the file
 * removed; nothing happens when [commit] finds a newer change of the slot.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun futaberClearWallpaper(
    store: ClassicStore,
    fileSystem: FileSystem?,
    slot: FutaberWallpaperSlot,
    current: suspend () -> String?,
    commit: com.valoser.futacha.shared.util.ChangeCommit,
): Result<Unit> = try {
    val previous = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        commit.ifLatest { current().also { store.savePreference(slot.fileKey, "") } ?: "" }
    } ?: throw CancellationException("a newer wallpaper change of ${slot.id} was started")
    if (fileSystem != null) removeReplacedWallpaper(fileSystem, previous)
    Result.success(Unit)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Throwable) {
    Result.failure(failure)
}

/** Where the wallpaper files are read from (the app provides it from its file system; null draws no wallpaper). */
internal val LocalFutaberWallpaperFiles = compositionLocalOf<FileSystem?> { null }

/** The picture of [slot] at its opacity, drawn over (or, for the menu, behind) the screen; nothing while none is chosen. */
@Composable
internal fun FutaberWallpaperImage(slot: FutaberWallpaperSlot, modifier: Modifier = Modifier) {
    val wallpapers = LocalFutaberDisplaySettings.current.wallpapers
    val files = LocalFutaberWallpaperFiles.current ?: return
    val name = wallpapers.file(slot) ?: return
    // Fully transparent draws nothing, so the picture is not read or decoded (audit A7).
    if (wallpapers.opacity(slot) <= 0) return
    // The bytes are kept per file (one per screen), so a screen that comes back does not read up to 8MB again, and the
    // same array lets the image loader's memory cache find the decoded picture (audit A7).
    var bytes by remember(name) { mutableStateOf(futaberWallpaperBytesCache.get(name)) }
    LaunchedEffect(name) {
        if (bytes == null) bytes = files.readBytesWithin("$FUTABER_WALLPAPER_DIRECTORY/$name", FUTABER_WALLPAPER_MAX_BYTES).getOrNull()?.also { futaberWallpaperBytesCache.put(name, it) }
    }
    val loaded = bytes ?: return
    AsyncImage(
        model = loaded, imageLoader = LocalFutachaImageLoader.current, contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxSize().alpha(wallpapers.opacity(slot) / 100f).testTag("futaber-wallpaper-${slot.id}")
    )
}

/** Over the screen that [slot] names; it takes no touch (an image draws and does not click). */
@Composable
internal fun FutaberWallpaperOverlay(slot: FutaberWallpaperSlot) {
    Box(Modifier.fillMaxSize()) { FutaberWallpaperImage(slot) }
}

/**
 * The wallpaper sections of the テーマ page (C14〜C17): for each screen 「選択なし」／「画像を選択」 and the 透過度 −＋; the
 * menu's has the two defaults as well. A picture needs the app's file system; without it the rows stay but say so.
 */
@Composable
internal fun FutaberWallpaperSections(
    settings: FutaberDisplaySettings,
    services: FutaberMediaServices?,
    /** Where a picture's save or removal runs: it ends even when the settings close. */
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    onSettingChange: (String, String) -> Unit,
    onNotice: (String) -> Unit
) {
    val wallpapers = settings.wallpapers
    // The change a pick is for, asked for as the picker opens (futaberWallpaperChanges): 「選択なし」 or another pick of
    // the slot made while the picture is still read makes it stale, so the picture read late starts nothing. It is the
    // pick's purpose, kept in saved state: a screen made again while the picker shows still knows it (2026-12-15).
    val changes = futaberWallpaperChanges
    val pick = rememberFutaberPurposePhotoPicker(
        maxBytes = FUTABER_WALLPAPER_MAX_BYTES,
        onPicked = { image, purpose ->
            val request = decodeFutaberWallpaperPick(purpose)
            if (request == null) {
                onNotice(com.valoser.futacha.shared.ui.picker.POST_FORM_PICK_LOST)
                return@rememberFutaberPurposePhotoPicker
            }
            val slot = request.key
            val target = services
            val files = target?.fileSystem
            if (!changes.isLatest(request)) Unit // 「選択なし」 or another pick came after it: it decides
            else if (target == null || files == null) onNotice("壁紙を保存できません")
            else changes.startOn(lastingWork, request) { commit ->
                futaberSaveWallpaper(
                    target.store, files, slot, image.fileName, image.bytes,
                    current = { futaberStoredWallpaper(target.store, slot) }, commit = commit,
                    // The menu shows its picture only once there is one: chosen with the picture, not as the picker opens.
                    alsoStore = if (slot == FutaberWallpaperSlot.Menu) {
                        mapOf(FUTABER_MENU_BACKGROUND_KEY to FutaberMenuBackground.Image.persisted)
                    } else emptyMap(),
                ).onFailure { onNotice(if (it is IllegalArgumentException) it.message.orEmpty() else "壁紙を保存できませんでした") }
            }
        },
        onFinished = {},
        onError = { onNotice(it) }
    )
    FutaberWallpaperSlot.entries.forEach { slot ->
        val chosen = wallpapers.file(slot) != null
        val menuKind = wallpapers.menuBackground
        FutaberTableSection(slot.label, tag = "futaber-wallpaper-${slot.id}-title") {
            if (slot == FutaberWallpaperSlot.Menu) {
                FutaberMenuBackground.entries.forEachIndexed { index, kind ->
                    FutaberTableCheckRow(
                        kind.label, "futaber-wallpaper-menu-${kind.persisted}", menuKind == kind,
                        last = false
                    ) {
                        // A picture still being read brings the menu to its picture: a default chosen since stands.
                        if (kind != FutaberMenuBackground.Image) { val _ = changes.ask(slot) }
                        onSettingChange(FUTABER_MENU_BACKGROUND_KEY, kind.persisted)
                    }
                }
            } else {
                FutaberTableCheckRow("選択なし", "futaber-wallpaper-${slot.id}-none", !chosen) {
                    val target = services
                    if (chosen && target != null) changes.startOn(lastingWork, changes.ask(slot)) { commit ->
                        futaberClearWallpaper(
                            target.store, target.fileSystem, slot, current = { futaberStoredWallpaper(target.store, slot) }, commit = commit
                        ).onFailure { onNotice("壁紙を外せませんでした") }
                    }
                }
            }
            FutaberTableActionRow(
                "画像を選択", "futaber-wallpaper-${slot.id}-pick", last = false, enabled = services?.fileSystem != null
            ) {
                pick { encodeFutaberWallpaperPick(changes.ask(slot)) }
            }
            val percent = wallpapers.opacity(slot)
            FutaberTableStepperRow(
                label = "透過度 = ${futaberWallpaperOpacityShown(percent)}", rowTag = "futaber-wallpaper-${slot.id}-opacity",
                valueTag = "futaber-wallpaper-${slot.id}-opacity-value", minusTag = "futaber-wallpaper-${slot.id}-minus",
                plusTag = "futaber-wallpaper-${slot.id}-plus", last = true,
                canDecrease = percent > 0, canIncrease = percent < 100,
                onDecrease = { onSettingChange(slot.opacityKey, futaberWallpaperOpacityStep(percent, -1).toString()) },
                onIncrease = { onSettingChange(slot.opacityKey, futaberWallpaperOpacityStep(percent, 1).toString()) }
            )
        }
    }
}

/** The wallpaper files read so far, by file name; at most one per screen ([FutaberWallpaperSlot]), the oldest dropped. */
/**
 * The wallpapers' bytes, one per screen at most, and [maxBytes] in all (ByteCacheArchitectureTest): kept by count only,
 * four pictures of up to 8 MB each held 32 MB for the life of the process beside the image loader's decoded ones. A
 * picture that does not fit is read again when its screen comes back. [clear] lets memory pressure take them all.
 */
internal class FutaberWallpaperBytesCache(capacity: Int, maxBytes: Long) {
    private val entries = com.valoser.futacha.shared.util.SizedLru<String, ByteArray>(capacity, maxBytes) { _, bytes -> bytes.size.toLong() }
    @Synchronized fun get(name: String): ByteArray? = entries.get(name)

    /** A picture that was replaced or taken away: its bytes are not kept for a slot that no longer shows it. */
    @Synchronized fun remove(name: String) { entries.remove(name) }

    @Synchronized fun put(name: String, bytes: ByteArray) {
        val _ = entries.put(name, bytes) // one that does not fit is not kept: read again next time
    }

    @Synchronized fun clear() { entries.clear() }

    @Synchronized internal fun keptBytesForTest(): Long = entries.bytes
}

/** One 8 MB picture and the smaller ones of the other screens. */
internal const val FUTABER_WALLPAPER_KEPT_BYTES = 12L * 1024 * 1024

internal val futaberWallpaperBytesCache =
    FutaberWallpaperBytesCache(FutaberWallpaperSlot.entries.size, FUTABER_WALLPAPER_KEPT_BYTES)
