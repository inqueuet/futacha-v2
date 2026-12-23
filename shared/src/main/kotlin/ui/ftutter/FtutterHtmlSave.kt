package com.valoser.futacha.shared.ui.ftutter

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.valoser.futacha.shared.util.decodeStored
import com.valoser.futacha.shared.util.readStringWithin
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repository.ThreadStorageLockRegistry
import com.valoser.futacha.shared.repository.buildThreadStorageLockKey
import com.valoser.futacha.shared.service.*
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.FutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.SaveProgressDialog
import com.valoser.futacha.shared.ui.board.isSaveProgressCompleted
import com.valoser.futacha.shared.ui.toshiaki.*
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import com.valoser.futacha.shared.util.MANUAL_SAVE_DIRECTORY
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys

internal data class FtutterHtmlOptions(val thumbnails: Boolean = true, val files: Boolean = true,
    val apu: Boolean = true, val zip: Boolean = true)
internal fun parseFtutterHtmlOptions(p: Map<String, String>) = FtutterHtmlOptions(
    p.ftutterBool(FtutterKeys.SAVE_HTML_THUMB, true), p.ftutterBool(FtutterKeys.SAVE_HTML_FILE, true),
    p.ftutterBool(FtutterKeys.SAVE_HTML_APU, true), p.ftutterBool(FtutterKeys.SAVE_HTML_ZIP, true))

/**
 * The page's posts with only what [options] asks to be saved: the 2nd and later files of an あいもげ post follow the same
 * choice as the first. With thumbnails alone, their addresses stay and [ftutterHtmlLimits] leaves their originals out.
 */
internal fun ftutterHtmlPosts(page: ThreadPage, options: FtutterHtmlOptions) = page.posts.map { post ->
    post.copy(
        thumbnailUrl = post.thumbnailUrl.takeIf { options.thumbnails },
        imageUrl = post.imageUrl.takeIf { options.files },
        attachments = when {
            options.files || options.thumbnails ->
                post.attachments.map { it.copy(thumbnailUrl = it.thumbnailUrl.takeIf { options.thumbnails }) }
            else -> post.attachments.take(1)
        }
    )
}

internal fun ftutterHtmlLimits(options: FtutterHtmlOptions) = ThreadSaveLimits(downloadExtraOriginals = options.files)

/** Backend completion precedes indexing and ZIP creation; the whole job is still cancellable. */
internal fun ftutterHtmlActiveSaveProgress(progress: SaveProgress?, zipBuilding: Boolean): SaveProgress? = when {
    zipBuilding -> SaveProgress(SavePhase.FINALIZING, 0, 1, "ZIPを作成しています")
    isSaveProgressCompleted(progress) -> progress?.copy(current = 0, total = 1, currentItem = "保存結果をまとめています")
    else -> progress
}

/**
 * The result of a save (L13). Once the HTML and its index entry are saved, a ZIP that fails or is cancelled no
 * longer replaces that result: it is added below it with a reason a person can act on, never a raw exception text.
 */
internal fun ftutterHtmlSaveResultMessage(completed: String?, zipPath: String?, failure: Throwable?, cancelled: Boolean): String = when {
    completed == null && cancelled -> "保存を中止しました"
    completed == null -> failure?.message ?: "保存できませんでした"
    // A ZIP that took its name before the cancel is saved, and said as saved.
    cancelled && zipPath == null -> "$completed\nZIPの作成を中止しました（HTMLは保存済みです）"
    failure != null -> "$completed\nZIPは作成できませんでした：${ftutterZipFailureReason(failure)}"
    else -> completed + (zipPath?.let { "\nZIP: $it" } ?: "")
}

internal fun ftutterZipFailureReason(failure: Throwable): String = when (failure) {
    is ThreadSaveAlreadyRunningException -> "別の保存を実行中です"
    is com.valoser.futacha.shared.service.MediaSaveDestinationException -> failure.message ?: "保存先を確認してください"
    // Our own checks (a file too large or a name that cannot go in a ZIP) carry their reason.
    is IllegalArgumentException -> failure.message?.takeIf { it.isNotBlank() && it != "Failed requirement." } ?: "保存先を確認してください"
    else -> "保存先を確認してください"
}

