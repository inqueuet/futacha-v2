package com.valoser.futacha.shared.util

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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
class AndroidFileSystem(
    private val context: Context
) : FileSystem {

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

    private suspend fun <T> withSafWriteTimeout(block: suspend () -> T): T {
        return try {
            withTimeout(SAF_WRITE_TIMEOUT_MILLIS) {
                awaitSafProviderCall(block)
            }
        } catch (e: TimeoutCancellationException) {
            throw SaveProviderTimeoutException(
                "保存先プロバイダの応答待ちがタイムアウトしました。保存先フォルダを選び直すか、別の保存先を試してください。",
                e
            )
        }
    }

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

            // FIX: アトミック書き込み - 一時ファイルに書き込んでからrenameすることで、
            // 書き込み中のクラッシュでファイルが破損することを防ぐ
            val tmpFile = File.createTempFile("tmp_", ".tmp", file.parentFile)
            try {
                FileOutputStream(tmpFile, false).use { output ->
                    output.write(bytes)
                    output.flush()
                    output.fd.sync()
                }
                // POSIX rename replaces an existing destination atomically as long
                // as both paths are on the same filesystem. The temp file is
                // deliberately created beside the destination for that guarantee.
                Os.rename(tmpFile.absolutePath, file.absolutePath)
            } catch (e: Exception) {
                // FIX: エラー発生時は一時ファイルを即座にクリーンアップ
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
                throw e
            } finally {
                // FIX: 念のため再度チェック（renameが成功していれば存在しないはず）
                if (tmpFile.exists()) {
                    val deleted = tmpFile.delete()
                    if (!deleted) {
                        Logger.w("AndroidFileSystem", "Failed to delete temp file: ${tmpFile.absolutePath}. It will be cleaned up by periodic cleanup.")
                    }
                }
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

    override suspend fun writeString(path: String, content: String): Result<Unit> = withContext(Dispatchers.IO) {
        // FIX: 入力検証はwriteBytesで実行される
        // writeBytes uses atomic write, so we delegate to it
        writeBytes(path, content.toByteArray(Charsets.UTF_8))
    }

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
                val input = runInterruptible {
                    if (path.startsWith("content://")) context.contentResolver.openInputStream(path.toUri())
                    else File(resolveAbsolutePath(path)).inputStream()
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

    private fun requireTreeBaseDirectory(
        base: SaveLocation.TreeUri,
        requireWrite: Boolean = false
    ): DocumentFile {
        val treeUri = base.uri.toUri()
        val baseDir = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw PermissionRevokedException(
                "Cannot resolve tree URI: ${base.uri}. Please select the folder again."
            )
        if (requireWrite && !baseDir.canWrite()) {
            throw PermissionRevokedException(
                "Write permission lost for tree URI: ${base.uri}. Please select the folder again."
            )
        }
        return baseDir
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

    private suspend fun resolveTreeParentDirectory(
        baseDir: DocumentFile,
        relativePath: String,
        createDirectories: Boolean
    ): Pair<DocumentFile, String> {
        val (parentPath, fileName) = splitParentAndFileName(relativePath)
        val parentDir = when {
            parentPath.isEmpty() -> baseDir
            createDirectories -> createOrNavigateToDirectory(baseDir, parentPath)
            else -> navigateToDirectory(baseDir, parentPath)
                ?: throw IllegalStateException("Directory not found: $parentPath")
        }
        return parentDir to fileName
    }

    private suspend fun findOrCreateTreeFile(
        parentDir: DocumentFile,
        fileName: String
    ): DocumentFile {
        val existing = findTreeChildForChange(parentDir, fileName)
        return existing?.takeIf { file -> !runInterruptible { file.isDirectory } }
            ?: (runInterruptible { parentDir.createFile("application/octet-stream", fileName) }
                ?.also { created ->
                    recordTreeChild(parentDir, fileName, created)
                    coroutineContext[SafTreeIndex]?.created?.put(created.uri.toString(),
                        runInterruptible { created.name } ?: fileName)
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
            val (parentDir, fileName) = resolveTreeParentDirectory(baseDir, relativePath, createDirectories = true)
            val file = findOrCreateTreeFile(parentDir, fileName)
            return runInterruptible { context.contentResolver.openOutputStream(file.uri, mode) }
                ?: throw IllegalStateException("Failed to open output stream for ${file.uri}")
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
        val index = coroutineContext[SafTreeIndex] ?: return runInterruptible { parent.findFile(name) }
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
        if (coroutineContext[SafTreeIndex] == null) {
            return try {
                listTreeChildren(parent, setOf(name))[name]
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runInterruptible { parent.findFile(name) }
            }
        }
        val listed = findTreeChild(parent, name) ?: return null
        // A document this save created for [name] is its file even when the provider named it differently (tidied
        // the name, numbered a duplicate) (L169); only a document found by listing must still have [name].
        val actualName = runInterruptible { listed.name }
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

    /** One provider query for all children of [parent], keyed by display name (first match wins). */
    private suspend fun listTreeChildren(
        parent: DocumentFile,
        requestedNames: Set<String>? = null
    ): Map<String, DocumentFile> = runInterruptible {
        val parentUri = parent.uri
        val childrenUri = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
            parentUri, android.provider.DocumentsContract.getDocumentId(parentUri)
        )
        val children = linkedMapOf<String, DocumentFile>()
        // A null cursor means the provider failed. Reading it as "no children" made missing
        // files look absent (and the listing was cached as such for the whole save).
        (context.contentResolver.query(
            childrenUri,
            arrayOf(
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME
            ),
            null, null, null
        ) ?: throw java.io.IOException("Document provider returned no cursor for $childrenUri")).use { cursor ->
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
        return context.contentResolver.openInputStream(file.uri)?.use { input ->
            val output = SizedByteOutput(file.length())
            val buffer = ByteArray(8192)
            var totalRead = 0L
            var zeroReadCount = 0
            while (true) {
                coroutineContext.ensureActive()
                val read = withTimeoutOrNull(SAF_READ_IDLE_TIMEOUT_MILLIS) {
                    runInterruptible {
                        input.read(buffer)
                    }
                } ?: throw IllegalStateException("Read timed out while loading file: $fileName")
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
        } ?: throw IllegalStateException("Failed to open input stream for ${file.uri}")
    }

    // ========================================
    // SaveLocation-based implementations
    // ========================================

    override suspend fun createDirectory(base: SaveLocation, relativePath: String): Result<Unit> = withContext(Dispatchers.IO) {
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
    }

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
                        val (parentDir, fileName) = resolveTreeParentDirectory(
                            baseDir = baseDir,
                            relativePath = relativePath,
                            createDirectories = true
                        )
                        val file = findOrCreateTreeFile(parentDir, fileName)
                        val existingSize = runInterruptible { file.length() }
                        require(existingSize <= Long.MAX_VALUE - bytes.size.toLong()) { "file size overflow" }
                        validateFileSize(existingSize + bytes.size.toLong(), "file")
                        val output = runInterruptible {
                            context.contentResolver.openOutputStream(file.uri, "wa")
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
                val (parentDir, fileName) = resolveTreeParentDirectory(baseDir, relativePath, createDirectories = false)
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
                    resolveTreeParentDirectory(baseDir, relativePath, createDirectories = true)
                }
                val created = withSafWriteTimeout {
                    runInterruptible { parentDir.createFile("application/octet-stream", fileName) }
                } ?: throw IllegalStateException("Failed to create file: $fileName")
                if (withSafWriteTimeout { runInterruptible { created.name } } != fileName) {
                    withContext(NonCancellable) {
                        runCatching { withSafWriteTimeout { runInterruptible { created.delete() } } }
                            .onFailure { Logger.w("AndroidFileSystem", "Could not remove the document the provider renamed: ${it.message}") }
                    }
                    return@runTreeUriCatching false
                }
                recordTreeChild(parentDir, fileName, created)
                try {
                    val output = withSafWriteTimeout {
                        runInterruptible { context.contentResolver.openOutputStream(created.uri, "w") }
                    } ?: throw IllegalStateException("Failed to open output stream for ${created.uri}")
                    withFileWriteCompletion(close = { withSafWriteTimeout { runInterruptible { output.close() } } }) {
                        block(streamSink(output, timed = true, created.uri.toString()))
                        withSafWriteTimeout { runInterruptible { output.flush() } }
                    }
                    // Asked of the document by its own address: one another app removed meanwhile did not keep the write.
                    if (!withSafWriteTimeout { runInterruptible { created.exists() } }) {
                        throw java.io.IOException("The document made for $relativePath is gone")
                    }
                } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // removed for every cause, then rethrown
                    // The document this call made, by its own address: another app's file under the name is not it.
                    withContext(NonCancellable) {
                        runCatching { withSafWriteTimeout { runInterruptible { created.delete() } } }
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
                    resolveTreeParentDirectory(baseDir = baseDir, relativePath = fromRelative, createDirectories = false)
                }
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
                val actualName = source.name ?: targetName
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
                val (parent, name) = resolveTreeParentDirectory(directory, relativePath, false)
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
                    val (parentDir, fileName) = resolveTreeParentDirectory(
                        baseDir = baseDir,
                        relativePath = relativePath,
                        createDirectories = false
                    )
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
                    val (parentDir, fileName) = resolveTreeParentDirectory(
                        baseDir = baseDir,
                        relativePath = relativePath,
                        createDirectories = false
                    )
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
                        return@withContext baseDir.exists()
                    }

                    val (parentDir, fileName) = resolveTreeParentDirectory(
                        baseDir = baseDir,
                        relativePath = relativePath,
                        createDirectories = false
                    )
                    findTreeChild(parentDir, fileName)?.exists() ?: false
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
                    val (parentDir, fileName) = resolveTreeParentDirectory(
                        baseDir = baseDir,
                        relativePath = relativePath,
                        createDirectories = false
                    )
                    findTreeChild(parentDir, fileName)?.length() ?: 0L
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

    private suspend fun queryTreeChildNames(parent: DocumentFile): List<String> = runInterruptible {
        val parentUri = parent.uri
        val childrenUri = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
            parentUri, android.provider.DocumentsContract.getDocumentId(parentUri)
        )
        val names = mutableListOf<String>()
        val cursor = context.contentResolver.query(
            childrenUri,
            arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        ) ?: throw java.io.IOException("Document provider returned no cursor for $childrenUri")
        cursor.use {
            while (it.moveToNext()) {
                it.getString(0)?.let(names::add)
            }
        }
        names
    }

    @IgnorableReturnValue // clean-up; a delete that must happen reads its Result (getOrThrow)
    override suspend fun delete(base: SaveLocation, relativePath: String): Result<Unit> = withContext(Dispatchers.IO) {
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

                    val (parentDir, fileName) = resolveTreeParentDirectory(
                        baseDir = baseDir,
                        relativePath = relativePath,
                        createDirectories = false
                    )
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
    }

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
            if (!runInterruptible { next.isDirectory }) {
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
            current = if (existing != null && runInterruptible { existing.isDirectory }) {
                existing
            } else if (existing == null) {
                (runInterruptible { parent.createDirectory(segment) }?.also { recordTreeChild(parent, segment, it) })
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
                if (runInterruptible { current.isDirectory }) {
                    stack.add(current to true)
                    val children = runCatching { runInterruptible { current.listFiles() } }
                        .getOrElse { emptyArray() }
                    children.forEach { child -> stack.add(child to false) }
                    continue
                }
            }
            if (!runInterruptible { current.delete() } && runInterruptible { current.exists() }) {
                return false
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
