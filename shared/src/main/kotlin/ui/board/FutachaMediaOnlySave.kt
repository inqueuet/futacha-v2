package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.toCompatPostSnapshot
import com.valoser.futacha.shared.model.SavePhase
import com.valoser.futacha.shared.model.SaveProgress
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.service.ImageZipSaveService
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.service.SingleMediaSaveService
import com.valoser.futacha.shared.service.MediaSaveDestinationException
import com.valoser.futacha.shared.repository.buildCompatManualImageFolderName
import com.valoser.futacha.shared.service.runProtectedThreadSave
import com.valoser.futacha.shared.ui.toshiaki.toshiakiBatchMediaUrls
import com.valoser.futacha.shared.ui.toshiaki.toshiakiBatchOutputFileNames
import com.valoser.futacha.shared.ui.toshiaki.toshiakiBatchOutputStems
import com.valoser.futacha.shared.ui.toshiaki.manualSaveDestinationLabel
import com.valoser.futacha.shared.ui.toshiaki.toCompatUserMessage
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.MEDIA_BATCH_CONCURRENCY
import com.valoser.futacha.shared.util.mapFolderSaveBounded
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/** 「メディアのみ」の保存形式（としあき(仮)の「画像をZIPで保存」「画像をフォルダに保存」と同じ処理）。 */
internal enum class FutachaMediaOnlySaveKind(val label: String) {
    ZIP("メディアのみ（ZIP）"), FOLDER("メディアのみ（フォルダ）")
}

/** The posts of [page] as the media list reads them. */
private fun futachaMediaPosts(page: ThreadPage): List<ClassicPostSnapshot> =
    page.posts.mapIndexed { index, post -> post.toCompatPostSnapshot(index) }

/** Same media list as としあき(仮): the original file (or the thumbnail) of every post, de-duplicated. */
internal fun futachaMediaOnlyUrls(page: ThreadPage, includeNewsImages: Boolean = false): List<String> =
    toshiakiBatchMediaUrls(futachaMediaPosts(page), includeNewsImages)

/** What a media-only save says, and the media that failed (R-1c: listed, and offered to 「失敗分を再試行」). */
internal data class FutachaMediaOnlySaveOutcome(
    val message: String,
    val end: com.valoser.futacha.shared.service.ProtectedSaveEnd,
    val failedUrls: List<String> = emptyList()
)

/**
 * Saves only the media of [page]. The calls and the output names are the ones
 * としあき(仮) uses for save_images_zip / save_images_folder; the returned text is
 * the completion or failure message.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun runFutachaMediaOnlySave(
    kind: FutachaMediaOnlySaveKind,
    page: ThreadPage,
    boardKey: String,
    boardName: String,
    title: String,
    location: SaveLocation?,
    httpClient: FutachaHttp,
    fileSystem: FileSystem,
    progress: MutableStateFlow<SaveProgress?>,
    /** The media saved so far, for the cancellation message (L74). */
    onSaved: (Int) -> Unit = {},
    includeNewsImages: Boolean = false,
    /** R-1c: a retry saves only these (the failed media of an earlier save); null saves all media. */
    onlyUrls: List<String>? = null,
    /** R-1c: the retry number; a ZIP retry gets its own file so it never replaces the first archive. */
    retryAttempt: Int? = null,
    /**
     * The outcome of a ZIP that took its name, told before a cancel can end the call: a cancel after it says this
     * (saved), not "cancelled".
     */
    whenZipWritten: (FutachaMediaOnlySaveOutcome) -> Unit,
): FutachaMediaOnlySaveOutcome = when (val ran = runProtectedThreadSave(title, progress, ended = { it.end }) {
    val allUrls = futachaMediaOnlyUrls(page, includeNewsImages)
    val postOf = compatMediaPostLabels(futachaMediaPosts(page))
    val urls = onlyUrls?.filter { it in allUrls } ?: allUrls
    progress.value = SaveProgress(phase = SavePhase.DOWNLOADING, current = 0, total = urls.size,
        currentItem = "しばらくお待ち下さい")
    when (kind) {
        FutachaMediaOnlySaveKind.ZIP -> ImageZipSaveService(httpClient, fileSystem).save(
            mediaUrls = urls,
            boardId = boardKey,
            threadId = page.threadId,
            baseSaveLocation = location,
            baseDirectory = MANUAL_SAVE_DIRECTORY,
            useResponseMediaType = includeNewsImages,
            fileNameSuffix = retryAttempt?.let { "retry$it" },
            onProgress = { current, total, item, itemBytes, itemTotalBytes ->
                progress.value = SaveProgress(phase = SavePhase.DOWNLOADING, current = current, total = total,
                    currentItem = item, currentItemBytes = itemBytes, currentItemTotalBytes = itemTotalBytes)
            },
            whenWritten = { saved -> whenZipWritten(futachaZipSavedOutcome(saved, postOf, fileSystem, location)) }
        ).fold(
            onSuccess = { saved -> futachaZipSavedOutcome(saved, postOf, fileSystem, location) },
            // Nothing was saved (every download failed, or the archive could not be written): all may be retried.
            onFailure = { FutachaMediaOnlySaveOutcome(it.toCompatUserMessage("ZIPを保存できませんでした"), com.valoser.futacha.shared.service.ProtectedSaveEnd.NOT_SAVED, urls) }
        )
        FutachaMediaOnlySaveKind.FOLDER -> saveCompatMediaFolderDetailed(
            urls = urls,
            saver = SingleMediaSaveService(httpClient, fileSystem),
            boardKey = boardKey,
            threadId = page.threadId,
            boardName = boardName,
            title = title,
            postOf = postOf,
            location = location,
            fileSystem = fileSystem,
            onProgress = { progress.value = it },
            onSaved = onSaved,
            useResponseMediaType = includeNewsImages,
            nameSource = allUrls
        )
    }
}) {
    is com.valoser.futacha.shared.service.ProtectedThreadSave.Ran -> ran.answer
    is com.valoser.futacha.shared.service.ProtectedThreadSave.AnotherSaveRunning ->
        FutachaMediaOnlySaveOutcome(ran.message, com.valoser.futacha.shared.service.ProtectedSaveEnd.NOT_SAVED)
}