/** What the person should know of the page's HTML in a save that is otherwise complete; empty when it is the new one. */
internal fun ftutterHtmlOutcomeNote(html: ThreadSaveHtmlOutcome): String = when (html) {
    ThreadSaveHtmlOutcome.NotAsked, is ThreadSaveHtmlOutcome.Saved -> ""
    is ThreadSaveHtmlOutcome.ThreadGone ->
        if (html.earlierPath == null) "\nスレが落ちているため、元のHTMLは保存できませんでした。本文データは保存されています。"
        else "\nスレが落ちているため、HTMLは前に保存した時のものです。新しいレスは本文データにあります。"
    // With no earlier page either, the save's own message says that the HTML is missing.
    is ThreadSaveHtmlOutcome.Failed ->
        if (html.earlierPath == null) "" else "\nHTMLを取得できなかったため、HTMLは前に保存した時のものです。新しいレスは本文データにあります。"
}

/** The files a ZIP takes from a saved thread's folder, and the record as it goes in: it names only those. */
internal class FtutterZipContents(
    val metadata: SavedThreadMetadata,
    /** Path in the save's folder → name in the ZIP. */
    val files: Map<String, String>,
)

/**
 * Picks what [options] ask for out of the whole saved folder. The folder keeps what every earlier save fetched (an
 * original saved once stays); the ZIP holds this save's choice, so a file it leaves out is not named by its record
 * either. A page an earlier save left ([ThreadSaveHtmlOutcome.earlierPageKept]) goes in under a name that says so.
 */
internal fun ftutterZipContents(metadata: SavedThreadMetadata, options: FtutterHtmlOptions, saved: ThreadSaveFiles): FtutterZipContents {
    val files = linkedMapOf<String, String>()
    val page = metadata.rawHtmlPath
    val pageName = if (page != null && page == saved.html.earlierPageKept) page.removeSuffix(".htm") + "-earlier.htm" else page
    if (page != null && pageName != null) files[page] = pageName
    saved.mediaPaths.forEach { files[it] = it }
    fun original(path: String?) = path.takeIf { options.files || it in files }?.also { files[it] = it }
    fun thumbnail(path: String?) = path.takeIf { options.thumbnails || it in files }?.also { files[it] = it }
    val posts = metadata.posts.map { post ->
        post.copy(
            localImagePath = original(post.localImagePath),
            localVideoPath = original(post.localVideoPath),
            localThumbnailPath = thumbnail(post.localThumbnailPath),
            extraAttachments = post.extraAttachments.map {
                it.copy(localPath = original(it.localPath), localThumbnailPath = thumbnail(it.localThumbnailPath))
            }
        )
    }
    return FtutterZipContents(metadata.copy(rawHtmlPath = pageName, posts = posts), files)
}

private const val FTUTTER_ZIP_ENTRY_MAX_BYTES = 64L * 1024 * 1024
private const val FTUTTER_ZIP_METADATA_NAME = "metadata.json"

/**
 * Archives what this save asked for ([ftutterZipContents]) out of the thread's folder [id]; each media file is read
 * separately and the ZIP is streamed to storage. Runs under the folder's lock, so no deletion takes a file away half way
 * (it fails when the lock could not be had); a caller that made the save holds it from before the save on
 * ([ftutterSaveThreadAndZip]).
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun ftutterZipSavedThread(fs: FileSystem, base: SaveLocation, id: String,
    options: FtutterHtmlOptions, savedFiles: ThreadSaveFiles,
    /**
     * The path of the ZIP that took its name, told before a cancel can end the call (the way back from the save's
     * thread checks for one): a caller that would say "cancelled" says this instead (saved).
     */
    whenWritten: (String) -> Unit): String = withContext(fs.saveBatchContext()) {
    ThreadStorageLockRegistry.withFolderOfASave(buildThreadStorageLockKey(id, "", base), FTUTTER_FOLDER_WAIT_MILLIS) {
        val stored = fs.readStringWithin(base, "$id/$FTUTTER_ZIP_METADATA_NAME",
            com.valoser.futacha.shared.repository.MAX_SAVED_THREAD_METADATA_BYTES).getOrThrow()
        val metadata = FtutterSavedMetadataJson.decodeStored<SavedThreadMetadata>(stored)
        val contents = ftutterZipContents(metadata, options, savedFiles)
        val names = contents.files.values
        (names + contents.files.keys).forEach { path ->
            require(!path.startsWith('/') && path.split('/').none { it == ".." }) { "ZIPに含められないファイル名があります" }
        }
        // An earlier ZIP of this thread is replaced only by one that holds all it holds, and only once whole
        // ([writeZipKeepingEarlier]): a failed or stopped ZIP keeps the earlier one.
        fs.writeZipKeepingEarlier(base, id, writtenAnew = setOfNotNull(FTUTTER_ZIP_METADATA_NAME, contents.metadata.rawHtmlPath)) { zip ->
            // The stored text itself unless a file was left out.
            val record = (if (contents.metadata == metadata) stored
                else FtutterSavedMetadataJson.encodeToString(SavedThreadMetadata.serializer(), contents.metadata)).encodeToByteArray()
            var at = 0
            val _ = zip.writeEntry(FTUTTER_ZIP_METADATA_NAME, com.valoser.futacha.shared.repository.MAX_SAVED_THREAD_METADATA_BYTES,
                verify = { size, _ -> check(size == record.size.toLong()) { "ZIPに含めるファイルを最後まで読み込めませんでした" } }) { buffer ->
                if (at == record.size) -1 else minOf(buffer.size, record.size - at).also { record.copyInto(buffer, 0, at, at + it); at += it }
            }
            contents.files.forEach { (path, name) ->
                // A lookup that fails stops the ZIP: without the size, a file cut off on the way reads as a whole one.
                val expected = fs.getFileSize(base, "$id/$path")
                require(expected <= FTUTTER_ZIP_ENTRY_MAX_BYTES) { "ZIPに含めるファイルが大きすぎます" }
                check(expected > 0L) { "ZIPに含めるファイルがありません" }
                // Streamed (audit 25): a video is no longer read whole into memory before it is copied in pieces.
                val _ = fs.readByteStream(base, "$id/$path") { source ->
                    zip.writeEntry(name, FTUTTER_ZIP_ENTRY_MAX_BYTES,
                        verify = { size, _ -> check(size == expected) { "ZIPに含めるファイルを最後まで読み込めませんでした" } }
                    ) { buffer -> source.read(buffer, 0, buffer.size) }
                }.getOrThrow()
            }
        }.path.also(whenWritten)
    } ?: throw IllegalStateException(THREAD_SAVE_FOLDER_IN_USE_MESSAGE)
}

