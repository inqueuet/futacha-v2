package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import android.content.Context
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

interface FileWriteSink {
    suspend fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size)

    /**
     * Who the file being written is, where the storage can tell ([FileSystem.fileIdentity] answers the same of it
     * while it is under its name): a file another app makes under the name later is someone else. Null where unknown.
     */
    val identity: String? get() = null
}

interface FileReadSource {
    /** Returns -1 at EOF. The supplied buffer is owned by the caller. */
    suspend fun read(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): Int
}

/**
 * Waits through reads that give nothing: [read] is called again after a short wait while it returns 0, and a source that
 * gives nothing [MAX_EMPTY_READS] times in a row (about 5 seconds) fails with an [IOException]. A loop that went on
 * while a source kept returning 0 never reached its limit nor the end, and never returned. Gives what [read] gives.
 */
suspend fun readWaitingThroughEmptyReads(read: suspend () -> Int): Int {
    var empty = 0
    while (true) {
        val count = read()
        if (count != 0) return count
        if (++empty >= MAX_EMPTY_READS) throw IOException("読み込みが進まないため中止しました")
        kotlinx.coroutines.delay(EMPTY_READ_WAIT_MILLIS)
    }
}

/** [FileReadSource.read] with [readWaitingThroughEmptyReads] (for a non-empty [length]). */
suspend fun FileReadSource.readSome(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): Int =
    if (length == 0) 0 else readWaitingThroughEmptyReads { read(bytes, offset, length) }

/**
 * [readWaitingThroughEmptyReads] for a blocking stream: waits through reads that give nothing (a stream against its
 * contract) and fails after [MAX_EMPTY_READS] of them in a row. Call it off the main thread.
 */
fun readBlockingWaitingThroughEmptyReads(read: () -> Int): Int {
    var empty = 0
    while (true) {
        val count = read()
        if (count != 0) return count
        if (++empty >= MAX_EMPTY_READS) throw IOException("読み込みが進まないため中止しました")
        Thread.sleep(EMPTY_READ_WAIT_MILLIS)
    }
}

const val MAX_EMPTY_READS = 200
const val EMPTY_READ_WAIT_MILLIS = 25L

/**
 * プラットフォーム非依存のファイルシステムインターフェース
 *
 * FIX: Result型の適切な使用について
 * - すべてのI/O操作はResult<T>を返します
 * - 呼び出し元は必ず.getOrThrow()、.getOrElse()、.onFailure()などで結果を処理してください
 * - Result型を無視すると、エラーが見逃され、データ破損の原因となります
 * - 例: fileSystem.writeBytes(path, data).getOrThrow() // 正しい
 * - 例: fileSystem.writeBytes(path, data) // 間違い - 結果を無視している
 *
 * ## 安全性チェックのガイドライン：
 *
 * ### 1. 入力検証
 * - パスは空文字列でないことを確認
 * - パスにnull文字(\u0000)が含まれていないか確認
 * - パストラバーサル攻撃（../）を防ぐ
 * - ファイル名の長さ制限（255文字以下）
 *
 * ### 2. サイズ制限
 * - ファイルサイズの上限チェック（MAX_FILE_SIZE）
 * - ディレクトリの合計サイズチェック
 * - 整数オーバーフロー防止（Long.MAX_VALUE超過）
 *
 * ### 3. エラーハンドリング
 * - 権限エラー（PermissionRevokedException）の適切な処理
 * - ディスク容量不足の検出と対応
 * - I/O例外の詳細なログ記録
 *
 * ### 4. リソース管理
 * - 一時ファイルの確実なクリーンアップ
 * - ファイルハンドルのリーク防止
 * - メモリマップドファイルの適切な解放
 */
@MustUseReturnValues
interface FileSystem {
    /**
     * Resolve a saved file for native sharing without guessing document provider IDs. A file system of folders only
     * answers with [resolvePathSavedFile].
     */
    suspend fun resolveSavedFile(base: SaveLocation, relativePath: String): Result<String>

