@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.util.inTurn
import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.listFilesOrNothing
import com.valoser.futacha.shared.util.getFileSizeOrUnknown
import com.valoser.futacha.shared.util.readStringWithin
import com.valoser.futacha.shared.util.readBytesWithin
import com.valoser.futacha.shared.util.readSome
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.media.isMemoryExhaustion
import com.valoser.futacha.shared.media.source.originalMediaSourceOrNull
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import com.valoser.futacha.shared.classic.futaber.futaberCompatBoardKey
import com.valoser.futacha.shared.classic.futaber.futaberHistoryThreadUrl
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import com.valoser.futacha.shared.util.writeNewFile
import com.valoser.futacha.shared.util.isStalePartialFile
import com.valoser.futacha.shared.util.partialFileName
import com.valoser.futacha.shared.service.withMediaSaveSource
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Folder of the saved files, inside the app's data folder (the share sheet can read it). */
internal const val FUTABER_MHT_DIRECTORY = "futaber_mht"

/**
 * Pictures taken out of a file to show it; rebuilt when a file is opened. It is in the app's private area
 * (not the one the files app shows or the backup takes), and only a few files' pictures are kept.
 */
internal const val FUTABER_MHT_CACHE_DIRECTORY = "private/futaber_mht_cache"

/**
 * Pictures of a file that was opened as a tab of としあき(仮): the tab's posts point at these copies, so they stay after
 * the file is deleted or another file is opened, one of the same name included (a newer file's pictures push out the oldest ones only past
 * [MAX_TAB_MEDIA_FOLDERS] files).
 */
internal const val FUTABER_MHT_TAB_MEDIA_DIRECTORY = "private/futaber_mht_tab_media"

/** Where the pictures were kept before: in the data folder itself. Nothing refers to it any more; it is only cleaned up per file. */
private const val LEGACY_CACHE_DIRECTORY = "futaber_mht_cache"

private const val RECENT_FILE = ".recent"

/** In a picture folder: which file's pictures it holds, written once all of them are (audit 14). */
private const val EXTRACTED_MARKER = ".extracted"

/** The file's length and checksum: two opens of the same bytes share a folder, a changed file of the same name does not. */
private fun extractionFingerprint(bytes: ByteArray): String {
    val crc = java.util.zip.CRC32()
    crc.update(bytes, 0, bytes.size)
    // v2: pictures are numbered by their place among the post's addresses, a broken one included (v1 left it out).
    return "v2:${bytes.size}:${crc.value}"
}

/** [extractionFingerprint] at the end of a folder's name. */
private val FINGERPRINT_IN_A_NAME = Regex("""-v2-[0-9]+-[0-9]+$""")

/** The picture of [part], or null when it is broken or would not fit in the memory left. */
private fun decodedPictureOrNull(part: FutaberMhtPart): ByteArray? = try {
    com.valoser.futacha.shared.util.HeapHeadroom.require(part.bodySizeAtMost)
    part.bodyOrNull()
} catch (_: com.valoser.futacha.shared.util.NotEnoughMemoryException) {
    com.valoser.futacha.shared.util.Logger.w("FutaberMhtLibrary", "A picture of ${part.bodySizeAtMost} bytes was left out: not enough memory")
    null
}

/** What is written to and removed from each picture root (the viewer's, the tabs'), one after the other and holding no lock, for the whole process (a library is made by each screen that opens files). */
private val mhtViewFolders = com.valoser.futacha.shared.util.WorkQueue("mht-view-folders", maxRequests = 64)
private val mhtTabFolders = com.valoser.futacha.shared.util.WorkQueue("mht-tab-folders", maxRequests = 64)

/** Choosing a file's name and writing it, for the whole process (a library is made by each screen that saves). */
private val mhtNameLock = com.valoser.futacha.shared.util.WorkQueue("mht-names", maxRequests = 64) // in turn, no lock over the disk
private const val MAX_NAME_TRIES = 50

/** A name's own part: with the hidden name's marks around it while it is written, it stays under the 255 bytes a name may have. */
private const val MAX_STEM_BYTES = 150

/** The start of the text within [limit] bytes of UTF-8, never cutting a character. */
@Suppress("RawTextCut") // the cut is at the start of a character (codePointAt), counted in bytes, which no shared cut does
internal fun String.atMostUtf8Bytes(limit: Int): String {
    var bytes = 0
    var at = 0
    while (at < length) {
        val point = codePointAt(at)
        bytes += when { point < 0x80 -> 1; point < 0x800 -> 2; point < 0x10000 -> 3; else -> 4 }
        if (bytes > limit) return substring(0, at)
        at += Character.charCount(point)
    }
    return this
}
private const val MHT_TEMP_NAME = "save.mht"
private const val MAX_STALE_TEMPS_SWEPT = 16
private const val MAX_VIEW_CACHE_FOLDERS = 6
private const val MAX_TAB_MEDIA_FOLDERS = 20

private const val MAX_PICTURE_BYTES = 12L * 1024L * 1024L
private const val MAX_LIST_THUMB_BYTES = 40 * 1024
private const val WRITE_SLICE_BYTES = 256 * 1024

private const val FUTABER_MHT_THREAD_TOO_LARGE_MESSAGE = "スレッドが大きすぎて保存できません"

/** The file chosen in a list is not the one under its name any more. */
internal const val FUTABER_MHT_REPLACED_MESSAGE = "新しく保存し直されたファイルのため、削除しませんでした。もう一度確かめてください"

private const val MEMORY_MESSAGE = "メモリが不足したため処理できませんでした。ファイルが大きすぎる可能性があります"

/** What a row of the list shows of a name; the whole one is in the file. */
private const val MAX_LIST_TITLE_CHARS = 300
private const val MAX_LIST_BOARD_NAME_CHARS = 100

/** A longer address, key or number in a header is no board's or thread's: it is taken for none, never cut to another. */
private const val MAX_LIST_ADDRESS_CHARS = 2_048

/**
 * One file of the "MHTファイル" list: what the header says, without reading the whole file.
 *
 * It holds no picture (a list of 2,000 files with the thumbnail of each ran a small heap out): a row that is shown asks
 * [FutaberMhtLibrary.thumbnail] for its own. With the limits above a row is a few hundred bytes, and never more than
 * about 15 KB whatever its file says.
 */