/** What a saved ZIP says: its name, the counts, the media that failed and where it went. */
private fun futachaZipSavedOutcome(saved: com.valoser.futacha.shared.service.ImageZipSaveResult, postOf: Map<String, String>, fileSystem: FileSystem,
    location: SaveLocation?): FutachaMediaOnlySaveOutcome = FutachaMediaOnlySaveOutcome(
    "${saved.fileName} を保存しました 成功${saved.savedItems}件 / 失敗${saved.failedItems}件" +
        compatFailedMediaListNote(saved.failedUrls, postOf) +
        "\n保存先: ${manualSaveDestinationLabel(fileSystem, location)}",
    com.valoser.futacha.shared.service.ProtectedSaveEnd.of(saved.savedItems, saved.failedItems),
    saved.failedUrls
)

/**
 * The media-only folder save of every mode (ふたちゃ, ふたばー風 and としあき(仮)): each file into one folder named
 * after the thread, up to MEDIA_BATCH_CONCURRENCY at once, inside one SAF save index. Returns the completion message; a save with no media
 * says so instead of 「成功0件 / 失敗0件」 (L74). [onSaved] reports the files saved so far, which a cancellation
 * tells.
 */
internal suspend fun saveCompatMediaFolder(
    urls: List<String>,
    saver: SingleMediaSaveService,
    boardKey: String,
    threadId: String,
    boardName: String,
    title: String,
    /** Which post each picture is of ([compatMediaPostLabels]), for the list of those that failed. */
    postOf: Map<String, String>,
    location: SaveLocation?,
    fileSystem: FileSystem,
    onProgress: (SaveProgress) -> Unit,
    onSaved: (Int) -> Unit = {},
    useResponseMediaType: Boolean = false
): String = saveCompatMediaFolderDetailed(urls, saver, boardKey, threadId, boardName, title, postOf, location, fileSystem,
    onProgress, onSaved, useResponseMediaType).message

/** [saveCompatMediaFolder] with the failed media kept (R-1c). [nameSource] fixes the file names, so a retry of a few
 * media lands on the same names as the first save did. */