    /**
     * ディレクトリを作成
     * @param path ディレクトリパス
     */
    suspend fun createDirectory(path: String): Result<Unit>

    /**
     * ファイルにバイト配列を書き込み
     * @param path ファイルパス
     * @param bytes 書き込むデータ
     */
    suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit>

    /**
     * ファイルにバイト配列を追記
     * @param path ファイルパス
     * @param bytes 追記するデータ
     */
    suspend fun appendBytes(path: String, bytes: ByteArray): Result<Unit>

    /**
     * ファイルを1回だけ開いてバイトストリームを書き込み
     * @param path ファイルパス
     * @param block 書き込み先シンク
     */
    suspend fun writeByteStream(path: String, block: suspend (FileWriteSink) -> Unit): Result<Unit>

    /**
     * ファイルに文字列を書き込み
     * @param path ファイルパス
     * @param content 書き込む文字列
     */
    suspend fun writeString(path: String, content: String): Result<Unit>

    /**
     * ファイルからバイト配列を読み込み
     * @param path ファイルパス
     */
    suspend fun readBytes(path: String): Result<ByteArray>

    /**
     * Streams a file without holding it whole (12-B4: the whole-file default moved to the tests'
     * `WholeReadFileSystemDefaults`, so a platform cannot leave it in place by mistake).
     */
    suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T>

    /** Streams a file of a save location (audit 25: archiving a saved thread no longer holds each media file whole). */
    suspend fun <T> readByteStream(
        base: SaveLocation,
        relativePath: String,
        block: suspend (FileReadSource) -> T
    ): Result<T>

    /**
     * ファイルから文字列を読み込み
     * @param path ファイルパス
     */
    suspend fun readString(path: String): Result<String>

    /**
     * ファイルまたはディレクトリを削除
     * @param path ファイル/ディレクトリパス
     */
    @IgnorableReturnValue // clean-up; a delete that must happen reads its Result (getOrThrow)
    suspend fun delete(path: String): Result<Unit>

    /**
     * ディレクトリを再帰的に削除
     * @param path ディレクトリパス
     */
    @IgnorableReturnValue // clean-up; a delete that must happen reads its Result (getOrThrow)
    suspend fun deleteRecursively(path: String): Result<Unit>

    /**
     * ファイルまたはディレクトリが存在するか確認
     * @param path ファイル/ディレクトリパス
     *
     * Throws when the lookup itself fails: "false" means only "not there". Where the answer leads to removing or dropping
     * something, ask [presence], which tells the three answers apart.
     *
     * FIX: パフォーマンス注意事項
     * - この操作はI/Oスレッドで実行されますが、頻繁な呼び出しはパフォーマンスに影響します
     * - 可能な限り、複数のファイルチェックをバッチ処理してください
     * - ループ内での連続呼び出しは避けてください
     */
    suspend fun exists(path: String): Boolean

    /**
     * 12-S2: when the file at [path] last changed (epoch millis), or null when there is no such file or the time is not
     * known. Only spares reads (the auto-save folders' identities, design part 2 4-5); null makes the caller read.
     */
    suspend fun lastModifiedMillis(path: String): Long? = null

    /**
     * ファイルサイズを取得
     * @param path ファイルパス
     *
     * 0 when there is no such file. Throws when the lookup itself fails: a failed lookup read as 0 took a file for
     * missing or empty. Where an unknown size is fine, [getFileSizeOrUnknown].
     */
    suspend fun getFileSize(path: String): Long

    /**
     * ディレクトリ内のファイル一覧を取得
     * @param directory ディレクトリパス
     *
     * Empty when there is no such folder. Throws when the lookup itself fails: a failed listing read as an empty folder
     * rebuilt the history from nothing over the one there. Where nothing is the safe reading, [listFilesOrNothing].
     */
    suspend fun listFiles(directory: String): List<String>

    /**
     * アプリ専用データディレクトリの絶対パスを取得
     */
    fun getAppDataDirectory(): String

