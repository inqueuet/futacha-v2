package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.ui.rememberNewestCall
import com.valoser.futacha.shared.util.closeOffTheCallersThread
import com.valoser.futacha.shared.util.keepOpened
import com.valoser.futacha.shared.util.readBytesWithin
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.mode.rememberExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.util.ImageData
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import com.valoser.futacha.shared.util.LatestPickedRead
import kotlinx.coroutines.withContext


/**
 * Lets the person choose an MHT file in the files app and hands back its bytes (name in `fileName`).
 * The first value returned is what to call to open the chooser. Used by ふたばー風モード only.
 */
@Composable
internal fun rememberFutaberMhtPickerLauncher(
    onSelected: (ImageData) -> Unit,
    onError: (String) -> Unit
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnSelected = rememberUpdatedState(onSelected)
    val currentOnError = rememberUpdatedState(onError)
    val reads = androidx.compose.runtime.remember(scope) { LatestPickedRead(scope) }
    val launcher = rememberExperienceProfileActivityResultLauncher(ActivityResultContracts.OpenDocument()) { uri, _ ->
        uri ?: return@rememberExperienceProfileActivityResultLauncher
        reads.start { isLatest ->
            try {
                // On a worker of its own: a newer pick or a screen closing stops the other app's query and read
                // instead of waiting on them (OutsideDocuments). An app that gives nothing any more is told as a failure:
                // nothing on the screen says a file is being read, so nobody would stop it.
                val picked = com.valoser.futacha.shared.util.outsideCall(com.valoser.futacha.shared.util.OUTSIDE_DOCUMENT_WAIT) {
                    var name: String? = null
                    var declaredSize = -1L
                    runInterruptible { query(context.contentResolver, uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)) { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) declaredSize = cursor.getLong(sizeIndex)
                        }
                    } }
                    // The size the provider reports is checked before anything is read, so a file that is too big is refused at once.
                    if (declaredSize > FUTABER_MHT_MAX_READ_BYTES) error(FUTABER_MHT_TOO_LARGE_MESSAGE)
                    if (declaredSize == 0L) error("ファイルが空です")
                    val bytes = keepOpened<java.io.InputStream>(::closeOffTheCallersThread) { runInterruptible { open(context.contentResolver, uri)?.let(::keep) } }?.use { input -> readMhtLimited(input, declaredSize, context.cacheDir) }
                        ?: error("ファイルを読み込めませんでした")
                    ImageData(bytes, name.orEmpty().ifBlank { "thread.mht" }, isHandwriting = false)
                }.getOrThrow()
                if (isLatest()) currentOnSelected.value(picked)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                if (isLatest()) currentOnError.value(com.valoser.futacha.shared.util.NOT_ENOUGH_MEMORY_MESSAGE)
            } catch (error: Exception) {
                if (isLatest()) currentOnError.value(error.message ?: "ファイルを読み込めませんでした")
            }
        }
    }
    // A .mht is reported under several types (or none) depending on the files app, so any file is offered.
    return rememberNewestCall { ->
        com.valoser.futacha.shared.mode.launchPickerOrReport(currentOnError.value) {
            // ALREADY_WAITING: the picker shows already; nothing of this screen was set.
            val _ = launcher.launch(arrayOf("*/*"))
        }
    }
}

/** A stream that hands back nothing this many times in a row (against its contract) is given up on. */
internal const val MHT_MAX_ZERO_READS = 64
private const val MHT_ZERO_READ_BACKOFF_MILLIS = 20L
internal const val MHT_READ_STALLED_MESSAGE = "ファイルの読み込みが止まりました"
internal const val MHT_READ_CUT_MESSAGE = "ファイルの途中までしか読み込めませんでした。もう一度選んでください"

/** Counts reads that returned nothing in a row; waits a little after each, and gives up after [MHT_MAX_ZERO_READS]. */
private class ZeroReads {
    private var inARow = 0

    suspend fun after(count: Int) {
        if (count != 0) { inARow = 0; return }
        inARow++
        check(inARow < MHT_MAX_ZERO_READS) { MHT_READ_STALLED_MESSAGE }
        kotlinx.coroutines.delay(MHT_ZERO_READ_BACKOFF_MILLIS)
    }
}

/**
 * All of [input], never more than [limit] bytes, held as one array of the file's size (audit 26). A size the provider
 * reported is read straight into an array of that size. When the size was not known, or the file turns out longer, it is
 * copied to a file in [spoolDirectory] first and read back at its exact size, so a growing buffer and its copies (up to
 * twice the file) are never held.
 *
 * A stream that ends before the size the provider reported is a read that was cut off, not a file: it fails, and nothing
 * of it is handed on.
 */
internal suspend fun readMhtLimited(
    input: InputStream,
    declaredSize: Long,
    spoolDirectory: File,
    limit: Long = FUTABER_MHT_MAX_READ_BYTES
): ByteArray {
    var head: ByteArray? = null
    var extra = -1
    if (declaredSize in 1..limit) {
        // Asked before the array of the file's size is made (throws NotEnoughMemoryException with the message).
        com.valoser.futacha.shared.util.HeapHeadroom.require(declaredSize)
        val buffer = ByteArray(declaredSize.toInt())
        var total = 0
        val zeroReads = ZeroReads()
        while (total < buffer.size) {
            val count = runInterruptible { input.read(buffer, total, buffer.size - total) }
            if (count < 0) break
            zeroReads.after(count)
            total += count
        }
        if (total == 0) error("ファイルが空です")
        if (total < buffer.size) error(MHT_READ_CUT_MESSAGE)
        extra = runInterruptible { input.read() }
        if (extra == -1) return buffer
        if (buffer.size.toLong() >= limit) error(FUTABER_MHT_TOO_LARGE_MESSAGE)
        head = buffer
    }
    val spool = File.createTempFile("mht-import", ".part", spoolDirectory)
    try {
        var written = 0L
        FileOutputStream(spool).use { out ->
            head?.let { runInterruptible { out.write(it) }; written += it.size }
            head = null
            if (extra >= 0) { out.write(extra); written++ }
            val chunk = ByteArray(64 * 1024)
            val zeroReads = ZeroReads()
            while (true) {
                val count = runInterruptible { input.read(chunk) }
                if (count < 0) break
                zeroReads.after(count)
                written += count
                if (written > limit) error(FUTABER_MHT_TOO_LARGE_MESSAGE)
                runInterruptible { out.write(chunk, 0, count) }
            }
        }
        if (written == 0L) error("ファイルが空です")
        // The memory check is the shared read's own (it asks once, at the file's size).
        return runInterruptible { spool.readBytesWithin(limit) }
    } finally {
        spool.delete()
    }
}