internal suspend fun saveCompatMediaFolderDetailed(
    urls: List<String>,
    saver: SingleMediaSaveService,
    boardKey: String,
    threadId: String,
    boardName: String,
    title: String,
    /** Which post each picture is of ([compatMediaPostLabels]), for the list of those that failed. */
    postOf: Map<String, String>,
    location: SaveLocation?,
    fileSystem: FileSystem,
    onProgress: (SaveProgress) -> Unit,
    onSaved: (Int) -> Unit = {},
    useResponseMediaType: Boolean = false,
    nameSource: List<String> = urls
): FutachaMediaOnlySaveOutcome {
    if (urls.isEmpty()) return FutachaMediaOnlySaveOutcome(COMPAT_NO_MEDIA_TO_SAVE_MESSAGE, com.valoser.futacha.shared.service.ProtectedSaveEnd.NOT_SAVED)
    val outputNames = toshiakiBatchOutputFileNames(nameSource)
    val responseStems = if (useResponseMediaType) toshiakiBatchOutputStems(nameSource + urls) else emptyMap()
    val imageFolder = buildCompatManualImageFolderName(boardName = boardName, title = title, threadId = threadId)
    val success = java.util.concurrent.atomic.AtomicInteger(0)
    val done = java.util.concurrent.atomic.AtomicInteger(0)
    onProgress(SaveProgress(phase = SavePhase.DOWNLOADING, current = 0, total = urls.size, currentItem = "しばらくお待ち下さい"))
    // Keep Android SAF folder lookups shared for the entire save; up to MEDIA_BATCH_CONCURRENCY files at once (R-1a).
    val results = withContext(fileSystem.saveBatchContext()) {
        urls.mapFolderSaveBounded(MEDIA_BATCH_CONCURRENCY, succeeded = { it.isSuccess }) { _, url ->
            val item = url.substringBefore('?').substringAfterLast('/')
            onProgress(SaveProgress(phase = SavePhase.DOWNLOADING, current = done.get(), total = urls.size, currentItem = item))
            saver.saveMedia(
                url, boardKey, threadId,
                baseSaveLocation = location,
                baseDirectory = MANUAL_SAVE_DIRECTORY,
                storageDirectoryOverride = imageFolder,
                useTypeSubdirectory = false,
                outputFileNameOverride = outputNames[url],
                responseMediaFileName = if (useResponseMediaType) ({ extension -> "${responseStems.getValue(url)}.$extension" }) else null,
                lockPerFile = true,
                skipIfAlreadySaved = true,
                // Counted as the file takes its name: a cancel just after still counts it (the cancel message says it).
                whenWritten = { onSaved(success.incrementAndGet()) },
                onProgress = { itemBytes, itemTotalBytes ->
                    onProgress(SaveProgress(phase = SavePhase.DOWNLOADING, current = done.get(), total = urls.size,
                        currentItem = item, currentItemBytes = itemBytes, currentItemTotalBytes = itemTotalBytes))
                }
            ).also { result ->
                done.incrementAndGet()
                // A file already there was not written now, so no notice counted it.
                result.fold({ if (it.alreadySaved) onSaved(success.incrementAndGet()) }, { if (it is MediaSaveDestinationException) throw it })
            }
        }
    }
    val failure = results.count { it.isFailure }
    val skipped = results.count { it.getOrNull()?.alreadySaved == true }
    val failedUrls = urls.filterIndexed { index, _ -> results[index].isFailure }
    return FutachaMediaOnlySaveOutcome(
        "メディアを保存しました 成功${success.get()}件 / 失敗${failure}件" + compatAlreadySavedNote(skipped) +
            compatFailedMediaListNote(failedUrls, postOf) +
            "\n保存先: ${manualSaveDestinationLabel(fileSystem, location)}/$imageFolder",
        com.valoser.futacha.shared.service.ProtectedSaveEnd.of(success.get(), failure),
        failedUrls
    )
}

/** R-1b: how many files of a folder save were already there and not downloaded again; empty when none. */
internal fun compatAlreadySavedNote(skipped: Int): String = if (skipped > 0) "（保存済み${skipped}件は飛ばしました）" else ""

/**
 * Which post of [posts] each picture is of: 「No.123（レス5）」 to look for and to jump to, or 「レス5」 where the site's
 * numbers are no numbers (あいもげ). A picture in two posts is told as the first one's.
 */
internal fun compatMediaPostLabels(posts: List<ClassicPostSnapshot>): Map<String, String> = buildMap {
    posts.forEach { post ->
        val place = if (post.position == 0) "スレ本文" else "レス${post.position}"
        val label = if (post.postNo.isNotEmpty() && post.postNo.all(Char::isDigit)) "No.${post.postNo}（$place）" else place
        (listOfNotNull(post.imageUrl, post.thumbnailUrl) + post.attachments.map { it.url }).forEach { url ->
            if (url !in this) put(url, label)
        }
    }
}

/**
 * R-1c: the media that failed, a few at most, for the result message: each with the post it is of ([postOf]) and its file
 * name; empty when none failed.
 */
internal fun compatFailedMediaListNote(failedUrls: List<String>, postOf: Map<String, String>, limit: Int = COMPAT_FAILED_MEDIA_LIST_LIMIT): String {
    if (failedUrls.isEmpty()) return ""
    val names = failedUrls.map { url ->
        url.substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/').ifBlank { url }
            .let { name -> postOf[url]?.let { "$it $name" } ?: name }
    }
    return buildString {
        append("\n保存できなかったメディア:")
        names.take(limit).forEach { append("\n・").append(it) }
        if (names.size > limit) append("\nほか").append(names.size - limit).append("件")
    }
}

internal const val COMPAT_FAILED_MEDIA_LIST_LIMIT = 10

internal const val COMPAT_NO_MEDIA_TO_SAVE_MESSAGE = "保存するメディアがありません"