    /**
     * 相対パスを絶対パスに変換
     * @param relativePath 相対パス
     */
    fun resolveAbsolutePath(relativePath: String): String

    // ========================================
    // SaveLocation-based APIs
    // ========================================

    /**
     * ディレクトリを作成 (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス (空文字列の場合はベースディレクトリを作成)
     */
    suspend fun createDirectory(base: SaveLocation, relativePath: String = ""): Result<Unit>

    /**
     * ファイルにバイト配列を書き込み (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス (ファイル名を含む)
     * @param bytes 書き込むデータ
     */
    suspend fun writeBytes(base: SaveLocation, relativePath: String, bytes: ByteArray): Result<Unit>

    /**
     * ファイルにバイト配列を追記 (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス (ファイル名を含む)
     * @param bytes 追記するデータ
     */
    suspend fun appendBytes(base: SaveLocation, relativePath: String, bytes: ByteArray): Result<Unit>

    /**
     * ファイルを1回だけ開いてバイトストリームを書き込み (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス (ファイル名を含む)
     * @param block 書き込み先シンク
     */
    suspend fun writeByteStream(
        base: SaveLocation,
        relativePath: String,
        block: suspend (FileWriteSink) -> Unit
    ): Result<Unit>

    /**
     * ファイルに文字列を書き込み (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス (ファイル名を含む)
     * @param content 書き込む文字列
     */
    suspend fun writeString(base: SaveLocation, relativePath: String, content: String): Result<Unit>

    /**
     * ファイルからバイト配列を読み込み (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス
     */
    suspend fun readBytes(base: SaveLocation, relativePath: String): Result<ByteArray>

    /**
     * ファイルから文字列を読み込み (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス (ファイル名を含む)
     */
    suspend fun readString(base: SaveLocation, relativePath: String): Result<String>

    /**
     * ファイルまたはディレクトリが存在するか確認 (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス (空文字列の場合はベース自体を確認)
     *
     * Throws when the lookup itself fails (as [exists] by path); see [presence].
     */
    suspend fun exists(base: SaveLocation, relativePath: String = ""): Boolean

    /**
     * ファイルサイズを取得 (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス
     *
     * As [getFileSize] by path: 0 when there is no such file, a throw when the lookup fails.
     */
    suspend fun getFileSize(base: SaveLocation, relativePath: String): Long

    /**
     * ディレクトリ内の直下ファイル/ディレクトリ名一覧を取得 (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param directory ベースからの相対ディレクトリ
     *
     * As [listFiles] by path: empty when there is no such folder, a throw when the lookup fails.
     */
    suspend fun listFiles(base: SaveLocation, directory: String = ""): List<String>

    /**
     * Like [listFiles], but a failure of the storage provider is thrown instead of being
     * reported as an empty folder, so a caller can tell "nothing there" from "could not
     * look". Cancellation is always rethrown.
     */
    suspend fun listFilesOrThrow(base: SaveLocation, directory: String = ""): List<String>

    /**
     * ファイルまたはディレクトリを削除 (SaveLocation版)
     * @param base ベース保存先 (Path/TreeUri/Bookmark)
     * @param relativePath ベースからの相対パス (空文字列の場合はベース自体を削除)
     */
    @IgnorableReturnValue // clean-up; a delete that must happen reads its Result (getOrThrow)
    suspend fun delete(base: SaveLocation, relativePath: String = ""): Result<Unit>

    /**
     * Makes [toPath] hold the bytes of [fromPath], preferring a hard link so a
     * new auto-save generation can take over media without copying or
     * downloading. The source is never modified; thread-save writers delete a
     * media file before rewriting it, so a shared link is not written in place.
     */
    suspend fun linkOrCopy(fromPath: String, toPath: String): Result<Unit>

    /**
     * Context to run one multi-file save in. Android adds a per-save index of
     * SAF folder listings so writing N files does not list the folder N times;
     * other file systems need nothing.
     */
    fun saveBatchContext(): kotlin.coroutines.CoroutineContext = kotlin.coroutines.EmptyCoroutineContext

