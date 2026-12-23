package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.model.SaveLocation
import androidx.core.net.toUri
import android.content.Context
import android.os.Environment
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.ArrayDeque
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.cancellation.CancellationException


/**
 * Android版FileSystem実装
 */
@MustUseReturnValues
class AndroidFileSystem internal constructor(
    context: Context,
    /** The most one call into a chosen folder's provider is waited for (tests shorten it). */
    private val providerLimitMillis: Long,
) : FileSystem {
    constructor(context: Context) : this(context, SAF_WRITE_TIMEOUT_MILLIS)

    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext

    /** 12-S2: the application context, for the user's database the auto-save index lives in (SavedThreadIndexRouting). */
    internal val appContext: Context get() = context.applicationContext

    // FIX: 安全性チェックのための定数
    companion object {
        private const val ZERO_READ_BACKOFF_MILLIS = 25L
        private const val SAF_READ_IDLE_TIMEOUT_MILLIS = 15_000L
        private const val SAF_TREE_NAVIGATION_MAX_DEPTH = 32
        private const val SAF_TREE_DELETE_MAX_ITEMS = 10_000
        private const val SAF_TREE_DELETE_MAX_DURATION_MILLIS = 30_000L
        private const val FILE_TREE_DELETE_MAX_ITEMS = 10_000
        private const val FILE_TREE_DELETE_MAX_DURATION_MILLIS = 30_000L
        private const val SAF_WRITE_CHUNK_BYTES = 64 * 1024
        private const val SAF_WRITE_TIMEOUT_MILLIS = 30_000L
        private const val TEMP_CLEANUP_MAX_ENTRIES = 2_000
        private const val TEMP_CLEANUP_MAX_DURATION_MILLIS = 2_000L
    }

    private inline fun <T> runFsCatching(block: () -> T): Result<T> = com.valoser.futacha.shared.util.runFsCatching(block)

    private fun validatePath(path: String, paramName: String = "path") {
        if (paramName == "path") {
            validateFileSystemPath(path, paramName)
        } else {
            validateFileSystemRelativePath(path, paramName)
        }
    }

    private fun validateFileSize(size: Long, paramName: String = "file") = validateFileSystemSize(size, paramName)

    private suspend fun backoffAfterZeroRead() {
        coroutineContext.ensureActive()
        delay(ZERO_READ_BACKOFF_MILLIS)
    }

    // The limit is the call's own (see awaitSafProviderCallWithin): a stream it opened is never dropped by a timeout.
    private suspend fun <T> withSafWriteTimeout(block: suspend () -> T): T =
        awaitSafProviderCallWithin(providerLimitMillis, {
            SaveProviderTimeoutException(
                "保存先プロバイダの応答待ちがタイムアウトしました。保存先フォルダを選び直すか、別の保存先を試してください。"
            )
        }, block)

    /**
     * One call into a chosen folder's provider: every one goes through here, so none waits without a limit (a provider that
     * never answers held a read, a listing or a delete for ever). Inside a call that has its own limit it runs in place,
     * on that call's thread: one operation holds one place, and its limit is the whole operation's.
     */
    private suspend fun <T> providerCall(block: () -> T): T =
        if (insideSafProviderCall()) runInterruptible { block() } else withSafWriteTimeout { runInterruptible { block() } }

    /** Closes a stream this file system opened, interruptibly (see [keepOpened]). */
    private suspend fun closeOpened(stream: java.io.Closeable) = runInterruptible { stream.close() }

    override suspend fun createDirectory(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runFsCatching {
            validatePath(path, "path") // FIX: 入力検証
            val dir = File(resolveAbsolutePath(path))
            if (!dir.exists()) {
                if (!dir.mkdirs() && !dir.exists()) {
                    throw IllegalStateException("Failed to create directory: ${dir.absolutePath}")
                }
            }
        }
    }

    override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> = withContext(Dispatchers.IO) {
        runFsCatching {
            validatePath(path, "path") // FIX: 入力検証
            validateFileSize(bytes.size.toLong(), "bytes") // FIX: サイズ検証
            val file = File(resolveAbsolutePath(path))
            file.parentFile?.let { parent ->
                if (!parent.exists()) {
                    if (!parent.mkdirs() && !parent.exists()) {
                        throw IllegalStateException("Failed to create parent directory: ${parent.absolutePath}")
                    }
                }
            }

            // A hidden file beside the destination, synced, then renamed over it in one step (POSIX rename on one
            // filesystem): a crash while writing never leaves the destination cut. The one replacing write of the app's
            // own files (StoredFile.kt); no folder sync here, as before (many media files are written this way).
            when (val written = writeReplacing(file, syncFolder = false) { it.write(bytes) }) {
                StoredWrite.Written -> Unit
                is StoredWrite.Failed -> throw written.cause
            }
        }
    }

    override suspend fun appendBytes(path: String, bytes: ByteArray): Result<Unit> = withContext(Dispatchers.IO) {
        runFsCatching {
            validatePath(path, "path") // FIX: 入力検証
            validateFileSize(bytes.size.toLong(), "bytes") // FIX: サイズ検証
            val file = File(resolveAbsolutePath(path))
            file.parentFile?.let { parent ->
                if (!parent.exists()) {
                    if (!parent.mkdirs() && !parent.exists()) {
                        throw IllegalStateException("Failed to create parent directory: ${parent.absolutePath}")
                    }
                }
            }
            val existingSize = file.length()
            require(existingSize <= Long.MAX_VALUE - bytes.size.toLong()) { "file size overflow" }
            validateFileSize(existingSize + bytes.size.toLong(), "file")
            file.appendBytes(bytes)
        }
    }

    override suspend fun writeByteStream(
        path: String,
        block: suspend (FileWriteSink) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            validatePath(path, "path")
            val file = File(resolveAbsolutePath(path))
            file.parentFile?.let { parent ->
                if (!parent.exists()) {
                    if (!parent.mkdirs() && !parent.exists()) {
                        throw IllegalStateException("Failed to create parent directory: ${parent.absolutePath}")
                    }
                }
            }
            // A hard link taken over from another save generation (linkOrCopy) must not be
            // truncated in place, which would also damage the other generation (G4-6). If it cannot
            // be removed, the write stops here instead of truncating the shared contents (audit 15).
            java.nio.file.Files.deleteIfExists(file.toPath())
            FileOutputStream(file, false).use { output ->
                var totalWritten = 0L
                val sink = object : FileWriteSink {
                    override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                        coroutineContext.ensureActive()
                        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) {
                            "Invalid write range: offset=$offset length=$length size=${bytes.size}"
                        }
                        val nextTotal = totalWritten + length
                        validateFileSystemStreamSize(nextTotal, "file")
                        if (length > 0) {
                            runInterruptible {
                                output.write(bytes, offset, length)
                            }
                            totalWritten = nextTotal
                        }
                    }
                }
                block(sink)
                runInterruptible {
                    output.flush()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun writeString(path: String, content: String): Result<Unit> = withContext(Dispatchers.IO) { resultCatching {
        // FIX: 入力検証はwriteBytesで実行される
        // writeBytes uses atomic write, so we delegate to it
        writeBytes(path, content.toByteArray(Charsets.UTF_8))
    }}

    override suspend fun readBytes(path: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        try {
            validatePath(path, "path") // FIX: 入力検証
            val file = File(resolveAbsolutePath(path))
            val size = file.length()
            validateFileSize(size, "file") // FIX: 読み込み前にサイズチェック
            Result.success(readLocalFileBytes(file))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> =
        withContext(Dispatchers.IO) {
            runSuspendCatchingPreservingCancellation {
                validatePath(path, "path")
                if (path.startsWith("content://")) {
                    val opened = providerCall { context.contentResolver.openInputStream(path.toUri()) }
                        ?: error("保存元のファイルを開けませんでした")
                    return@runSuspendCatchingPreservingCancellation withProviderStream(opened) { input -> block(providerReadSource(input)) }
                }
                val input = keepOpened<java.io.InputStream>(::closeOpened) {
                    runInterruptible { keep(File(resolveAbsolutePath(path)).inputStream()) }
                } ?: error("保存元のファイルを開けませんでした")
                input.use {
                    block(object : FileReadSource {
                        override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                            coroutineContext.ensureActive()
                            require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
                            return runInterruptible { input.read(bytes, offset, length) }
                        }
                    })
                }
            }
        }

    /**
     * Reads of a provider's stream, each with the provider's limit. Each goes into an array of its own and is copied to the
     * caller's once answered: a read that gave up may answer later, and the caller's array may be in use again by then.
     */
    private fun providerReadSource(input: java.io.InputStream) = object : FileReadSource {
        override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            coroutineContext.ensureActive()
            require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
            if (length == 0) return 0
            val own = ByteArray(minOf(length, SAF_WRITE_CHUNK_BYTES))
            val read = withSafWriteTimeout { runInterruptible { input.read(own, 0, own.size) } }
            if (read > 0) own.copyInto(bytes, offset, 0, read)
            return read
        }
    }

    override suspend fun <T> readByteStream(
        base: SaveLocation,
        relativePath: String,
        block: suspend (FileReadSource) -> T
    ): Result<T> {
        // A file path for a folder location, a document URI for a picked tree: both are streamed by the reader above.
        val source = resolveSavedFile(base, relativePath).getOrElse { return Result.failure(it) }
        return readByteStream(source, block)
    }

    override suspend fun readString(path: String): Result<String> {
        return readBytes(path).mapCatching { bytes ->
            bytes.toString(Charsets.UTF_8)
        }
    }

    /**
     * Read while enforcing the size ceiling on every chunk. The preliminary
     * File.length() check alone has a TOCTOU window when another writer grows
     * the file during the read.
     */
    private suspend fun readLocalFileBytes(file: File): ByteArray {
        return file.inputStream().use { input ->
            val output = SizedByteOutput(file.length())
            val buffer = ByteArray(8192)
            var totalRead = 0L
            while (true) {
                coroutineContext.ensureActive()
                val read = runInterruptible { input.read(buffer) }
                if (read < 0) break
                if (read == 0) {
                    backoffAfterZeroRead()
                    continue
                }
                totalRead += read
                validateFileSize(totalRead, "file")
                output.write(buffer, 0, read)
            }
            output.bytes()
        }
    }

    @IgnorableReturnValue // clean-up; a delete that must happen reads its Result (getOrThrow)
    override suspend fun delete(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runFsCatching {
            validatePath(path, "path") // FIX: 入力検証
            val file = File(resolveAbsolutePath(path))
            if (!file.exists()) {
                return@runFsCatching Unit
            }
            if (!file.delete() && file.exists()) {
                throw IllegalStateException("Failed to delete: ${file.absolutePath}")
            }
            Unit
        }
    }

    @IgnorableReturnValue // clean-up; a delete that must happen reads its Result (getOrThrow)
    override suspend fun deleteRecursively(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            validatePath(path, "path") // FIX: 入力検証
            val file = File(resolveAbsolutePath(path))
            if (!file.exists() && !isSymbolicLink(file)) {
                return@withContext Result.success(Unit)
            }
            if (!deleteFileRecursivelyBounded(file) && file.exists()) {
                throw IllegalStateException("Failed to delete recursively: ${file.absolutePath}")
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun deleteFileRecursivelyBounded(root: File): Boolean {
        val deadlineMillis = SystemClock.elapsedRealtime() + FILE_TREE_DELETE_MAX_DURATION_MILLIS
        val stack = ArrayDeque<Pair<File, Boolean>>()
        stack.add(root to false)
        var count = 0
        while (!stack.isEmpty()) {
            coroutineContext.ensureActive()
            if (SystemClock.elapsedRealtime() > deadlineMillis) {
                throw IllegalStateException("Timed out while deleting file tree item: ${root.absolutePath}")
            }
            count += 1
            if (count > FILE_TREE_DELETE_MAX_ITEMS) {
                throw IllegalStateException("Too many files while deleting file tree item: ${root.absolutePath}")
            }
            val (file, visitedChildren) = stack.removeLast()
            val symbolicLink = isSymbolicLink(file)
            if (!file.exists() && !symbolicLink) continue
            if (symbolicLink) {
                if (
                    !runInterruptible { file.delete() } &&
                    (runInterruptible { file.exists() } || isSymbolicLink(file))
                ) {
                    return false
                }
                continue
            }
            if (file.isDirectory && !visitedChildren) {
                stack.add(file to true)
                val children = runInterruptible { file.listFiles() }.orEmpty()
                children.forEach { child ->
                    stack.add(child to false)
                }
                continue
            }
            if (!runInterruptible { file.delete() } && runInterruptible { file.exists() }) {
                return false
            }
        }
        return true
    }

    private fun isSymbolicLink(file: File): Boolean = runCatching {
        OsConstants.S_ISLNK(Os.lstat(file.absolutePath).st_mode)
    }.getOrDefault(false)

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) {
        val file = File(resolveAbsolutePath(path))
        file.exists()
    }

    override suspend fun getFileSize(path: String): Long = withContext(Dispatchers.IO) {
        val file = File(resolveAbsolutePath(path))
        if (file.exists()) file.length() else 0L
    }

    override suspend fun lastModifiedMillis(path: String): Long? = withContext(Dispatchers.IO) {
        File(resolveAbsolutePath(path)).takeIf { it.isFile }?.lastModified()?.takeIf { it > 0L }
    }

    override suspend fun listFiles(directory: String): List<String> = withContext(Dispatchers.IO) {
        val dir = File(resolveAbsolutePath(directory))
        val names = dir.list()
        when {
            names != null -> names.toList()
            // A folder that is there but cannot be listed is a failed lookup, not an empty folder.
            dir.isDirectory -> throw java.io.IOException("Could not list $directory")
            else -> emptyList()
        }
    }

    override fun getAppDataDirectory(): String {
        // Modern Android uses app-scoped external storage by default to avoid scoped-storage write failures.
        return if (isExternalStorageWritable()) {
            getPublicDocumentsDirectory()
        } else {
            // フォールバック: 内部ストレージ
            context.filesDir.absolutePath
        }
    }

    override fun resolveAbsolutePath(relativePath: String): String {
        return resolveAndroidAbsolutePath(
            relativePath = relativePath,
            appDataDirectory = ::getAppDataDirectory,
            privateAppDataDirectory = ::getPrivateAppDataDirectory,
            publicDocumentsDirectory = ::getPublicDocumentsDirectory,
            publicDownloadsDirectory = ::getPublicDownloadsDirectory
        )
    }

    /**
     * Documents 相当の app-scoped 外部ディレクトリを取得。
     * 共有ストレージへ直接書き込むと scoped storage で失敗しやすいため、
     * デフォルト経路は SAF 未選択でも安定して書ける app-scoped 領域を使う。
     */
    private fun getPublicDocumentsDirectory(): String {
        return getPublicAppDirectory(
            directoryType = Environment.DIRECTORY_DOCUMENTS,
            directoryLabel = "documents"
        )
    }

    /**
     * Downloads 相当の app-scoped 外部ディレクトリを取得。
     */
    private fun getPublicDownloadsDirectory(): String {
        return getPublicAppDirectory(
            directoryType = Environment.DIRECTORY_DOWNLOADS,
            directoryLabel = "downloads"
        )
    }

    private fun getPublicAppDirectory(
        directoryType: String,
        directoryLabel: String
    ): String {
        try {
            val externalDir = context.getExternalFilesDir(directoryType)
            if (externalDir == null) {
                Logger.e(
                    "FileSystem.android",
                    "App-scoped external $directoryLabel directory is null, falling back to internal storage"
                )
                return getFallbackAppDirectory()
            }
            return ensureAppDirectory(externalDir).absolutePath
        } catch (e: SecurityException) {
            Logger.e("FileSystem.android", "SecurityException accessing external storage", e)
            return getFallbackAppDirectory(e, "SecurityException")
        } catch (e: Exception) {
            Logger.e("FileSystem.android", "Unexpected error accessing storage", e)
            return getFallbackAppDirectory(e, "unexpected error")
        }
    }

    /**
     * FilesDir 配下のアプリ専用ディレクトリを取得 (ファイラーからは見えない)
     */
    private fun getPrivateAppDataDirectory(): String {
        return ensureAppDirectory(context.filesDir).absolutePath
    }

    /**
     * 外部ストレージが書き込み可能か確認
     */
    private fun isExternalStorageWritable(): Boolean {
        return Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED
    }

    private fun resolveSaveLocationPath(basePath: String, relativePath: String = ""): String {
        val resolvedBase = resolveAbsolutePath(basePath)
        return if (relativePath.isEmpty()) {
            resolvedBase
        } else {
            File(resolvedBase, relativePath).absolutePath
        }
    }

    private fun ensureAppDirectory(baseDirectory: File): File {
        val appDir = File(baseDirectory, "futacha")
        if (!appDir.exists()) {
            val created = appDir.mkdirs()
            if (!created && !appDir.exists()) {
                Logger.e("FileSystem.android", "Failed to create app directory at ${appDir.absolutePath}")
                throw IllegalStateException("Failed to create app directory at ${appDir.absolutePath}")
            }
        }
        return appDir
    }

    private fun getFallbackAppDirectory(
        cause: Throwable? = null,
        reason: String? = null
    ): String {
        if (reason != null) {
            Logger.w("FileSystem.android", "Using internal storage fallback after $reason")
        }
        return try {
            ensureAppDirectory(context.filesDir).absolutePath
        } catch (fallbackError: Exception) {
            throw IllegalStateException(
                "Failed to create fallback app directory",
                cause ?: fallbackError
            )
        }
    }

    private suspend fun requireTreeBaseDirectory(
        base: SaveLocation.TreeUri,
        requireWrite: Boolean = false
    ): DocumentFile = providerCall {
        val treeUri = base.uri.toUri()
        val baseDir = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw PermissionRevokedException(
                "Cannot resolve tree URI: ${base.uri}. Please select the folder again."
            )
        if (requireWrite && !canWriteTree(baseDir)) {
            throw PermissionRevokedException(
                "Write permission lost for tree URI: ${base.uri}. Please select the folder again."
            )
        }
        baseDir
    }

    private suspend inline fun <T> runTreeUriCatching(
        base: SaveLocation.TreeUri,
        requireWrite: Boolean = false,
        block: suspend (DocumentFile) -> T
    ): Result<T> {
        return try {
            Result.success(block(requireTreeBaseDirectory(base, requireWrite)))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /** The folder [relativePath] is written into, made when it is not there, and the file's own name. */
    private suspend fun makeTreeParentDirectory(baseDir: DocumentFile, relativePath: String): Pair<DocumentFile, String> {
        val (parentPath, fileName) = splitParentAndFileName(relativePath)
        return (if (parentPath.isEmpty()) baseDir else createOrNavigateToDirectory(baseDir, parentPath)) to fileName
    }

    /**
     * The folder [relativePath] is in and the file's own name; null when that folder is not there, so neither is the
     * file. A listing that failed throws instead: a folder nobody could ask about is not a missing one.
     */
    private suspend fun findTreeParentDirectory(baseDir: DocumentFile, relativePath: String): Pair<DocumentFile, String>? {
        val (parentPath, fileName) = splitParentAndFileName(relativePath)
        val parentDir = if (parentPath.isEmpty()) baseDir else navigateToDirectory(baseDir, parentPath)
        return parentDir?.let { it to fileName }
    }

    private suspend fun findOrCreateTreeFile(
        parentDir: DocumentFile,
        fileName: String
    ): DocumentFile {
        val existing = findTreeChildForChange(parentDir, fileName)
        // A document listed a moment ago that its provider no longer has (another app removed it) is made again.
        if (existing != null) queryTreeDocument(existing.uri)?.let { row -> if (!row.isDirectory) return existing }
        return (providerCall { parentDir.createFile("application/octet-stream", fileName) }
                ?.also { created ->
                    recordTreeChild(parentDir, fileName, created)
                    // The name the provider gave it, when it can be asked: unasked, the document is not marked as
                    // made by this save, and a later use of it is checked by a fresh listing instead (the safe side).
                    val givenName = try {
                        queryTreeDocument(created.uri)?.name
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w("AndroidFileSystem", "Could not ask the name of a document just made: ${e.message}")
                        null
                    }
                    if (givenName != null) coroutineContext[SafTreeIndex]?.created?.put(created.uri.toString(), givenName)
                })
            ?: throw IllegalStateException("Failed to create file: $fileName")
    }

    /**
     * Resolves [relativePath] under [baseDir], creating folders and the file as
     * needed, and opens it with [mode]. A save batch's folder listings go stale
     * when a document is removed or renamed outside the app after it was
     * listed, and opening it then fails. The batch drops its listings and
     * resolves the path from the provider once more.
     */
    private suspend fun openTreeFileForWrite(baseDir: DocumentFile, relativePath: String, mode: String): OutputStream {
        suspend fun open(): OutputStream {
            val (parentDir, fileName) = makeTreeParentDirectory(baseDir, relativePath)
            val file = findOrCreateTreeFile(parentDir, fileName)
            return keepOpened<OutputStream>(::closeOpened) {
                providerCall { context.contentResolver.openOutputStream(file.uri, mode)?.let(::keep) }
            } ?: throw IllegalStateException("Failed to open output stream for ${file.uri}")
        }
        val index = coroutineContext[SafTreeIndex] ?: return open()
        return try {
            open()
        } catch (e: CancellationException) {
            throw e
        } catch (stale: Exception) {
            Logger.w("AndroidFileSystem", "Re-reading SAF folders after a stale listing for $relativePath: ${stale.message}")
            index.listings.clear()
            open()
        }
    }

    /**
     * DocumentFile.findFile lists the folder and queries every child's name, so
     * resolving each file of a save separately costs about N^2/2 provider
     * queries for N files. Inside a save batch, each folder is listed once.
     */
    private suspend fun findTreeChild(parent: DocumentFile, name: String): DocumentFile? {
        val index = coroutineContext[SafTreeIndex] ?: return listTreeChildren(parent, setOf(name))[name]
        return index.listings.child(parent.uri.toString(), name) { listTreeChildren(parent) }
    }

    /**
     * The file a write or a delete is about to change. Outside a save batch only [name] is asked for, in one query
     * (L71: findFile asked every child's name, so each single save at a folder's root grew with the files there).
     * Inside a batch the listed file is checked to still have [name]: some providers keep a document's ID when it
     * is renamed outside the app, and the stale entry then pointed at that renamed file (L73: it was deleted or
     * overwritten as the old file).
     */
    private suspend fun findTreeChildForChange(parent: DocumentFile, name: String): DocumentFile? {
        // A listing that fails throws (findFile, the fallback before, read a failed listing as "not there").
        if (coroutineContext[SafTreeIndex] == null) return listTreeChildren(parent, setOf(name))[name]
        val listed = findTreeChild(parent, name) ?: return null
        // A document this save created for [name] is its file even when the provider named it differently (tidied
        // the name, numbered a duplicate) (L169); only a document found by listing must still have [name].
        val actualName = queryTreeDocument(listed.uri)?.name // gone meanwhile: listed again below
        val createdName = coroutineContext[SafTreeIndex]!!.created[listed.uri.toString()]
        if (actualName == (createdName ?: name)) return listed
        forgetTreeChild(parent, name)
        return listTreeChildren(parent, setOf(name))[name]?.also { recordTreeChild(parent, name, it) }
    }

    private suspend fun recordTreeChild(parent: DocumentFile, name: String, child: DocumentFile) {
        coroutineContext[SafTreeIndex]?.listings?.record(parent.uri.toString(), name, child)
    }

    private suspend fun forgetTreeChild(parent: DocumentFile, name: String) {
        coroutineContext[SafTreeIndex]?.listings?.forget(parent.uri.toString(), name)
    }

    /** What a provider says of one document ([queryTreeDocument]). */
    private class TreeDocumentRow(val name: String?, val mimeType: String?, val size: Long, val flags: Int) {
        val isDirectory: Boolean get() = mimeType == android.provider.DocumentsContract.Document.MIME_TYPE_DIR
    }

    /**
     * One query of the document at [uri]: its row, or null when the provider answers with no row (it is not there). A
     * provider that throws or gives no cursor throws: DocumentFile's own questions (exists, name, isDirectory, length,
     * canWrite) caught every failure and answered false, null or 0, so a document there was taken for gone.
     */
    private suspend fun queryTreeDocument(uri: android.net.Uri): TreeDocumentRow? = providerCall { queryTreeDocumentNow(uri) }

    private fun queryTreeDocumentNow(uri: android.net.Uri): TreeDocumentRow? {
        val columns = arrayOf(
            android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
            android.provider.DocumentsContract.Document.COLUMN_SIZE,
            android.provider.DocumentsContract.Document.COLUMN_FLAGS,
        )
        return queryTreeRows(uri, columns) { cursor ->
            if (!cursor.moveToFirst()) {
                null
            } else {
                TreeDocumentRow(
                    name = if (cursor.isNull(0)) null else cursor.getString(0),
                    mimeType = if (cursor.isNull(1)) null else cursor.getString(1),
                    size = if (cursor.isNull(2)) 0L else cursor.getLong(2),
                    flags = if (cursor.isNull(3)) 0 else cursor.getInt(3),
                )
            }
        }
    }

    /**
     * Whether the chosen folder may be written: the grant, then the provider's own flags for it. A query that fails
     * throws (it is not a folder that may not be written, which asks the person to choose it again).
     */
    private fun canWriteTree(folder: DocumentFile): Boolean {
        val granted = context.checkCallingOrSelfUriPermission(folder.uri, android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) return false
        val row = queryTreeDocumentNow(folder.uri) ?: return false // the provider says it is not there
        val flags = row.flags
        return when {
            row.mimeType.isNullOrEmpty() -> false
            flags and android.provider.DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0 -> true
            row.isDirectory -> flags and android.provider.DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE != 0
            else -> flags and android.provider.DocumentsContract.Document.FLAG_SUPPORTS_WRITE != 0
        }
    }

    /**
     * The one query of a chosen folder's provider: [read] gets the cursor, closed after it. A provider that throws or gives
     * no cursor throws (DocumentFile read both as "not there"); a cursor with no rows is the provider's own answer.
     */
    private fun <T> queryTreeRows(uri: android.net.Uri, columns: Array<String>, read: (android.database.Cursor) -> T): T {
        val cursor = context.contentResolver.query(uri, columns, null, null, null)
            ?: throw java.io.IOException("Document provider returned no cursor for $uri")
        return cursor.use(read)
    }

    private fun childrenOf(parentUri: android.net.Uri): android.net.Uri =
        android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
            parentUri, android.provider.DocumentsContract.getDocumentId(parentUri)
        )

    /** Every child of [parent], names repeated or not, from one query; a failed one throws. */
    private suspend fun listAllTreeChildren(parent: DocumentFile): List<DocumentFile> = providerCall {
        val parentUri = parent.uri
        val children = mutableListOf<DocumentFile>()
        queryTreeRows(childrenOf(parentUri), arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID)) { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.getString(0) ?: continue
                val childUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(parentUri, documentId)
                DocumentFile.fromTreeUri(context, childUri)?.let(children::add)
            }
        }
        children
    }

    /** One provider query for all children of [parent], keyed by display name (first match wins). */
    private suspend fun listTreeChildren(
        parent: DocumentFile,
        requestedNames: Set<String>? = null
    ): Map<String, DocumentFile> = providerCall {
        val parentUri = parent.uri
        val children = linkedMapOf<String, DocumentFile>()
        // A null cursor means the provider failed. Reading it as "no children" made missing
        // files look absent (and the listing was cached as such for the whole save).
        val columns = arrayOf(
            android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        queryTreeRows(childrenOf(parentUri), columns) { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                // fromTreeUri checks the provider through PackageManager. A fresh
                // rename scan only needs its two names, not a wrapper for every row.
                if (requestedNames != null && name !in requestedNames) continue
                if (name in children) continue
                val childUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(parentUri, documentId)
                DocumentFile.fromTreeUri(context, childUri)?.let { children[name] = it }
            }
        }
        children
    }

    private suspend fun readTreeFileUtf8(file: DocumentFile, fileName: String): String {
        return readTreeFileBytes(file, fileName).toString(Charsets.UTF_8)
    }

    private suspend fun readTreeFileBytes(file: DocumentFile, fileName: String): ByteArray {
        // The size is a hint for the first buffer only: a document whose size cannot be asked is read all the same.
        val sizeHint = runSuspendCatchingPreservingCancellation { queryTreeDocument(file.uri)?.size ?: 0L }.getOrDefault(0L)
        val opened = providerCall { context.contentResolver.openInputStream(file.uri) }
            ?: throw IllegalStateException("Failed to open input stream for ${file.uri}")
        return withProviderStream(opened) { input ->
            val output = SizedByteOutput(sizeHint)
            val buffer = ByteArray(8192)
            var totalRead = 0L
            var zeroReadCount = 0
            while (true) {
                coroutineContext.ensureActive()
                // A read that gave up may still write into the array it was given: the loop ends with it, and nothing
                // reads that array again.
                val read = awaitSafProviderCallWithin(
                    minOf(SAF_READ_IDLE_TIMEOUT_MILLIS, providerLimitMillis), { SaveProviderTimeoutException("Read timed out while loading file: $fileName") },
                ) { runInterruptible { input.read(buffer) } }
                when {
                    read < 0 -> break
                    read == 0 -> {
                        zeroReadCount += 1
                        if (zeroReadCount >= 100) {
                            throw IllegalStateException("Read stalled while loading file: $fileName")
                        }
                        backoffAfterZeroRead()
                        continue
                    }
                    else -> {
                        zeroReadCount = 0
                    }
                }
                totalRead += read
                validateFileSize(totalRead, "file")
                output.write(buffer, 0, read)
            }
            output.bytes()
        }
    }

    /**
     * [block] over a stream a provider opened, closed on every ending by a call with the provider's limit. A close that
     * fails or is not answered is logged: what was read is whole by then.
     */
    private suspend fun <T> withProviderStream(stream: java.io.InputStream, block: suspend (java.io.InputStream) -> T): T = try {
        block(stream)
    } finally {
        withContext(NonCancellable) {
            runSuspendCatchingPreservingCancellation { withSafWriteTimeout { closeOpened(stream) } }
                .onFailure { Logger.w("AndroidFileSystem", "Could not close a document that was read: ${it.message}") }
        }
    }

    // ========================================
    // SaveLocation-based implementations
    // ========================================

    override suspend fun createDirectory(base: SaveLocation, relativePath: String): Result<Unit> = withContext(Dispatchers.IO) { resultCatching {
        // FIX: 入力検証 - 空文字列の場合はベースディレクトリなので検証不要
        if (relativePath.isNotEmpty()) {
            runFsCatching { validatePath(relativePath, "relativePath") }.getOrElse {
                return@withContext Result.failure(it)
            }
        }
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, relativePath)
                createDirectory(fullPath)
            }
            is SaveLocation.TreeUri -> {
                runTreeUriCatching(base, requireWrite = true) { baseDir ->
                    if (relativePath.isEmpty()) {
                        return@runTreeUriCatching Unit
                    }
                    // Made for its side effect (a failure throws); the folder itself is not needed here.
                    val _ = createOrNavigateToDirectory(baseDir, relativePath)
                    Unit
                }
            }
            is SaveLocation.Bookmark -> {
                Result.failure(UnsupportedOperationException("Bookmark SaveLocation is not supported on Android"))
            }
        }
    }}

    override suspend fun writeBytes(base: SaveLocation, relativePath: String, bytes: ByteArray): Result<Unit> = withContext(Dispatchers.IO) {
        // FIX: 入力検証
        runFsCatching {
            validatePath(relativePath, "relativePath")
            validateFileSize(bytes.size.toLong(), "bytes")
        }.getOrElse {
            return@withContext Result.failure(it)
        }
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, relativePath)
                writeBytes(fullPath, bytes)
            }
            is SaveLocation.TreeUri -> {
                runTreeUriCatching(base, requireWrite = true) { baseDir ->
                    withSafWriteTimeout {
                        val output = openTreeFileForWrite(baseDir, relativePath, "wt")
                        withFileWriteCompletion(
                            close = { withSafWriteTimeout { runInterruptible { output.close() } } }
                        ) {
                            var offset = 0
                            while (offset < bytes.size) {
                                coroutineContext.ensureActive()
                                val length = minOf(SAF_WRITE_CHUNK_BYTES, bytes.size - offset)
                                runInterruptible {
                                    output.write(bytes, offset, length)
                                }
                                offset += length
                            }
                            runInterruptible {
                                output.flush()
                            }
                        }
                    }
                }
            }
            is SaveLocation.Bookmark -> {
                Result.failure(UnsupportedOperationException("Bookmark SaveLocation is not supported on Android"))
            }
        }
    }

    override suspend fun appendBytes(base: SaveLocation, relativePath: String, bytes: ByteArray): Result<Unit> = withContext(Dispatchers.IO) {
        // FIX: 入力検証
        runFsCatching {
            validatePath(relativePath, "relativePath")
            validateFileSize(bytes.size.toLong(), "bytes")
        }.getOrElse {
            return@withContext Result.failure(it)
        }
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, relativePath)
                appendBytes(fullPath, bytes)
            }
            is SaveLocation.TreeUri -> {
                runTreeUriCatching(base, requireWrite = true) { baseDir ->
                    withSafWriteTimeout {
                        val (parentDir, fileName) = makeTreeParentDirectory(baseDir, relativePath)
                        val file = findOrCreateTreeFile(parentDir, fileName)
                        // Asked by a query that throws: a failure read as 0 let the file grow past its limit.
                        val existingSize = queryTreeDocument(file.uri)?.size
                            ?: throw java.io.IOException("The document for $relativePath is gone")
                        require(existingSize <= Long.MAX_VALUE - bytes.size.toLong()) { "file size overflow" }
                        validateFileSize(existingSize + bytes.size.toLong(), "file")
                        val output = keepOpened<OutputStream>(::closeOpened) {
                            runInterruptible { context.contentResolver.openOutputStream(file.uri, "wa")?.let(::keep) }
                        } ?: throw IllegalStateException("Failed to open output stream for ${file.uri}")
                        withFileWriteCompletion(
                            close = { withSafWriteTimeout { runInterruptible { output.close() } } }
                        ) {
                            var offset = 0
                            while (offset < bytes.size) {
                                coroutineContext.ensureActive()
                                val length = minOf(SAF_WRITE_CHUNK_BYTES, bytes.size - offset)
                                runInterruptible {
                                    output.write(bytes, offset, length)
                                }
                                offset += length
                            }
                            runInterruptible {
                                output.flush()
                            }
                        }
                    }
                }
            }
            is SaveLocation.Bookmark -> {
                Result.failure(UnsupportedOperationException("Bookmark SaveLocation is not supported on Android"))
            }
        }
    }

    override suspend fun writeByteStream(
        base: SaveLocation,
        relativePath: String,
        block: suspend (FileWriteSink) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runFsCatching {
            validatePath(relativePath, "relativePath")
        }.getOrElse {
            return@withContext Result.failure(it)
        }
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, relativePath)
                writeByteStream(fullPath, block)
            }
            is SaveLocation.TreeUri -> {
                try {
                    val result = runTreeUriCatching(base, requireWrite = true) { baseDir ->
                        val output = withSafWriteTimeout { openTreeFileForWrite(baseDir, relativePath, "wt") }
                        withFileWriteCompletion(
                            close = { withSafWriteTimeout { runInterruptible { output.close() } } }
                        ) {
                            var totalWritten = 0L
                            val sink = object : FileWriteSink {
                                override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                                    coroutineContext.ensureActive()
                                    require(offset >= 0 && length >= 0 && offset + length <= bytes.size) {
                                        "Invalid write range: offset=$offset length=$length size=${bytes.size}"
                                    }
                                    val nextTotal = totalWritten + length
                                    validateFileSystemStreamSize(nextTotal, "file")
                                    if (length > 0) {
                                        withSafWriteTimeout {
                                            runInterruptible {
                                                output.write(bytes, offset, length)
                                            }
                                        }
                                        totalWritten = nextTotal
                                    }
                                }
                            }
                            block(sink)
                            withSafWriteTimeout {
                                runInterruptible {
                                    output.flush()
                                }
                            }
                        }
                    }
                    result
                } catch (e: CancellationException) {
                    throw e
                }
            }
            is SaveLocation.Bookmark -> {
                Result.failure(UnsupportedOperationException("Bookmark SaveLocation is not supported on Android"))
            }
        }
    }

    /**
     * In a folder of the app's: the file is opened with CREATE_NEW, which fails on a name that is there in one step,
     * and written through that open stream. In a chosen folder the document is made here and kept only when the
     * provider gave it [relativePath]'s name (a provider that finds the name taken gives another one, "name (1)", and
     * that document is removed again); it is then written through its own address, never found again by name, and on
     * a failure that document, and only it, is removed.
     */
    override suspend fun fileIdentity(base: SaveLocation, relativePath: String): String? = withContext(Dispatchers.IO) {
        validatePath(relativePath, "relativePath")
        when (base) {
            is SaveLocation.Path -> {
                val file = File(resolveSaveLocationPath(base.path, relativePath))
                if (!file.exists()) null else Os.stat(file.path).let { "${it.st_dev}:${it.st_ino}" }
            }
            is SaveLocation.TreeUri -> {
                val baseDir = requireTreeBaseDirectory(base)
                val (parentDir, fileName) = findTreeParentDirectory(baseDir, relativePath) ?: return@withContext null
                findTreeChild(parentDir, fileName)?.uri?.toString()
            }
            is SaveLocation.Bookmark -> null
        }
    }

    override suspend fun writeIntoNewFile(
        base: SaveLocation,
        relativePath: String,
        block: suspend (FileWriteSink) -> Unit,
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        runFsCatching { validatePath(relativePath, "relativePath") }.getOrElse { return@withContext Result.failure(it) }
        when (base) {
            is SaveLocation.Path -> try {
                val file = File(resolveSaveLocationPath(base.path, relativePath))
                file.parentFile?.let { parent -> if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                    throw java.io.IOException("Failed to create directory: ${parent.path}")
                } }
                val output = try {
                    java.nio.file.Files.newOutputStream(
                        file.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE,
                    )
                } catch (_: java.nio.file.FileAlreadyExistsException) {
                    return@withContext Result.success(false)
                }
                val identity = runCatching { Os.stat(file.path).let { "${it.st_dev}:${it.st_ino}" } }.getOrNull()
                try {
                    output.use { stream ->
                        block(streamSink(stream, timed = false, identity))
                        runInterruptible { stream.flush() }
                    }
                } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // removed for every cause, then rethrown
                    withContext(NonCancellable) { file.delete() }
                    throw failure
                }
                Result.success(true)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
            is SaveLocation.TreeUri -> runTreeUriCatching(base, requireWrite = true) { baseDir ->
                val (parentDir, fileName) = withSafWriteTimeout {
                    makeTreeParentDirectory(baseDir, relativePath)
                }
                val created = withSafWriteTimeout {
                    runInterruptible { parentDir.createFile("application/octet-stream", fileName) }
                } ?: throw IllegalStateException("Failed to create file: $fileName")
                val givenName = try {
                    withSafWriteTimeout { queryTreeDocument(created.uri) }?.name
                } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // the document made is removed, then rethrown
                    withContext(NonCancellable) {
                        runSuspendCatchingPreservingCancellation { withSafWriteTimeout { runInterruptible { created.delete() } } }
                            .onFailure { Logger.w("AndroidFileSystem", "Could not remove a document whose name could not be asked: ${it.message}") }
                    }
                    throw failure
                }
                if (givenName != fileName) {
                    withContext(NonCancellable) {
                        runSuspendCatchingPreservingCancellation { withSafWriteTimeout { runInterruptible { created.delete() } } }
                            .onFailure { Logger.w("AndroidFileSystem", "Could not remove the document the provider renamed: ${it.message}") }
                    }
                    return@runTreeUriCatching false
                }
                recordTreeChild(parentDir, fileName, created)
                try {
                    val output = withSafWriteTimeout {
                        keepOpened<OutputStream>(::closeOpened) {
                            runInterruptible { context.contentResolver.openOutputStream(created.uri, "w")?.let(::keep) }
                        }
                    } ?: throw IllegalStateException("Failed to open output stream for ${created.uri}")
                    withFileWriteCompletion(close = { withSafWriteTimeout { runInterruptible { output.close() } } }) {
                        block(streamSink(output, timed = true, created.uri.toString()))
                        withSafWriteTimeout { runInterruptible { output.flush() } }
                    }
                    // Asked of the document by its own address: one another app removed meanwhile did not keep the write.
                    if (withSafWriteTimeout { queryTreeDocument(created.uri) } == null) {
                        throw java.io.IOException("The document made for $relativePath is gone")
                    }
                } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // removed for every cause, then rethrown
                    // The document this call made, by its own address: another app's file under the name is not it.
                    cleanUpAfter(failure) {
                        runSuspendCatchingPreservingCancellation { withSafWriteTimeout { runInterruptible { created.delete() } } }
                            .onFailure { Logger.w("AndroidFileSystem", "Could not remove the document of a failed write: ${it.message}") }
                        forgetTreeChild(parentDir, fileName)
                    }
                    throw failure
                }
                true
            }
            is SaveLocation.Bookmark -> Result.failure(UnsupportedOperationException("Bookmark SaveLocation is not supported on Android"))
        }
    }

    /** A sink over [output] with the checks of every write here; [timed] writes wait at most the provider's time. */
    private fun streamSink(output: OutputStream, timed: Boolean, identity: String? = null): FileWriteSink = object : FileWriteSink {
        override val identity: String? = identity
        var totalWritten = 0L
        override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
            coroutineContext.ensureActive()
            require(offset >= 0 && length >= 0 && offset + length <= bytes.size) {
                "Invalid write range: offset=$offset length=$length size=${bytes.size}"
            }
            val nextTotal = totalWritten + length
            validateFileSystemStreamSize(nextTotal, "file")
            if (length > 0) {
                if (timed) withSafWriteTimeout { runInterruptible { output.write(bytes, offset, length) } }
                else runInterruptible { output.write(bytes, offset, length) }
                totalWritten = nextTotal
            }
        }
    }

    override suspend fun linkOrCopy(fromPath: String, toPath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runFsCatching {
            validatePath(fromPath, "fromPath")
            validatePath(toPath, "toPath")
            val from = File(resolveAbsolutePath(fromPath)).toPath()
            val to = File(resolveAbsolutePath(toPath)).toPath()
            to.parent?.let { java.nio.file.Files.createDirectories(it) }
            java.nio.file.Files.deleteIfExists(to)
            try {
                java.nio.file.Files.createLink(to, from)
            } catch (_: Exception) {
                // Other volume or no link support: copy the finished file instead.
                java.nio.file.Files.copy(from, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            Unit
        }
    }

    override fun saveBatchContext(): kotlin.coroutines.CoroutineContext = SafTreeIndex()

    override fun supportsAtomicReplace(base: SaveLocation): Boolean = base is SaveLocation.Path

    override suspend fun replaceAtomically(
        base: SaveLocation,
        fromRelative: String,
        toRelative: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runFsCatching {
            validatePath(fromRelative, "fromRelative")
            validatePath(toRelative, "toRelative")
            val path = base as? SaveLocation.Path
                ?: throw UnsupportedOperationException("Atomic replace needs a file path location")
            // rename(2) replaces the destination in one step on the same filesystem.
            Os.rename(
                resolveSaveLocationPath(path.path, fromRelative),
                resolveSaveLocationPath(path.path, toRelative)
            )
        }
    }

    override suspend fun renameIfAbsent(
        base: SaveLocation,
        fromRelative: String,
        toRelative: String
    ): Result<RenameOutcome> = withContext(Dispatchers.IO) {
        runFsCatching {
            validatePath(fromRelative, "fromRelative")
            validatePath(toRelative, "toRelative")
            require(fromRelative.substringBeforeLast('/', "") == toRelative.substringBeforeLast('/', "")) {
                "Rename must stay in the same directory"
            }
        }.getOrElse { return@withContext Result.failure(it) }
        when (base) {
            is SaveLocation.Path -> runFsCatching {
                val from = resolveSaveLocationPath(base.path, fromRelative)
                val to = resolveSaveLocationPath(base.path, toRelative)
                when {
                    renameFileIfAbsent(from, to, AndroidRenameIfAbsentOps) -> RenameOutcome.Renamed(toRelative)
                    File(to).exists() -> RenameOutcome.Taken
                    // Nothing at the target, yet the rename did not happen: a failure, not a name to write into.
                    else -> throw java.io.IOException("Could not rename $fromRelative to $toRelative")
                }
            }
            is SaveLocation.TreeUri -> runTreeUriCatching(base, requireWrite = true) { baseDir ->
                val (parentDir, fileName) = withSafWriteTimeout {
                    findTreeParentDirectory(baseDir, fromRelative)
                } ?: throw IllegalStateException("File to rename is missing: $fromRelative")
                val targetName = toRelative.substringAfterLast('/')
                // Check the provider afresh so a file created outside this save is never
                // replaced based on a cached absence. findFile asks for every child's
                // name separately; one two-column query resolves both names instead.
                val children = withSafWriteTimeout { listTreeChildren(parentDir, setOf(fileName, targetName)) }
                val source = children[fileName]
                    ?: throw IllegalStateException("File to rename is missing: $fromRelative")
                val existingTarget = children[targetName]
                if (existingTarget != null) {
                    recordTreeChild(parentDir, targetName, existingTarget)
                    return@runTreeUriCatching RenameOutcome.Taken
                }
                forgetTreeChild(parentDir, targetName)
                // Providers without rename support return false or throw; the
                // complete file then simply keeps its alternate name.
                val renamed = withSafWriteTimeout { runCatching { source.renameTo(targetName) }.getOrDefault(false) }
                if (!renamed) {
                    // Refused: because another save or app made the name after the listing above, or because this
                    // provider has no rename. Only the second may lead a caller to write into the name.
                    val madeMeanwhile = withSafWriteTimeout { listTreeChildren(parentDir, setOf(targetName)) }[targetName]
                    return@runTreeUriCatching if (madeMeanwhile != null) RenameOutcome.Taken else RenameOutcome.Unsupported
                }
                // The rename went through (the provider answered it): a name that cannot be asked now does not undo it,
                // and a failure here would tell the caller nothing changed. The asked name is kept then (a provider
                // that changes it is the rare case), and said in the log.
                val actualName = try {
                    queryTreeDocument(source.uri)?.name ?: targetName
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w("AndroidFileSystem", "Renamed, but the name it took could not be asked: ${e.message}")
                    targetName
                }
                // renameTo can change the document URI. Drop the old name and index
                // the renamed DocumentFile so a later overwrite uses the new URI.
                forgetTreeChild(parentDir, fileName)
                recordTreeChild(parentDir, actualName, source)
                RenameOutcome.Renamed(siblingSavedFilePath(fromRelative, actualName))
            }
            is SaveLocation.Bookmark -> Result.success(RenameOutcome.Unsupported)
        }
    }

    override suspend fun writeString(base: SaveLocation, relativePath: String, content: String): Result<Unit> {
        // FIX: 入力検証はwriteBytesで実行される
        return writeBytes(base, relativePath, content.toByteArray(Charsets.UTF_8))
    }

    override suspend fun resolveSavedFile(base: SaveLocation, relativePath: String): Result<String> = withContext(Dispatchers.IO) {
        runFsCatching { validatePath(relativePath, "relativePath") }.getOrElse {
            return@withContext Result.failure(it)
        }
        when (base) {
            is SaveLocation.Path -> runFsCatching { resolveSaveLocationPath(base.path, relativePath) }
            is SaveLocation.TreeUri -> runTreeUriCatching(base) { directory ->
                val (parent, name) = findTreeParentDirectory(directory, relativePath) ?: error("保存したファイルが見つかりません")
                // Inside a save batch the shared listing answers (11-1): since audit 25 streams every file of a ZIP
                // through here, findFile listed the folder again for each one (1077 provider queries for 42 files).
                (findTreeChild(parent, name) ?: error("保存したファイルが見つかりません")).uri.toString()
            }
            is SaveLocation.Bookmark -> Result.failure(IllegalArgumentException("Unsupported bookmark"))
        }
    }

    override suspend fun readBytes(base: SaveLocation, relativePath: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        runFsCatching { validatePath(relativePath, "relativePath") }.getOrElse {
            return@withContext Result.failure(it)
        }
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, relativePath)
                readBytes(fullPath)
            }
            is SaveLocation.TreeUri -> {
                runTreeUriCatching(base) { baseDir ->
                    val (parentDir, fileName) = findTreeParentDirectory(baseDir, relativePath)
                        ?: throw IllegalStateException("File not found: $relativePath")
                    val file = findTreeChild(parentDir, fileName)
                        ?: throw IllegalStateException("File not found: $fileName")
                    readTreeFileBytes(file, fileName)
                }
            }
            is SaveLocation.Bookmark -> {
                Result.failure(UnsupportedOperationException("Bookmark SaveLocation is not supported on Android"))
            }
        }
    }

    override suspend fun readString(base: SaveLocation, relativePath: String): Result<String> = withContext(Dispatchers.IO) {
        // FIX: 入力検証
        runFsCatching { validatePath(relativePath, "relativePath") }.getOrElse {
            return@withContext Result.failure(it)
        }
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, relativePath)
                readString(fullPath)
            }
            is SaveLocation.TreeUri -> {
                runTreeUriCatching(base) { baseDir ->
                    val (parentDir, fileName) = findTreeParentDirectory(baseDir, relativePath)
                        ?: throw IllegalStateException("File not found: $relativePath")
                    val file = findTreeChild(parentDir, fileName)
                        ?: throw IllegalStateException("File not found: $fileName")
                    readTreeFileUtf8(file, fileName)
                }
            }
            is SaveLocation.Bookmark -> {
                Result.failure(UnsupportedOperationException("Bookmark SaveLocation is not supported on Android"))
            }
        }
    }

    override suspend fun exists(base: SaveLocation, relativePath: String): Boolean = withContext(Dispatchers.IO) {
        if (relativePath.isNotEmpty()) {
            runFsCatching { validatePath(relativePath, "relativePath") }.getOrElse {
                return@withContext false
            }
        }
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, relativePath)
                exists(fullPath)
            }
            is SaveLocation.TreeUri -> {
                try {
                    val baseDir = requireTreeBaseDirectory(base)

                    if (relativePath.isEmpty()) {
                        return@withContext queryTreeDocument(baseDir.uri) != null
                    }

                    val (parentDir, fileName) = findTreeParentDirectory(baseDir, relativePath) ?: return@withContext false
                    // Listed is there: the listing answered (a failed one throws), and nothing else is asked of it.
                    findTreeChild(parentDir, fileName) != null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Not "false": a failed lookup read as "not there", and what came next removed the file there.
                    Logger.e("AndroidFileSystem", "Error checking existence for TreeUri: ${base.uri}, path: $relativePath", e)
                    throw java.io.IOException("Could not tell whether $relativePath is there", e)
                }
            }
            is SaveLocation.Bookmark -> {
                false
            }
        }
    }

    override suspend fun getFileSize(base: SaveLocation, relativePath: String): Long = withContext(Dispatchers.IO) {
        if (relativePath.isNotEmpty()) validatePath(relativePath, "relativePath")
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, relativePath)
                getFileSize(fullPath)
            }
            is SaveLocation.TreeUri -> {
                try {
                    val baseDir = requireTreeBaseDirectory(base)
                    if (relativePath.isEmpty()) {
                        return@withContext 0L
                    }
                    val (parentDir, fileName) = findTreeParentDirectory(baseDir, relativePath) ?: return@withContext 0L
                    findTreeChild(parentDir, fileName)?.let { queryTreeDocument(it.uri)?.size } ?: 0L
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A failed lookup is not a missing file (0 was taken for one).
                    throw java.io.IOException("Could not read the size of $relativePath", e)
                }
            }
            is SaveLocation.Bookmark -> 0L
        }
    }

    override suspend fun listFiles(base: SaveLocation, directory: String): List<String> = withContext(Dispatchers.IO) {
        if (directory.isNotEmpty()) validatePath(directory, "directory")
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, directory)
                listFiles(fullPath)
            }
            // A provider failure throws: an empty list was taken for an empty folder.
            is SaveLocation.TreeUri -> listTreeUriNames(base, directory)
            is SaveLocation.Bookmark -> emptyList()
        }
    }

    override suspend fun listFilesOrThrow(base: SaveLocation, directory: String): List<String> = withContext(Dispatchers.IO) {
        if (directory.isNotEmpty()) {
            runFsCatching { validatePath(directory, "directory") }.getOrElse {
                return@withContext emptyList()
            }
        }
        when (base) {
            // A provider failure must not read as an empty folder: an index judged missing
            // because of it would be replaced by a one-entry index.
            is SaveLocation.TreeUri -> listTreeUriNames(base, directory)
            else -> listFiles(base, directory)
        }
    }

    /**
     * Names of the direct children of [directory] from one provider query (one cursor, display
     * names only) rather than one query per child. A provider failure throws.
     */
    private suspend fun listTreeUriNames(base: SaveLocation.TreeUri, directory: String): List<String> {
        val baseDir = requireTreeBaseDirectory(base)
        val targetDir = navigateToDirectory(baseDir, directory) ?: return emptyList()
        return queryTreeChildNames(targetDir)
    }

    private suspend fun queryTreeChildNames(parent: DocumentFile): List<String> = providerCall {
        val names = mutableListOf<String>()
        queryTreeRows(childrenOf(parent.uri), arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME)) { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let(names::add)
            }
        }
        names
    }

    @IgnorableReturnValue // clean-up; a delete that must happen reads its Result (getOrThrow)
    override suspend fun delete(base: SaveLocation, relativePath: String): Result<Unit> = withContext(Dispatchers.IO) { resultCatching {
        // FIX: 入力検証 - 空文字列の場合はベースを削除するので検証不要
        if (relativePath.isNotEmpty()) {
            runFsCatching { validatePath(relativePath, "relativePath") }.getOrElse {
                return@withContext Result.failure(it)
            }
        }
        when (base) {
            is SaveLocation.Path -> {
                val fullPath = resolveSaveLocationPath(base.path, relativePath)
                deleteRecursively(fullPath)
            }
            is SaveLocation.TreeUri -> {
                runTreeUriCatching(base, requireWrite = true) { baseDir ->
                    if (relativePath.isEmpty()) {
                        // Safety guard: never delete the user-selected TreeUri root from app code.
                        Logger.w(
                            "AndroidFileSystem",
                            "Refusing to delete TreeUri base directory directly: ${base.uri}"
                        )
                        return@runTreeUriCatching Unit
                    }

                    val (parentDir, fileName) = findTreeParentDirectory(baseDir, relativePath) ?: return@runTreeUriCatching Unit
                    val target = findTreeChildForChange(parentDir, fileName) ?: return@runTreeUriCatching Unit
                    forgetTreeChild(parentDir, fileName)

                    if (!deleteDocumentRecursively(target)) {
                        throw IllegalStateException("Failed to delete: $relativePath")
                    }
                }
            }
            is SaveLocation.Bookmark -> {
                Result.failure(UnsupportedOperationException("Bookmark SaveLocation is not supported on Android"))
            }
        }
    }}

    // ========================================
    // Helper methods for DocumentFile navigation
    // ========================================

    private fun splitParentAndFileName(relativePath: String): Pair<String, String> =
        com.valoser.futacha.shared.util.splitParentAndFileName(relativePath)

    // FIX: DocumentFileナビゲーションのエラーハンドリングを強化
    private suspend fun navigateToDirectory(base: DocumentFile, relativePath: String): DocumentFile? {
        if (relativePath.isEmpty()) return base
        val segments = relativePath.split('/').filter { it.isNotBlank() }
        if (segments.size > SAF_TREE_NAVIGATION_MAX_DEPTH) {
            throw IllegalStateException("Directory path is too deep: $relativePath")
        }
        var current = base
        for ((index, segment) in segments.withIndex()) {
            coroutineContext.ensureActive()
            val next = findTreeChild(current, segment)
            if (next == null) {
                Logger.d("AndroidFileSystem", "Directory not found at segment[$index]: $segment (path: $relativePath)")
                return null
            }
            if (queryTreeDocument(next.uri)?.isDirectory != true) {
                Logger.w("AndroidFileSystem", "Path segment is not a directory at segment[$index]: $segment (path: $relativePath)")
                return null
            }
            current = next
        }
        return current
    }

    // FIX: ディレクトリ作成時のエラーメッセージを詳細化
    private suspend fun createOrNavigateToDirectory(base: DocumentFile, relativePath: String): DocumentFile {
        if (relativePath.isEmpty()) return base
        val segments = relativePath.split('/').filter { it.isNotBlank() }
        if (segments.size > SAF_TREE_NAVIGATION_MAX_DEPTH) {
            throw IllegalStateException("Directory path is too deep: $relativePath")
        }
        var current = base
        for ((index, segment) in segments.withIndex()) {
            coroutineContext.ensureActive()
            val existing = findTreeChild(current, segment)
            val parent = current
            val existingRow = existing?.let { queryTreeDocument(it.uri) }
            current = if (existing != null && existingRow?.isDirectory == true) {
                existing
            } else if (existing == null || existingRow == null) { // not there, or gone since it was listed
                (providerCall { parent.createDirectory(segment) }?.also { recordTreeChild(parent, segment, it) })
                    ?: throw IllegalStateException("Failed to create directory at segment[$index]: $segment (path: $relativePath, base: ${base.uri})")
            } else {
                throw IllegalStateException("Path segment exists but is not a directory at segment[$index]: $segment (path: $relativePath)")
            }
        }
        return current
    }

    private suspend fun deleteDocumentRecursively(target: DocumentFile): Boolean {
        val deadlineElapsedMillis = SystemClock.elapsedRealtime() + SAF_TREE_DELETE_MAX_DURATION_MILLIS
        val stack = ArrayDeque<Pair<DocumentFile, Boolean>>()
        val visitedUris = hashSetOf<String>()
        stack.add(target to false)
        var count = 0
        while (!stack.isEmpty()) {
            coroutineContext.ensureActive()
            if (SystemClock.elapsedRealtime() > deadlineElapsedMillis) {
                throw IllegalStateException("Timed out while deleting SAF tree item: ${target.uri}")
            }
            val (current, visitedChildren) = stack.removeLast()
            val uriKey = current.uri.toString()
            if (!visitedChildren) {
                if (!visitedUris.add(uriKey)) continue
                count += 1
                if (count > SAF_TREE_DELETE_MAX_ITEMS) {
                    throw IllegalStateException("Too many files while deleting SAF tree item: ${target.uri}")
                }
                // A document that cannot be asked about, or a folder that cannot be listed, is not taken for a file or
                // an empty folder: the delete stops and says it did not end.
                val row = runSuspendCatchingPreservingCancellation { queryTreeDocument(current.uri) }.getOrElse { return false }
                    ?: continue // gone already
                if (row.isDirectory) {
                    stack.add(current to true)
                    val children = runSuspendCatchingPreservingCancellation { listAllTreeChildren(current) }
                        .getOrElse { return false }
                    children.forEach { child -> stack.add(child to false) }
                    continue
                }
            }
            if (!providerCall { current.delete() }) {
                // Refused: done only when the provider answers that it is not there.
                val left = runSuspendCatchingPreservingCancellation { queryTreeDocument(current.uri) }.getOrElse { return false }
                if (left != null) return false
            }
        }
        return true
    }

    /**
     * FIX: 古い一時ファイルをクリーンアップ
     * アプリ起動時に呼び出して、前回のクラッシュなどで残った一時ファイルを削除
     *
     * 改善点:
     * - キャッシュディレクトリだけでなく、アプリデータディレクトリも検索
     * - 年齢ベースのクリーンアップ (1時間以上古いファイルのみ削除)
     * - 再帰的に検索して全ての一時ファイルを見つける
     */
    fun cleanupTempFiles(includeExternalStorage: Boolean = false): Result<Int> = runCatching {
        var deletedCount = 0
        val now = System.currentTimeMillis()
        val maxAgeMs = 60 * 60 * 1000L // 1時間
        val cleanupBudget = TempCleanupBudget(
            deadlineElapsedMillis = SystemClock.elapsedRealtime() + TEMP_CLEANUP_MAX_DURATION_MILLIS,
            maxEntries = TEMP_CLEANUP_MAX_ENTRIES
        )

        // Limit cleanup to app-owned roots. Never scan user-selected or public roots directly.
        val searchDirs = buildList {
            add(context.cacheDir)
            runCatching {
                add(File(getPrivateAppDataDirectory()))
            }.onFailure { e ->
                Logger.w("AndroidFileSystem", "Failed to access private app directory for cleanup: ${e.message}")
            }
            if (includeExternalStorage && isExternalStorageWritable()) {
                runCatching {
                    add(File(getPublicDocumentsDirectory()))
                    add(File(getPublicDownloadsDirectory()))
                }.onFailure { e ->
                    Logger.w("AndroidFileSystem", "Failed to access app-scoped external directories for cleanup: ${e.message}")
                }
            }
        }

        // FIX: 各ディレクトリを再帰的に検索
        searchDirs.forEach { dir ->
            if (dir.exists() && dir.isDirectory && !isSymbolicLink(dir)) {
                deletedCount += cleanupTempFilesRecursive(
                    directory = dir,
                    now = now,
                    maxAgeMs = maxAgeMs,
                    currentDepth = 0,
                    maxDepth = 3,
                    budget = cleanupBudget
                )
            }
        }

        // Pictures picked several at once wait in their own folder under names the scan above does not take; a pick the
        // process ended left them there, before their location strip, until the next multiple pick (audit 2026-12-08 G23).
        deletedCount += runCatching {
            PickedPicture.sweep(File(context.cacheDir, PICKED_PICTURES_DIRECTORY), nowMillis = now)
        }.getOrDefault(0)

        if (deletedCount > 0) {
            Logger.i("AndroidFileSystem", "Cleaned up $deletedCount temp files")
        }
        deletedCount
    }

    /**
     * FIX: ディレクトリを再帰的に検索して古い一時ファイルを削除
     */
    private fun cleanupTempFilesRecursive(
        directory: File,
        now: Long,
        maxAgeMs: Long,
        currentDepth: Int,
        maxDepth: Int,
        budget: TempCleanupBudget
    ): Int {
        var deletedCount = 0
        if (budget.isExhausted()) return deletedCount

        runCatching {
            directory.listFiles()?.forEach { file ->
                if (!budget.tryConsumeEntry()) return@forEach
                try {
                    if (file.isFile && file.name.startsWith("tmp_") && file.name.endsWith(".tmp")) {
                        // FIX: 年齢チェック - 1時間以上古いファイルのみ削除
                        val age = now - file.lastModified()
                        if (age > maxAgeMs) {
                            if (file.delete()) {
                                deletedCount++
                                Logger.d("AndroidFileSystem", "Deleted old temp file: ${file.absolutePath} (age: ${age / 1000}s)")
                            } else {
                                Logger.w("AndroidFileSystem", "Failed to delete temp file: ${file.absolutePath}")
                            }
                        }
                    } else if (file.isDirectory && !isSymbolicLink(file)) {
                        // 再帰的に検索 (最大3レベルまで、無限再帰を防ぐ)
                        if (currentDepth < maxDepth) {
                            deletedCount += cleanupTempFilesRecursive(
                                directory = file,
                                now = now,
                                maxAgeMs = maxAgeMs,
                                currentDepth = currentDepth + 1,
                                maxDepth = maxDepth,
                                budget = budget
                            )
                        }
                    }
                } catch (e: Exception) {
                    Logger.w("AndroidFileSystem", "Error processing file during cleanup: ${file.absolutePath} - ${e.message}")
                }
            }
        }.onFailure { e ->
            Logger.w("AndroidFileSystem", "Error listing files in ${directory.absolutePath}: ${e.message}")
        }

        return deletedCount
    }

    private class TempCleanupBudget(
        private val deadlineElapsedMillis: Long,
        private val maxEntries: Int
    ) {
        private var examinedEntries = 0

        fun isExhausted(): Boolean =
            examinedEntries >= maxEntries || SystemClock.elapsedRealtime() >= deadlineElapsedMillis

        fun tryConsumeEntry(): Boolean {
            if (isExhausted()) return false
            examinedEntries += 1
            return true
        }
    }

}