internal data class FutaberMhtEntry(
    val fileName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val title: String,
    val boardName: String,
    val boardKey: String?,
    val boardUrl: String?,
    val threadId: String,
    val savedAtMillis: Long,
    val postCount: Int,
    val withFullImages: Boolean,
    /**
     * Which file of this name it is (who the file is, when it changed, its size, when it was saved): a save puts another
     * file in its place, and what was chosen here is never done to that one.
     */
    val version: String,
    /** False when the file is there and its header could not be read: only its name is known, and it can be tried again. */
    val headerRead: Boolean
)

/** A file taken in: [isCutShort] when it has no end, so some of what it had may be missing (it is kept as it came). */
internal class FutaberMhtImported(val entry: FutaberMhtEntry, val isCutShort: Boolean)

/** What to save: the thread's page, and the names the file carries (the board's key, name and address). */
internal data class FutaberMhtSaveRequest(
    val boardKey: String,
    val boardName: String,
    val boardUrl: String,
    val threadId: String,
    val title: String,
    /** The thread's own address on the web (the file's snapshot location and the first picture base). */
    val threadUrl: String,
    val page: ThreadPage
)

internal data class FutaberMhtSaveResult(
    val entry: FutaberMhtEntry,
    val pictureCount: Int,
    /** Pictures the file lacks: the download failed, or one was too big, or the file reached its size limit. */
    val missingPictures: Int
)

/** A file opened for reading: the thread, with its pictures written out and the posts pointing at them. */
internal class FutaberMhtOpened(
    val thread: FutaberMhtThread,
    /** The page, with each picture's address replaced by the path of its copy on this device. */
    val page: ThreadPage
)