    /** Whether [replaceAtomically] works for this location. */
    fun supportsAtomicReplace(base: SaveLocation): Boolean = false

    /**
     * Moves [fromRelative] over [toRelative] in one step; both are in the same
     * directory. Only called when [supportsAtomicReplace] is true.
     */
    suspend fun replaceAtomically(base: SaveLocation, fromRelative: String, toRelative: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("Atomic replace is not supported here"))

    /**
     * Renames [fromRelative] to the unused name [toRelative] in the same directory. The answer says what happened, so
     * a caller never takes one case for another: [RenameOutcome.Renamed] with the resulting path (a provider may adjust
     * the name), [RenameOutcome.Taken] when a file is at [toRelative], [RenameOutcome.Unsupported] when this storage
     * cannot rename there. Nothing changes unless it is renamed; a failure (I/O, permission) is a failed [Result].
     */
    suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String): Result<RenameOutcome> =
        Result.success(RenameOutcome.Unsupported)

    /**
     * Makes a file at [relativePath] only if no file is there, in one step (another save or app making the name at the
     * same moment cannot be taken for a free name), and writes [block] into that very file: the file made is held, not
     * looked up again by its name, so another app that swaps the name meanwhile never has its file written or removed.
     * A write that fails (or is cancelled) removes the file this call made, and only it. True when this call made and
     * wrote it; false when the name is taken (nothing changes then). A chosen folder on Android keeps the document only
     * when the provider gave it this very name. The parent folders are made as needed. Used by [writeNewByteStream].
     */
    suspend fun writeIntoNewFile(base: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Boolean>

    /**
     * Who the file under [relativePath] is (a document's address, a file's device and inode), as the sink of
     * [writeIntoNewFile] said of the file it made; null when none is there or the storage cannot tell. Same bytes say
     * nothing of who made a file: this does. Fails when the lookup fails.
     */
    suspend fun fileIdentity(base: SaveLocation, relativePath: String): String? = null
}

/*
 * The steps made of several calls are extensions, never members of [FileSystem] (a structural test keeps it so): a
 * member with a body is forwarded whole by a wrapper written "FileSystem by delegate", so the wrapper's own versions of
 * the calls inside (a test's fault on writeByteStream, a counter) were skipped without a sign. An extension always calls
 * the wrapper. Members with a body may only answer a constant.
 */

/**
 * Writes [relativePath] only as a file this call makes ([FileSystem.createNewFile]). Returns the path written, or null
 * when the name is taken (nothing is written then and the file there is left alone). A failed or cancelled write
 * removes only the file this call made.
 *
 * It keeps no write record, so a process killed while it writes leaves a cut file under the final name that the next
 * start cannot tell from a whole one. It is only a step of the forms that keep one ([writeNewFile] and the copy of
 * [writeByteStreamReplacing]), which say who the made file is before its first byte; nothing else may save with it
 * (internal, and FileSystemArchitectureTest.aMadeFileIsWrittenOnlyUnderAWriteRecord).
 */
internal suspend fun FileSystem.writeNewByteStream(
    base: SaveLocation,
    relativePath: String,
    block: suspend (FileWriteSink) -> Unit
): Result<String?> = runSuspendCatchingPreservingCancellation {
    if (!writeIntoNewFile(base, relativePath, block).getOrThrow()) return@runSuspendCatchingPreservingCancellation null
    relativePath
}

/** [FileSystem.resolveSavedFile] of a file system of folders only: the absolute path of a file in a [SaveLocation.Path]. */
/**
 * What a lookup found: the file is there, is not there, or the lookup failed and nobody knows. A failed lookup used to
 * read as "not there", and what came next removed the file that was there (a thread save cleared the name before its
 * download; the history dropped an entry it could not read, and its next write removed the file).
 */