/** How long the save waits for a deletion (or another save) of the same folder before it says so. */
private const val FTUTTER_FOLDER_WAIT_MILLIS = 15_000L

/**
 * Saves the thread and then, when asked, its ZIP, as one use of the thread's folder: its lock is held from before the
 * first file to after the ZIP. Let go in between, a deletion from the list of saved threads took the files away while
 * the ZIP was reading them. [onSaved] tells the message of a finished save, [onZipping] that the ZIP begins, and
 * [onZipWritten] its path; each is told before a cancel can end the call.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun ftutterSaveThreadAndZip(saver: ThreadSaveService, fs: FileSystem, page: ThreadPage,
    boardKey: String, boardName: String, boardUrl: String, title: String, options: FtutterHtmlOptions, location: SaveLocation?,
    onSaved: (String) -> Unit, onZipping: () -> Unit, onZipWritten: (String) -> Unit): SavedThread {
    val storage = com.valoser.futacha.shared.ui.board.buildManualThreadSaveStorageOptions(fs, boardKey, page.threadId, location)
    val id = requireNotNull(storage.storageIdOverride)
    return ThreadStorageLockRegistry.withFolderOfASave(
        buildThreadStorageLockKey(id, MANUAL_SAVE_DIRECTORY, location), FTUTTER_FOLDER_WAIT_MILLIS
    ) {
        var files = ThreadSaveFiles(emptySet(), ThreadSaveHtmlOutcome.NotAsked)
        var told = false
        suspend fun tell(saved: SavedThread) {
            if (told) return
            onSaved(completeCompatThreadSave(saved, fs, location) + ftutterHtmlOutcomeNote(files.html))
            told = true
        }
        val saved = saver.saveThread(page.threadId, boardKey, boardName, boardUrl, title,
            page.expiresAtLabel, ftutterHtmlPosts(page, options), page.isTruncated, page.truncationReason,
            baseSaveLocation = location, baseDirectory = MANUAL_SAVE_DIRECTORY, writeMetadata = true,
            rawHtmlOptions = RawHtmlSaveOptions(enable = true, stripExternalResources = true),
            limits = ftutterHtmlLimits(options),
            additionalMediaUrls = if (options.apu) page.posts.flatMap { ftutterApuImages(it.messageHtml) }.distinct() else emptyList(),
            storageOptions = storage,
            onFilesSaved = { files = it },
            // Indexed where no cancel cuts it short: a save cancelled after its record was written
            // says it saved (the cancel message reads what [onSaved] told).
            whenWritten = { tell(it) }).getOrThrow()
        tell(saved)
        if (options.zip) {
            onZipping()
            val _ = ftutterZipSavedThread(fs, location ?: SaveLocation.Path(MANUAL_SAVE_DIRECTORY), id, options, files, whenWritten = onZipWritten)
        }
        saved
    } ?: throw IllegalStateException(THREAD_SAVE_FOLDER_IN_USE_MESSAGE)
}

@Composable
internal fun FtutterHtmlSaveDialog(features: FutachaSharedFeatures, page: ThreadPage,
    boardKey: String, boardName: String, boardUrl: String, title: String,
    preferences: Map<String, String>, save: (String, String) -> Unit, onDismiss: () -> Unit) {
    val client = features.httpClient
    val fs = features.fileSystem
    if (client == null || fs == null) {
        FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss,
            text = { Text("保存機能を利用できません") }, confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }) }
        return
    }
    val saver = remember(client, fs) { ThreadSaveService(client, fs) }
    // Compose's UI dispatcher can pause while the Activity is stopped. Storage,
    // notification progress and cancellation cleanup must continue without frames.
    val scope = rememberCoroutineScope { AppDispatchers.io }
    // The save itself runs on lasting work: leaving the thread or switching the mode does not stop it half way.
    val lastingWork = com.valoser.futacha.shared.ui.rememberLastingWork()
    val zipBuilding = remember { MutableStateFlow(false) }
    val protectedProgress = remember(saver, scope) {
        combine(saver.saveProgress, zipBuilding, ::ftutterHtmlActiveSaveProgress)
            .stateIn(scope, SharingStarted.Eagerly, null)
    }
    val progress by protectedProgress.collectAsStateWithLifecycle()
    var options by remember { mutableStateOf(parseFtutterHtmlOptions(preferences)) }
    var job by remember { mutableStateOf<Job?>(null) }
    val messages = com.valoser.futacha.shared.ui.rememberScreenMessage()
    var message by messages.state
    val destination = rememberCompatManualSaveDestinationLauncher(features.store, features.preferences) {
        message = "保存先を記録できませんでした"
    }
    if (job == null && message == null) FutachaAppLockAwareWindow { AlertDialog(
        onDismissRequest = onDismiss, title = { Text("スレを保存") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                listOf("サムネイルを含める" to options.thumbnails, "元ファイルを含める" to options.files,
                    "あぷ小を含める" to options.apu, "ZIPで保存" to options.zip).forEachIndexed { index, (label, checked) ->
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked, { value ->
                            options = when (index) { 0 -> options.copy(thumbnails = value); 1 -> options.copy(files = value)
                                2 -> options.copy(apu = value); else -> options.copy(zip = value) }
                            save(listOf(FtutterKeys.SAVE_HTML_THUMB, FtutterKeys.SAVE_HTML_FILE,
                                FtutterKeys.SAVE_HTML_APU, FtutterKeys.SAVE_HTML_ZIP)[index], value.toString())
                        }); Text(label)
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = {
            destination { location ->
                // The marks go however the save ends, also when it was cancelled before it started.
                job = lastingWork.launchAlwaysCleaning(AppDispatchers.io, cleanUp = { ended ->
                    zipBuilding.value = false
                    if (job === ended) job = null
                }) {
                    var completed: String? = null
                    var zipPath: String? = null
                    try {
                        val ran = runProtectedThreadSave(title, protectedProgress, ended = { com.valoser.futacha.shared.service.ProtectedSaveEnd.of(it) }) {
                            ftutterSaveThreadAndZip(saver, fs, page, boardKey, boardName, boardUrl, title, options, location,
                                onSaved = { completed = it }, onZipping = { zipBuilding.value = true }, onZipWritten = { zipPath = it })
                        }
                        messages.tell(when (ran) {
                            is com.valoser.futacha.shared.service.ProtectedThreadSave.Ran -> ftutterHtmlSaveResultMessage(completed, zipPath, null, cancelled = false)
                            is com.valoser.futacha.shared.service.ProtectedThreadSave.AnotherSaveRunning -> ran.message
                        })
                    } catch (cancelled: CancellationException) {
                        // A ZIP that took its name before the cancel is said as saved ([zipPath] is set by its notice).
                        messages.tell(ftutterHtmlSaveResultMessage(completed, zipPath, null, cancelled = true)); throw cancelled
                    } catch (failure: Exception) { messages.tell(ftutterHtmlSaveResultMessage(completed, null, failure, cancelled = false)) }
                }
            }
        }) { Text("保存") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    ) }
    if (job != null) FutachaAppLockAwareWindow { SaveProgressDialog(progress, onDismissRequest = {}, onCancelRequest = { job?.cancel() }) }
    message?.let { FutachaAppLockAwareWindow { AlertDialog(onDismissRequest = onDismiss, text = { Text(it) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } }) } }
}

private val FtutterSavedMetadataJson = Json { ignoreUnknownKeys = true }
