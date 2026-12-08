package com.valoser.futacha.shared.ui.futaber.mht

import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.compat.rememberExperienceProfileActivityResultLauncher
import com.valoser.futacha.shared.util.ImageData
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

private const val OUT_OF_MEMORY_MESSAGE = "ファイルが大きすぎるか、メモリが足りないため読み込めませんでした"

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
    val launcher = rememberExperienceProfileActivityResultLauncher(ActivityResultContracts.OpenDocument()) { uri, _ ->
        uri ?: return@rememberExperienceProfileActivityResultLauncher
        scope.launch {
            try {
                val picked = withContext(Dispatchers.IO) {
                    var name: String? = null
                    var declaredSize = -1L
                    context.contentResolver.query(
                        uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) declaredSize = cursor.getLong(sizeIndex)
                        }
                    }
                    // The size the provider reports is checked before anything is read, so a file that is too big is refused at once.
                    if (declaredSize > FUTABER_MHT_MAX_READ_BYTES) error(FUTABER_MHT_TOO_LARGE_MESSAGE)
                    if (declaredSize == 0L) error("ファイルが空です")
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input -> readMhtLimited(input, declaredSize, context.cacheDir) }
                        ?: error("ファイルを読み込めませんでした")
                    ImageData(bytes, name.orEmpty().ifBlank { "thread.mht" })
                }
                currentOnSelected.value(picked)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                currentOnError.value(OUT_OF_MEMORY_MESSAGE)
            } catch (error: Exception) {
                currentOnError.value(error.message ?: "ファイルを読み込めませんでした")
            }
        }
    }
    // A .mht is reported under several types (or none) depending on the files app, so any file is offered.
    return { launcher.launch(arrayOf("*/*")) }
}

/**
 * All of [input], never more than [limit] bytes, held as one array of the file's size (audit 26). A size the provider
 * reported is read straight into an array of that size. When the size was not known, or the file turns out longer, it is
 * copied to a file in [spoolDirectory] first and read back at its exact size, so a growing buffer and its copies (up to
 * twice the file) are never held.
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
        val buffer = ByteArray(declaredSize.toInt())
        var total = 0
        while (total < buffer.size) {
            val count = runInterruptible { input.read(buffer, total, buffer.size - total) }
            if (count < 0) break
            total += count
        }
        if (total == 0) error("ファイルが空です")
        // Shorter than reported: the trimmed copy is smaller than the size that was allowed.
        if (total < buffer.size) return buffer.copyOf(total)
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
            while (true) {
                val count = runInterruptible { input.read(chunk) }
                if (count < 0) break
                written += count
                if (written > limit) error(FUTABER_MHT_TOO_LARGE_MESSAGE)
                runInterruptible { out.write(chunk, 0, count) }
            }
        }
        if (written == 0L) error("ファイルが空です")
        return runInterruptible { spool.readBytes() }
    } finally {
        spool.delete()
    }
}