sealed interface FilePresence {
    data object Exists : FilePresence
    data object Missing : FilePresence
    data class Unknown(val cause: Throwable) : FilePresence
}

/** [FileSystem.exists] with a failed lookup kept apart from "not there". */
suspend fun FileSystem.presence(path: String): FilePresence =
    runSuspendCatchingPreservingCancellation { exists(path) }
        .fold({ if (it) FilePresence.Exists else FilePresence.Missing }, { FilePresence.Unknown(it) })

/** [FileSystem.exists] in a [SaveLocation], with a failed lookup kept apart from "not there". */
suspend fun FileSystem.presence(base: SaveLocation, relativePath: String = ""): FilePresence =
    runSuspendCatchingPreservingCancellation { exists(base, relativePath) }
        .fold({ if (it) FilePresence.Exists else FilePresence.Missing }, { FilePresence.Unknown(it) })

/**
 * [FileSystem.listFiles] with a failed listing read as an empty folder. Only where nothing is the safe reading: a sweep
 * that then removes nothing, a list shown to the person, a count. Never where the answer decides what is written or
 * removed.
 */
suspend fun FileSystem.listFilesOrNothing(directory: String): List<String> =
    runSuspendCatchingPreservingCancellation { listFiles(directory) }
        .onFailure { Logger.w("FileSystem", "Could not list $directory; taken as nothing: ${it.message}") }
        .getOrDefault(emptyList())

/** [listFilesOrNothing] in a [SaveLocation]. */
suspend fun FileSystem.listFilesOrNothing(base: SaveLocation, directory: String = ""): List<String> =
    runSuspendCatchingPreservingCancellation { listFiles(base, directory) }
        .onFailure { Logger.w("FileSystem", "Could not list $directory; taken as nothing: ${it.message}") }
        .getOrDefault(emptyList())

/**
 * [FileSystem.getFileSize], or -1 (the size not known) when the lookup fails. Only where a size is a hint: a buffer's
 * first size, a check a bounded read makes again, a number shown.
 */
suspend fun FileSystem.getFileSizeOrUnknown(path: String): Long =
    runSuspendCatchingPreservingCancellation { getFileSize(path) }.getOrDefault(-1L)

/** [getFileSizeOrUnknown] in a [SaveLocation]. */
suspend fun FileSystem.getFileSizeOrUnknown(base: SaveLocation, relativePath: String): Long =
    runSuspendCatchingPreservingCancellation { getFileSize(base, relativePath) }.getOrDefault(-1L)

fun FileSystem.resolvePathSavedFile(base: SaveLocation, relativePath: String): String {
    require(relativePath.isNotBlank() && !relativePath.startsWith('/') && relativePath.split('/').none { it == ".." })
    val path = (base as? SaveLocation.Path)?.path ?: error("この保存先のファイルを開けません")
    return resolveAbsolutePath(path).trimEnd('/') + "/" + relativePath
}

/**
 * Exception thrown when DocumentFile permissions have been revoked
 * FIX: ユーザーに適切なエラーメッセージを提供するための専用例外クラス
 */
class PermissionRevokedException(message: String, cause: Throwable? = null) : IOException(message, cause)

class SaveProviderTimeoutException(message: String, cause: Throwable? = null) : IOException(message, cause)


/**
 * プラットフォーム固有のFileSystem実装を取得
 */
/** What [FileSystem.renameIfAbsent] did. Each case asks for something different of the caller. */
sealed interface RenameOutcome {
    /** The file is now at [path] (a provider may have adjusted the name) and no longer at its old name. */
    data class Renamed(val path: String) : RenameOutcome
    /** A file is at the target name; nothing changed. That file belongs to someone else: never write over it. */
    data object Taken : RenameOutcome
    /** This storage cannot rename here (a provider without rename); nothing changed. */
    data object Unsupported : RenameOutcome
}

fun createFileSystem(platformContext: Context? = null): FileSystem {
    require(platformContext != null) { "Android requires Context" }
    return AndroidFileSystem(platformContext.applicationContext)
}