internal class FutaberMhtLibrary(
    private val fileSystem: FileSystem,
    private val httpClient: FutachaHttp? = null,
    /** The most a saved file may be: what [open] can read. Only tests use another value. */
    private val maxFileBytes: Long = FUTABER_MHT_MAX_READ_BYTES
) {
    /**
     * Two libraries over the same file system and client are the same one: the library keeps nothing of its own, and
     * screens that keep their state per library must not lose it when a parent builds the library again.
     */
    override fun equals(other: Any?): Boolean =
        this === other || (other is FutaberMhtLibrary && other.fileSystem === fileSystem &&
            other.httpClient === httpClient && other.maxFileBytes == maxFileBytes)

    override fun hashCode(): Int = 31 * fileSystem.hashCode() + (httpClient?.hashCode() ?: 0)

    // -----------------------------------------------------------------------------------------------
    // Saving
    // -----------------------------------------------------------------------------------------------

    /**
     * Writes the thread as one MHT file. [fullImages] also takes the full-size pictures, not only the
     * thumbnails. A picture that cannot be fetched is left out and counted; the file is still written.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun save(
        board: BoardSummary,
        ref: FutaberThreadRef,
        page: ThreadPage,
        fullImages: Boolean,
        nowMillis: Long,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<FutaberMhtSaveResult> = save(
        FutaberMhtSaveRequest(
            boardKey = futaberCompatBoardKey(board),
            boardName = board.name,
            boardUrl = board.url,
            threadId = ref.threadId,
            title = ref.title,
            threadUrl = futaberHistoryThreadUrl(board, ref.threadId),
            page = page
        ),
        fullImages, nowMillis, onProgress
    )

    /**
     * The same, for a mode that has no [BoardSummary]: it names the board and the thread itself.
     *
     * Each picture is written as soon as it is fetched, so only one is in memory at a time. The file is written under
     * a temporary name and replaces an earlier file of the same thread only when it is complete; a failure or a
     * cancellation leaves the earlier file as it was. The file never grows past what [open] can read.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun save(
        request: FutaberMhtSaveRequest,
        fullImages: Boolean,
        nowMillis: Long,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<FutaberMhtSaveResult> {
        // Set once the file is in place: from then on the save says it saved, also when the caller was cancelled
        // meanwhile (withContext would otherwise drop the answer on its way back and say "cancelled" of a saved file).
        var committed: FutaberMhtSaveResult? = null
        return try {
            runCatchingMht {
                withContext(AppDispatchers.parsing) { saveNow(request, fullImages, nowMillis, onProgress) { committed = it } }
            }
        } catch (cancelled: CancellationException) {
            committed?.let { Result.success(it) } ?: throw cancelled
        }
    }

    // The file is fetched and written outside the lock, under a temporary name of this save's own (a picture that is
    // slow to come never holds up another thread's save). Only choosing the name and putting the whole file in place
    // run under one lock, so two saves or a save and an import never pick the same free name, nor take a name a file of
    // another thread gets meanwhile.
    private suspend fun saveNow(
        request: FutaberMhtSaveRequest,
        fullImages: Boolean,
        nowMillis: Long,
        onProgress: (done: Int, total: Int) -> Unit,
        onCommitted: (FutaberMhtSaveResult) -> Unit,
    ): FutaberMhtSaveResult = saveNamed(request, fullImages, nowMillis, onProgress, onCommitted)

    private suspend fun saveNamed(
        request: FutaberMhtSaveRequest,
        fullImages: Boolean,
        nowMillis: Long,
        onProgress: (done: Int, total: Int) -> Unit,
        onCommitted: (FutaberMhtSaveResult) -> Unit,
    ): FutaberMhtSaveResult {
        val client = httpClient ?: error("通信を初期化できませんでした")
        val page = request.page
        val posts = page.posts
        // Every limit of the reader is asked before anything is written (a file that is saved can always be opened).
        if (posts.size > FUTABER_MHT_MAX_POSTS) throw FutaberMhtFormatException(FUTABER_MHT_THREAD_TOO_LARGE_MESSAGE)
        FutaberMhtThreadReader.requireThread(posts, request.threadId, request.threadUrl)
        fileSystem.createDirectory(FUTABER_MHT_DIRECTORY).getOrThrow()
        val title = request.title.ifBlank { posts.firstOrNull()?.subject.orEmpty() }.ifBlank { "(無題)" }
        val threadUrl = request.threadUrl

        val addresses = pictureAddresses(posts, fullImages)
        val firstThumb = posts.firstNotNullOfOrNull { post -> post.thumbnailUrl?.takeIf { it.isNotBlank() } }
        val mediaSource = client.originalMediaSourceOrNull()
        onProgress(0, addresses.size)
        // The first thumbnail goes into the header (the list shows it), so it is fetched before anything is written.
        val firstThumbBytes = firstThumb?.let { fetch(client, it, mediaSource, MAX_PICTURE_BYTES) }
        val thumbForList = firstThumbBytes?.takeIf { it.size <= MAX_LIST_THUMB_BYTES }

        val boundary = FutaberMhtWriter.newBoundary(nowMillis)
        val html = FutaberMhtThreadHtml.build(
            title, threadUrl, request.boardName, posts,
            FutaberMhtPageInfo.of(page)
        )
        val custom = buildList {
            add("Version" to "1")
            add("Board" to request.boardKey)
            add("Board-Name" to request.boardName)
            add("Board-Url" to request.boardUrl)
            add("Thread" to request.threadId)
            add("Posts" to posts.size.toString())
            add("Saved" to nowMillis.toString())
            add("Full-Images" to if (fullImages) "1" else "0")
        }
        fun header(facts: List<Pair<String, String>>) = FutaberMhtWriter.header(boundary, title, rfc1123(nowMillis), threadUrl, facts)
        // The list's picture goes in only where the header stays one the reader takes; the picture itself is a part anyway.
        val headerBytes = thumbForList?.let { bytes ->
            @OptIn(ExperimentalEncodingApi::class)
            header(custom + ("Thumb-Data" to Base64.Default.encode(bytes))).takeIf { FutaberMhtWriter.headerIsReadBack(it.size) }
        } ?: header(custom)
        val htmlHead = FutaberMhtWriter.partHead(boundary, "text/html", threadUrl, "utf-8")
        val htmlBytes = html.encodeToByteArray()
        val endBytes = FutaberMhtWriter.end(boundary)
        val fixedBytes = headerBytes.size + htmlHead.size + FutaberMhtWriter.bodySize(htmlBytes.size) + endBytes.size
        if (fixedBytes > maxFileBytes || !FutaberMhtWriter.pageIsReadBack(htmlBytes.size) ||
            !FutaberMhtWriter.headerIsReadBack(headerBytes.size) || !FutaberMhtWriter.partHeadIsReadBack(htmlHead.size)
        ) {
            throw FutaberMhtFormatException(FUTABER_MHT_THREAD_TOO_LARGE_MESSAGE)
        }

        var pictureCount = 0
        var missing = 0
        var contents: MhtContents? = null
        val writtenPath = writeThenPlace(request.boardUrl, request.threadId, { MhtHeld(posts, contents) }) { file ->
            // What the new file holds is told from the bytes written, as an earlier file's is from the bytes read.
            val scan = MhtContentScan()
            val sink = ScannedSink(file, scan)
            contents = null
            pictureCount = 0
            missing = 0
            var written = 0L
            suspend fun put(bytes: ByteArray) {
                sink.write(bytes, 0, bytes.size)
                written += bytes.size
            }
            put(headerBytes)
            put(htmlHead)
            FutaberMhtWriter.writeBody(sink, htmlBytes)
            written += FutaberMhtWriter.bodySize(htmlBytes.size)
            addresses.forEachIndexed { index, address ->
                onProgress(index, addresses.size)
                val room = maxFileBytes - endBytes.size - written
                val bytes = when {
                    // One more part than the reader takes would make the whole file one that cannot be opened.
                    !FutaberMhtWriter.hasRoomForAPicture(pictureCount) -> null
                    address == firstThumb -> firstThumbBytes
                    else -> fetch(client, address, mediaSource, minOf(MAX_PICTURE_BYTES, maxRawBytesFor(room - address.length)))
                }
                val head = bytes?.let { FutaberMhtWriter.partHead(boundary, mimeOf(address, it), address) }
                    ?.takeIf { FutaberMhtWriter.partHeadIsReadBack(it.size) }
                if (bytes == null || head == null || head.size + FutaberMhtWriter.bodySize(bytes.size) > room) {
                    // It could not be fetched, or it does not fit the file's limits.
                    missing++
                    return@forEachIndexed
                }
                put(head)
                FutaberMhtWriter.writeBody(sink, bytes)
                written += FutaberMhtWriter.bodySize(bytes.size)
                pictureCount++
            }
            put(endBytes)
            contents = scan.finish()
        }
        // The file is in place: the save is done, and nothing after this changes that.
        val finalName = writtenPath.substringAfterLast('/')
        return afterCommit {
            // Only shown in the list: a size that cannot be read shows as 0.
            val size = fileSystem.getFileSizeOrUnknown(writtenPath).coerceAtLeast(0L)
            val result = FutaberMhtSaveResult(
                entry = FutaberMhtEntry(
                    fileName = finalName, relativePath = writtenPath, sizeBytes = size, title = title, boardName = request.boardName,
                    boardKey = request.boardKey, boardUrl = request.boardUrl, threadId = request.threadId,
                    savedAtMillis = nowMillis, postCount = posts.size, withFullImages = fullImages,
                    version = versionOf(writtenPath, size, nowMillis), headerRead = true
                ),
                pictureCount = pictureCount,
                missingPictures = missing
            )
            onCommitted(result)
            // The pictures of the file this one replaced stay: a screen may be showing them. They are in a folder of that
            // file's own, which later opens push out, and a delete of this name takes with it.
            afterCommitStep { onProgress(addresses.size, addresses.size) }
            result
        }
    }

    /**
     * The steps after a save or a delete is done (the file placed, or removed): they run to their end also when the
     * caller is cancelled meanwhile, and they cannot turn the done save or delete into a failure.
     */
    private suspend fun <T> afterCommit(block: suspend () -> T): T = withContext(NonCancellable) { block() }

    /**
     * One step after the commit that may fail without changing the answer: the last progress (a screen's callback),
     * removing the viewer's pictures of the removed file. Pictures left behind are never shown for another file (a folder
     * is one file's own, by its content), and an open's trim removes the folders of files that are gone.
     */
    @Suppress("TooGenericExceptionCaught") // Whatever the step throws, the save or delete is done; it is said as done.
    private suspend fun afterCommitStep(step: suspend () -> Unit) {
        try {
            step()
        } catch (_: Exception) {
            // Left undone: see above.
        }
    }

    /**
     * Writes the file under a temporary name of its own, outside the name lock, then (under the lock) puts it where
     * [chooseFileName] says: over this thread's own earlier file, or under the first free new name (a rename refuses a
     * name that is taken). A failure or cancellation removes only the temporary file. Returns the path placed.
     */
    private suspend fun writeThenPlace(boardUrl: String, threadId: String, held: () -> MhtHeld, block: suspend (FileWriteSink) -> Unit): String {
        val base = SaveLocation.Path(fileSystem.getAppDataDirectory())
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        sweepStaleMhtTemps(now)
        val temp = "$FUTABER_MHT_DIRECTORY/" +
            partialFileName(MHT_TEMP_NAME, now, kotlin.random.Random.nextLong().toULong().toString(16))
        var placed: String? = null
        try {
            // In place: a hidden temporary name in the app's own folder, swept when stale.
            fileSystem.writeByteStream(base, temp, block).getOrThrow()
            placed = mhtNameLock.inTurn {
                // The rename is the commit: once asked, it runs to its end and its answer is kept (a cancel during it
                // would otherwise lose the answer of a rename that happened, and the save would say "cancelled").
                // This thread's earlier file is replaced (only by a whole one that holds all it held); otherwise a new file never goes over another.
                when (val target = chooseFileName(boardUrl, threadId, held())) {
                    is MhtTarget.Replace -> {
                        val path = "$FUTABER_MHT_DIRECTORY/${target.name}"
                        withContext(NonCancellable) { fileSystem.replaceAtomically(base, temp, path) }.getOrThrow()
                        path
                    }
                    is MhtTarget.New -> target.names.firstNotNullOfOrNull { name ->
                        val outcome = withContext(NonCancellable) { fileSystem.renameIfAbsent(base, temp, "$FUTABER_MHT_DIRECTORY/$name") }
                        when (val renamed = outcome.getOrThrow()) {
                            is com.valoser.futacha.shared.util.RenameOutcome.Renamed -> renamed.path
                            com.valoser.futacha.shared.util.RenameOutcome.Taken -> null
                            com.valoser.futacha.shared.util.RenameOutcome.Unsupported ->
                                throw java.io.IOException("この保存先では名前を付けられません")
                        }
                    } ?: throw java.io.IOException("保存する名前が空いていません")
                }
            }
            return checkNotNull(placed)
        } finally {
            if (placed == null) withContext(kotlinx.coroutines.NonCancellable) { fileSystem.delete(base, temp) }
        }
    }

    /** A save killed mid-write leaves its temporary file; those over an hour old are removed. */
    private suspend fun sweepStaleMhtTemps(nowMillis: Long) {
        // A sweep: a folder that cannot be listed leaves its leftovers for the next save (a cancel goes on).
        val names = fileSystem.listFilesOrNothing(FUTABER_MHT_DIRECTORY)
            .map { it.trimEnd('/').substringAfterLast('/') }
            .filter { isStalePartialFile(it, MHT_TEMP_NAME, nowMillis) }
            .take(MAX_STALE_TEMPS_SWEPT)
        names.forEach { fileSystem.delete("$FUTABER_MHT_DIRECTORY/$it") }
    }

    /** Writes a new file under the first free of [names], never over a file that is there. Returns the path written. */
    private suspend fun writeNew(stem: String, names: List<String>, block: suspend (FileWriteSink) -> Unit): String =
        fileSystem.writeNewFile(SaveLocation.Path(fileSystem.getAppDataDirectory()), FUTABER_MHT_DIRECTORY, stem, "mht", names, block)

    /** Where a save goes: over this thread's own earlier file, or a new file under the first free of [New.names]. */
    private sealed interface MhtTarget {
        class Replace(val name: String) : MhtTarget
        class New(val stem: String, val names: List<String>) : MhtTarget
    }


    /** At most [maxBytes] of the picture, or null: it could not be fetched, or it is bigger than that. */
    private suspend fun fetch(
        client: FutachaHttp,
        address: String,
        mediaSource: com.valoser.futacha.shared.media.source.OriginalMediaSource?,
        maxBytes: Long
    ): ByteArray? {
        if (maxBytes <= 0L) return null
        return try {
            withMediaSaveSource(client, fileSystem, address, mediaSource) { source ->
                if (source.declaredSize > maxBytes) return@withMediaSaveSource null
                val out = GrowableBytes(source.declaredSize.takeIf { it in 1..maxBytes }?.toInt() ?: (8 * 1024))
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val count = com.valoser.futacha.shared.util.readWaitingThroughEmptyReads { source.read(buffer) }
                    if (count < 0) break
                    out.append(buffer, count)
                    if (out.size > maxBytes) return@withMediaSaveSource null
                }
                out.toByteArray()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    // -----------------------------------------------------------------------------------------------
    // Listing, importing, deleting
    // -----------------------------------------------------------------------------------------------

    /**
     * Every file, newest first. One whose header cannot be read is listed by its name (it is there, it takes room, and it
     * can be tried again, shared or deleted). The headers are read and taken apart off the caller's thread, one file at a
     * time: besides the rows (see [FutaberMhtEntry]) one header block is held at once, some 1 MB with its texts.
     */
    suspend fun list(): List<FutaberMhtEntry> = withContext(AppDispatchers.parsing) {
        if (!fileSystem.exists(FUTABER_MHT_DIRECTORY)) return@withContext emptyList()
        // One that cannot be read is a failure the screen tells, not "no files".
        fileSystem.listFiles(FUTABER_MHT_DIRECTORY)
            .map { it.substringAfterLast('/') }
            .filter { it.endsWith(".mht", ignoreCase = true) && !it.startsWith(".") }
            .mapNotNull { name -> entryOf("$FUTABER_MHT_DIRECTORY/$name") }
            .sortedByDescending { it.savedAtMillis }
    }

    /**
     * The thumbnail the file keeps in its header for the list; null when it has none or it cannot be read. Asked for by a
     * row when it is shown: at most a header block (192 KB) is read for it, off the caller's thread.
     */
    suspend fun thumbnail(entry: FutaberMhtEntry): ByteArray? = withContext(AppDispatchers.parsing) {
        val headers = readHeaders(entry.relativePath) ?: return@withContext null
        FutaberMhtDocument(headers, emptyList()).custom("thumb-data")?.let { data ->
            @OptIn(ExperimentalEncodingApi::class)
            runCatching { Base64.Default.decode(data.filterNot { it.isWhitespace() }) }.getOrNull()
        }
    }

    /** The file at [relativePath] as the list shows it, by its name alone when its header cannot be read; null when it is gone. */
    private suspend fun entryOf(relativePath: String): FutaberMhtEntry? {
        readEntry(relativePath)?.let { return it }
        // Removed since the folder was listed.
        if (!fileSystem.exists(relativePath)) return null
        val fileName = relativePath.substringAfterLast('/')
        val size = fileSystem.getFileSizeOrUnknown(relativePath).coerceAtLeast(0L)
        return FutaberMhtEntry(
            fileName = fileName, relativePath = relativePath, sizeBytes = size, title = fileName.removeSuffix(".mht"),
            boardName = "", boardKey = null, boardUrl = null, threadId = "", savedAtMillis = changedAtOrNull(relativePath) ?: 0L,
            postCount = 0, withFullImages = false, version = versionOf(relativePath, size, 0L), headerRead = false
        )
    }

    /** Reads only the beginning of the file, where the header block is: as much of it as the reader of the whole file takes. */
    private suspend fun readHeaders(relativePath: String): Map<String, String>? {
        val head = fileSystem.readByteStream(relativePath) { source ->
            val out = GrowableBytes()
            val buffer = ByteArray(16 * 1024)
            while (out.size < FUTABER_MHT_MAX_MESSAGE_HEADER_BYTES) {
                val count = source.readSome(buffer)
                if (count < 0) break
                out.append(buffer, count)
                if (hasHeaderEnd(out)) break
            }
            out.toByteArray()
        }.getOrNull() ?: return null
        return FutaberMhtReader.readHeaderBlock(head)
    }

    private suspend fun readEntry(relativePath: String): FutaberMhtEntry? {
        val size = fileSystem.getFileSizeOrUnknown(relativePath).coerceAtLeast(0L)
        val headers = readHeaders(relativePath) ?: return null
        val fileName = relativePath.substringAfterLast('/')
        val doc = FutaberMhtDocument(headers, emptyList())
        fun named(name: String): String? = doc.custom(name)?.takeIf { it.length <= MAX_LIST_ADDRESS_CHARS }
        val savedAt = doc.custom("saved")?.toLongOrNull() ?: 0L
        return FutaberMhtEntry(
            fileName = fileName,
            relativePath = relativePath,
            sizeBytes = size,
            title = (doc.subject ?: fileName.removeSuffix(".mht")).cutText(MAX_LIST_TITLE_CHARS),
            boardName = doc.custom("board-name").orEmpty().cutText(MAX_LIST_BOARD_NAME_CHARS),
            boardKey = named("board"),
            boardUrl = named("board-url"),
            threadId = named("thread") ?: FutaberMhtThreadReader.threadIdFromUrl(headers["snapshot-content-location"]).orEmpty(),
            savedAtMillis = savedAt,
            postCount = doc.custom("posts")?.toIntOrNull() ?: 0,
            withFullImages = doc.custom("full-images") == "1",
            version = versionOf(relativePath, size, savedAt),
            headerRead = true
        )
    }

    /** See [FutaberMhtEntry.version]. What the storage cannot tell is left out; the rest still tells two saves apart. */
    private suspend fun versionOf(relativePath: String, sizeBytes: Long, savedAtMillis: Long): String {
        val identity = runSuspendCatchingPreservingCancellation {
            fileSystem.fileIdentity(SaveLocation.Path(fileSystem.getAppDataDirectory()), relativePath)
        }.getOrNull()
        return listOf(identity.orEmpty(), changedAtOrNull(relativePath)?.toString().orEmpty(), sizeBytes, savedAtMillis).joinToString("/")
    }

    private suspend fun changedAtOrNull(relativePath: String): Long? =
        runSuspendCatchingPreservingCancellation { fileSystem.lastModifiedMillis(relativePath) }.getOrNull()

    private fun hasHeaderEnd(bytes: GrowableBytes): Boolean = bytes.indexOfBlankLine() >= 0

    /**
     * Takes a file from outside (the files app) into the list. The file is read as a whole first, so a file
     * that is not an MHT page of a thread is refused before anything is stored. One that was cut short is stored as it
     * came (it may be the only copy left), and the answer says so: some of what it had may not be in it.
     */
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun import(bytes: ByteArray, originalName: String, nowMillis: Long): Result<FutaberMhtImported> =
        runCatchingMht {
            if (bytes.size.toLong() > FUTABER_MHT_MAX_READ_BYTES) throw FutaberMhtFormatException(FUTABER_MHT_TOO_LARGE_MESSAGE)
            withContext(AppDispatchers.parsing) {
                val document = FutaberMhtReader.parse(bytes)
                val thread = FutaberMhtThreadReader.read(document)
                mhtNameLock.inTurn {
                fileSystem.createDirectory(FUTABER_MHT_DIRECTORY).getOrThrow()
                val stem = sanitize(originalName.substringBeforeLast('.').ifBlank { "import-${thread.threadId}" })
                // Never over a file that is there, whatever a lookup answered (see writeNewFile).
                val relativePath = writeNew(stem, listOf("$stem.mht") + (2..MAX_NAME_TRIES).map { "$stem-$it.mht" }) { sink ->
                    var index = 0
                    while (index < bytes.size) {
                        val count = minOf(WRITE_SLICE_BYTES, bytes.size - index)
                        sink.write(bytes, index, count)
                        index += count
                    }
                }
                val entry = readEntry(relativePath) ?: FutaberMhtEntry(
                    fileName = relativePath.substringAfterLast('/'), relativePath = relativePath, sizeBytes = bytes.size.toLong(),
                    title = thread.title, boardName = thread.boardName.orEmpty(), boardKey = thread.boardKey, boardUrl = thread.boardUrl,
                    threadId = thread.threadId, savedAtMillis = nowMillis, postCount = thread.page.posts.size,
                    withFullImages = false, version = versionOf(relativePath, bytes.size.toLong(), 0L), headerRead = false
                )
                FutaberMhtImported(entry, isCutShort = !document.isComplete)
                }
            }
        }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    @com.valoser.futacha.shared.util.OutlivesTheScreen
    suspend fun delete(entry: FutaberMhtEntry): Result<Unit> = runCatchingMht {
        // Once asked, the removal and what follows it run to their end: a cancel during it would leave the pictures of a
        // file that is gone. A picture folder left behind does not make the delete a failure.
        afterCommit {
            // In turn with the saves and the files taken in, and only the file that was chosen: a save made since the
            // list was read put another file under this name, which nobody asked to remove.
            mhtNameLock.inTurn {
                val there = entryOf(entry.relativePath)
                if (there != null && there.version != entry.version) throw FutaberMhtFormatException(FUTABER_MHT_REPLACED_MESSAGE)
                fileSystem.delete(entry.relativePath).getOrThrow()
            }
            afterCommitStep { clearCaches(entry.fileName) }
        }
    }

    /** The absolute path, for the share sheet. */
    fun absolutePath(entry: FutaberMhtEntry): String = fileSystem.resolveAbsolutePath(entry.relativePath)

    // -----------------------------------------------------------------------------------------------
    // Opening
    // -----------------------------------------------------------------------------------------------

    /**
     * Reads the file, writes the pictures its posts use to a folder, and points the posts' pictures at those copies. The
     * file is taken apart off the main thread, and the result keeps no picture bytes.
     *
     * The folder is a cache of the viewer that is kept for a few files only. [keepForTab] writes to the folder of the
     * pictures that a tab of としあき(仮) refers to instead, which a newer file does not push out so soon.
     *
     * Only the pictures of the file itself, and the addresses of the official board hosts, are shown: the addresses of
     * other hosts are dropped, so opening a file never reaches out to wherever it says.
     */
    suspend fun open(entry: FutaberMhtEntry, keepForTab: Boolean = false): Result<FutaberMhtOpened> = runCatchingMht {
        if (!fileSystem.exists(entry.relativePath)) throw FutaberMhtFormatException("MHTファイルが見つかりません")
        // The size limit, the memory check (NotEnoughMemoryException with the message) and the IO thread are the
        // shared read's own; the open asks for nothing of them itself.
        val bytes = fileSystem.readBytesWithin(entry.relativePath, FUTABER_MHT_MAX_READ_BYTES).getOrElse { failure ->
            if (failure is com.valoser.futacha.shared.util.ReadLimitExceededException) throw FutaberMhtFormatException(FUTABER_MHT_TOO_LARGE_MESSAGE)
            throw failure
        }
        withContext(AppDispatchers.parsing) { openBytes(entry, bytes, keepForTab) }
    }

    private suspend fun openBytes(entry: FutaberMhtEntry, bytes: ByteArray, keepForTab: Boolean): FutaberMhtOpened {
        val thread = FutaberMhtThreadReader.read(FutaberMhtReader.parse(bytes))
        val root = if (keepForTab) FUTABER_MHT_TAB_MEDIA_DIRECTORY else FUTABER_MHT_CACHE_DIRECTORY
        val fingerprint = extractionFingerprint(bytes)
        // Named by the file's content too: a save that replaces the file, or another file taken in later under the same
        // name, writes a folder of its own, not over the pictures a screen or a tab still shows.
        val stem = entry.fileName.removeSuffix(".mht") + "-" + fingerprint.replace(':', '-')
        val folder = "$root/$stem"
        val used = LinkedHashSet<String>()
        thread.page.posts.forEach { post ->
            post.imageUrl?.let(used::add)
            post.thumbnailUrl?.let(used::add)
            post.attachments.forEach { file -> used += file.url; file.thumbnailUrl?.let(used::add) }
        }
        val local = HashMap<String, String>()
        // One file's folder is written by one open at a time (audit 14): two opens of the same file (the viewer twice, or
        // a tab and the viewer) used to delete each other's pictures while one was still showing them. A folder that
        // already holds this very file's pictures is used as it is instead of being emptied and written again.
        // The turn is the whole root's, and the trim of older folders is part of it: with a turn
        // per folder, an open of another file could trim away a folder that was being written or had just been written
        // and was not in the list of recent files yet, and two trims could lose each other's update of that list.
        val folders = if (keepForTab) mhtTabFolders else mhtViewFolders
        folders.inTurn {
            val marker = "$folder/$EXTRACTED_MARKER"
            val reusable = fileSystem.exists(marker) &&
                fileSystem.readStringWithin(marker, com.valoser.futacha.shared.util.SMALL_STATE_FILE_MAX_BYTES).getOrNull() == fingerprint
            try {
                if (!reusable) {
                    // Not removed: stopped here. A picture already in the folder is shown without decoding, so an old
                    // file's picture left behind would be shown for this file.
                    if (fileSystem.exists(folder)) fileSystem.deleteRecursively(folder).getOrThrow()
                    fileSystem.createDirectory(folder).getOrThrow()
                }
                var index = 0
                for (address in used) {
                    currentCoroutineContext().ensureActive()
                    val part = thread.pictures[address] ?: continue
                    val path = "$folder/${index++}.${extensionOf(part.contentType)}"
                    // A picture already written for this very file is used as it is, without decoding it again.
                    if (!reusable || !fileSystem.exists(path)) {
                        // Each picture is decoded for its own write; one that is broken, or too big for the memory
                        // left, is only left out.
                        val body = decodedPictureOrNull(part) ?: continue
                        fileSystem.writeBytes(path, body).getOrThrow()
                    }
                    local[address] = fileSystem.resolveAbsolutePath(path)
                }
                // Written last: a folder without it (an open that stopped half way) is never reused.
                if (!reusable) fileSystem.writeString(marker, fingerprint).getOrThrow()
                // Deleted while it was being opened: the delete takes these pictures too (in its turn after this), so
                // the open says so instead of giving a page whose pictures go. A tab's pictures are its own and stay.
                if (!keepForTab && !fileSystem.exists(entry.relativePath)) {
                    throw FutaberMhtFormatException("MHTファイルが削除されたため、開けませんでした")
                }
            } catch (failure: Throwable) {
                // Only what this open wrote: a folder that was reused is being shown by the open before this one, and a
                // second open that is cancelled or fails must not take its pictures away (audit 14, the failure path).
                if (!reusable) {
                    cleanUpAfter(failure) { if (fileSystem.exists(folder)) fileSystem.deleteRecursively(folder) }
                }
                throw failure
            }
            trimRecent(root, stem, if (keepForTab) MAX_TAB_MEDIA_FOLDERS else MAX_VIEW_CACHE_FOLDERS, dropOrphans = !keepForTab)
        }
        val posts = thread.page.posts.map { post ->
            post.copy(
                imageUrl = shownAddress(post.imageUrl, local),
                thumbnailUrl = shownAddress(post.thumbnailUrl, local),
                attachments = post.attachments.mapNotNull { file ->
                    shownAddress(file.url, local)?.let { file.copy(url = it, thumbnailUrl = shownAddress(file.thumbnailUrl, local)) }
                }
            )
        }
        val page = thread.page.copy(posts = posts)
        return FutaberMhtOpened(thread.withoutPictures(page), page)
    }

    /** A picture's address as it is shown: the copy made from the file, else the address itself if it is a Futaba host's, else none. */
    private fun shownAddress(url: String?, local: Map<String, String>): String? = when {
        url == null -> null
        local.containsKey(url) -> local[url]
        isOfficialMediaUrl(url) -> url
        else -> null
    }

    /**
     * Remembers that [current] was opened last, and removes the pictures of the files that were opened before it beyond [keep]
     * files (and, with [dropOrphans], of files that no longer exist). A failure here never fails the open.
     *
     * Nothing is removed on a guess: when the list of the files opened last cannot be read, which folders are old is not
     * known and all stay (a tab's pictures may be the only ones left); a folder the list does not name (its open could
     * not write the list) counts as opened later than every one it names.
     */
    private suspend fun trimRecent(root: String, current: String, keep: Int, dropOrphans: Boolean) {
        try {
            val existing = if (fileSystem.exists(root)) {
                fileSystem.listFiles(root).map { it.substringAfterLast('/') }.filter { !it.startsWith(".") }
            } else emptyList()
            val list = "$root/$RECENT_FILE"
            val recent = if (fileSystem.exists(list)) {
                fileSystem.readStringWithin(list, com.valoser.futacha.shared.util.SMALL_STATE_FILE_MAX_BYTES).getOrThrow()
                    .lines().map { it.trim() }.filter { it.isNotEmpty() }
            } else emptyList()
            val unnamed = (existing - current - recent.toSet())
                .map { stem -> stem to (changedAtOrNull("$root/$stem/$EXTRACTED_MARKER") ?: 0L) }
                .sortedByDescending { it.second }.map { it.first }
            val keepSet = LinkedHashSet<String>()
            for (stem in listOf(current) + unnamed + recent) {
                if (keepSet.size >= keep) break
                if (stem !in existing) continue
                if (dropOrphans && stem != current && !fileSystem.exists("$FUTABER_MHT_DIRECTORY/${fileStemOf(stem)}.mht")) continue
                keepSet += stem
            }
            existing.filter { it !in keepSet }.forEach { stem -> fileSystem.deleteRecursively("$root/$stem") }
            fileSystem.writeString(list, keepSet.joinToString("\n")).getOrThrow()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The pictures stay a little longer; the next open tries again.
        }
    }

    /**
     * The viewer's pictures of every file that had this name (not the tab's), in the folder now used and in the one used
     * before. In turn with the opens: one of this file that is writing its pictures ends first, and finds its
     * file gone.
     */
    private suspend fun clearCaches(fileName: String) {
        val stem = fileName.removeSuffix(".mht")
        mhtViewFolders.inTurn {
            fileSystem.listFilesOrNothing(FUTABER_MHT_CACHE_DIRECTORY).map { it.trimEnd('/').substringAfterLast('/') }
                .filter { !it.startsWith(".") && fileStemOf(it) == stem }
                .forEach { fileSystem.deleteRecursively("$FUTABER_MHT_CACHE_DIRECTORY/$it").getOrThrow() }
            val legacy = "$LEGACY_CACHE_DIRECTORY/$stem"
            if (fileSystem.exists(legacy)) fileSystem.deleteRecursively(legacy).getOrThrow()
        }
    }

    /** The name (without `.mht`) of the file whose pictures the folder [stem] holds; earlier versions named a folder by it alone. */
    private fun fileStemOf(stem: String): String = stem.replace(FINGERPRINT_IN_A_NAME, "")

    // -----------------------------------------------------------------------------------------------
    // Names and helpers
    // -----------------------------------------------------------------------------------------------

    /**
     * The name a thread's file is saved under. A file saved before the host was part of the name keeps its name when it is
     * of the same board (so saving again replaces it instead of adding a second file); another board's file of that
     * name is not touched. An earlier file is replaced only by one proven to hold all it holds ([holdsAllOf]); one that
     * holds more (a post, a text or a picture gone from the board since, or the full pictures when only the thumbnails
     * are saved now) is kept: the new file goes beside it.
     */
    private suspend fun chooseFileName(boardUrl: String, threadId: String, held: MhtHeld): MhtTarget {
        val current = fileNameFor(boardUrl, threadId)
        val legacy = legacyFileNameFor(boardUrl, threadId)
        // A file is replaced only when its own header says it is this thread of this board: a file taken in from outside
        // under this name, or one that cannot be read, is another file and is kept (it used to be written over).
        suspend fun isThisThread(name: String): Boolean {
            val entry = readEntry("$FUTABER_MHT_DIRECTORY/$name") ?: return false
            return entry.threadId == threadId && entry.boardUrl?.let { normalizeBoardUrl(it) } == normalizeBoardUrl(boardUrl)
        }
        val stem = current.removeSuffix(".mht")
        val candidates = buildList {
            add(current)
            if (legacy != current) add(legacy)
            // Where an earlier save of this thread went when its name was taken by another file.
            for (n in 2..MAX_NAME_TRIES) add("$stem-$n.mht")
        }
        for (name in candidates) {
            if (fileSystem.exists("$FUTABER_MHT_DIRECTORY/$name") && isThisThread(name) && holdsAllOf(name, held)) return MhtTarget.Replace(name)
        }
        // No earlier file of this thread: a new one, under the first name that is free when it is whole (a legacy
        // name is never taken anew). A name a lookup wrongly called free is refused by the rename, not written over.
        return MhtTarget.New(stem, candidates.filter { it != legacy })
    }

    /**
     * Whether the new file holds every post (its text, its facts, its files) and every picture of the earlier file [name],
     * told from what that file really holds, not from what its header says; false when any of it cannot be told (a file cut
     * short, a page not understood in full, not enough memory). A file with nothing of its own is what may be replaced.
     *
     * The earlier file goes by in pieces first, then its page alone is read into one array of its size: never its pictures.
     */
    private suspend fun holdsAllOf(name: String, held: MhtHeld): Boolean {
        val path = "$FUTABER_MHT_DIRECTORY/$name"
        val new = held.contents ?: return false
        return runSuspendCatchingPreservingCancellation {
            val earlier = scanContents(path) ?: return@runSuspendCatchingPreservingCancellation false
            if (earlier.parts.any { (address, digest) -> new.parts[address] != digest }) return@runSuspendCatchingPreservingCancellation false
            val posts = wholePosts(path, earlier.pageEnd) ?: return@runSuspendCatchingPreservingCancellation false
            everyMhtPostIsIn(held.posts, posts)
        }.getOrElse { failure ->
            com.valoser.futacha.shared.util.Logger.w("FutaberMhtLibrary", "An earlier file could not be compared and is kept: ${failure.message}")
            false
        }
    }

    private suspend fun scanContents(path: String): MhtContents? = fileSystem.readByteStream(path) { source ->
        val scan = MhtContentScan()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = source.readSome(buffer)
            if (count < 0) break
            scan.take(buffer, 0, count)
        }
        scan.finish()
    }.getOrThrow()

    /** The posts of the page in the first [pageEnd] bytes of the file, or null when any of them could not be read whole. */
    private suspend fun wholePosts(path: String, pageEnd: Long): List<Post>? {
        if (pageEnd > FUTABER_MHT_MAX_PAGE_SOURCE_BYTES + 2L * FUTABER_MHT_MAX_MESSAGE_HEADER_BYTES) return null
        com.valoser.futacha.shared.util.HeapHeadroom.require(pageEnd)
        val bytes = fileSystem.readByteStream(path) { source ->
            val out = ByteArray(pageEnd.toInt())
            var at = 0
            while (at < out.size) {
                val count = source.readSome(out, at, out.size - at)
                if (count < 0) break
                at += count
            }
            out.takeIf { at == it.size }
        }.getOrThrow() ?: return null
        val html = FutaberMhtReader.parse(bytes).htmlPart?.text() ?: return null
        if (!FutaberMhtThreadHtml.isOurs(html)) return null
        var whole = true
        val context = currentCoroutineContext()
        val posts = FutaberMhtThreadHtml.parse(html, onLeftOut = { whole = false }, ensureActive = { context.ensureActive() })
        return posts.takeIf { whole && it.isNotEmpty() }
    }

    companion object {
        /** `may_2chan_net-27-324989.mht`: the board's whole host and path, then the thread. Two boards never share a name. */
        fun fileNameFor(board: BoardSummary, threadId: String): String = fileNameFor(board.url, threadId)

        fun fileNameFor(boardUrl: String, threadId: String): String {
            val address = boardUrl.substringBefore('?').substringAfter("://", boardUrl).trimEnd('/')
            val host = address.substringBefore('/').substringAfterLast('@').lowercase()
            val path = address.substringAfter('/', "").substringBefore('/')
            val board = sanitize(listOf(host, path).filter { it.isNotBlank() }.joinToString("-")).cutText(60)
            return board + "-" + sanitize(threadId).cutText(24) + ".mht"
        }

        /** The name before the whole host was used (`may-27-324989.mht`): files saved so are still listed, opened and deleted. */
        fun legacyFileNameFor(boardUrl: String, threadId: String): String {
            val address = boardUrl.substringAfter("://", boardUrl).trimEnd('/')
            val host = address.substringBefore('/').substringBefore('.')
            val path = address.substringAfter('/', "").substringBefore('/')
            return sanitize(listOf(host, path, threadId).filter { it.isNotBlank() }.joinToString("-")) + ".mht"
        }

        private fun normalizeBoardUrl(url: String): String = url.trim().substringAfter("://").trimEnd('/').lowercase()

        internal fun sanitize(text: String): String =
            text.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("").cutText(80).atMostUtf8Bytes(MAX_STEM_BYTES).ifEmpty { "thread" }

        /** True for an address of the Futaba hosts (a picture there may be shown); false for any other host or a local path. */
        internal fun isOfficialMediaUrl(url: String): Boolean = canonicalizeBoardUrl(url) != null

        /**
         * The most a picture may have in raw bytes so that its base64 text (with line breaks) fits in [room] bytes of the
         * file: 57 bytes become 78 bytes of text per line. Zero when nothing fits.
         */
        internal fun maxRawBytesFor(room: Long): Long = if (room <= 0L) 0L else room / 78L * 57L

        /** The addresses to fetch: every thumbnail, and every full-size picture when asked for; no address twice. */
        internal fun pictureAddresses(posts: List<Post>, fullImages: Boolean): List<String> {
            val seen = LinkedHashSet<String>()
            fun add(address: String?) { address?.takeIf { it.isNotBlank() }?.let(seen::add) }
            posts.forEach { post -> add(post.thumbnailUrl); post.attachments.forEach { add(it.thumbnailUrl) } }
            if (fullImages) posts.forEach { post -> add(post.imageUrl); post.attachments.forEach { add(it.url) } }
            return seen.toList()
        }

        internal fun mimeOf(address: String, bytes: ByteArray): String {
            if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return "image/jpeg"
            if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte()) return "image/png"
            if (bytes.size >= 4 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) return "image/gif"
            if (bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte()) return "image/webp"
            return when (address.substringBefore('?').substringAfterLast('.', "").lowercase()) {
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "mp4" -> "video/mp4"
                "webm" -> "video/webm"
                else -> "image/jpeg"
            }
        }

        internal fun extensionOf(contentType: String): String = when (contentType.substringBefore(';').trim().lowercase()) {
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/bmp" -> "bmp"
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            else -> "jpg"
        }

        /** `Tue, 06 Oct 2026 11:04:00 +0000`. */
        internal fun rfc1123(epochMillis: Long): String {
            val time = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.UTC)
            val day = when (time.dayOfWeek) {
                DayOfWeek.MONDAY -> "Mon"; DayOfWeek.TUESDAY -> "Tue"; DayOfWeek.WEDNESDAY -> "Wed"; DayOfWeek.THURSDAY -> "Thu"
                DayOfWeek.FRIDAY -> "Fri"; DayOfWeek.SATURDAY -> "Sat"; else -> "Sun"
            }
            val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
            fun two(n: Int) = n.toString().padStart(2, '0')
            return "$day, ${two(time.day)} ${months[time.month.number - 1]} ${time.year} " +
                "${two(time.hour)}:${two(time.minute)}:${two(time.second)} +0000"
        }
    }
}