/** One save's SAF folder listings; see [TreeChildIndex] and FileSystem.saveBatchContext. */
internal class SafTreeIndex : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<SafTreeIndex>

    val listings = TreeChildIndex<DocumentFile>()

    /** The documents this save created, by URI (L169). */
    val created: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()
}

/**
 * A byte buffer sized from the file's length, which asks [HeapHeadroom] before every array it makes: the first one, each
 * growth (a file longer than it said, or one that did not say), and the trimmed copy of one shorter than it said. Any of
 * these could hold two arrays of nearly the file's size at once and run a small heap out; now such a read fails with
 * the not-enough-memory message instead. When the file is as long as it said, its bytes are given without a copy.
 * Never more than [MAX_FILE_SYSTEM_FILE_SIZE].
 */
internal class SizedByteOutput(expectedSize: Long) {
    private var buf: ByteArray = expectedSize.coerceIn(0L, MAX_FILE_SYSTEM_FILE_SIZE).let { size ->
        if (size == 0L) ByteArray(UNKNOWN_SIZE_START) else {
            HeapHeadroom.require(size)
            ByteArray(size.toInt())
        }
    }
    private var count = 0

    fun write(bytes: ByteArray, offset: Int, length: Int) {
        val needed = count.toLong() + length
        validateFileSystemSize(needed, "file")
        if (needed > buf.size) {
            val grown = maxOf(needed, minOf(buf.size * 2L, MAX_FILE_SYSTEM_FILE_SIZE))
            HeapHeadroom.require(grown)
            buf = buf.copyOf(grown.toInt())
        }
        bytes.copyInto(buf, count, offset, offset + length)
        count += length
    }

    fun bytes(): ByteArray {
        if (count == buf.size) return buf
        HeapHeadroom.require(count.toLong())
        return buf.copyOf(count)
    }

    private companion object {
        const val UNKNOWN_SIZE_START = 8 * 1024
    }
}