/** A buffer that grows; the common library has no byte-array output stream. */
internal class GrowableBytes(initialCapacity: Int = 8 * 1024) {
    private var data = ByteArray(initialCapacity.coerceAtLeast(16))
    var size = 0
        private set

    fun append(source: ByteArray, count: Int, from: Int = 0) {
        if (size + count > data.size) data = data.copyOf(maxOf(data.size * 2, size + count))
        source.copyInto(data, size, from, from + count)
        size += count
    }

    /** The first [count] bytes of [other]. */
    fun appendFrom(other: GrowableBytes, count: Int) = append(other.data, count)

    operator fun get(index: Int): Byte = data[index]

    fun toByteArray(): ByteArray = data.copyOf(size)

    fun clear() { size = 0 }

    /** Where the first empty line is (the end of the header block), or -1. */
    fun indexOfBlankLine(): Int {
        var i = 0
        while (i < size - 1) {
            if (data[i] == '\n'.code.toByte()) {
                if (data[i + 1] == '\n'.code.toByte()) return i + 1
                if (i + 2 < size && data[i + 1] == '\r'.code.toByte() && data[i + 2] == '\n'.code.toByte()) return i + 2
            }
            i++
        }
        return -1
    }
}

/**
 * The result of an MHT operation: failures become a message for the person, including running out of memory (an Error, which
 * `catch (Exception)` lets through and would end the app). Cancellation and every other Error pass on unchanged. This is
 * kept to the top of each operation; it is not a general net.
 */
private inline fun <T> runCatchingMht(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    } catch (error: Throwable) {
        if (error.isMemoryExhaustion()) Result.failure(FutaberMhtFormatException(MEMORY_MESSAGE)) else throw error
    }
