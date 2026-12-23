package com.valoser.futacha.shared.media.prompt


import com.valoser.futacha.shared.media.source.readOriginalMediaPrefix
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.media.localMediaSavePath
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.use
import androidx.core.net.toUri
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import java.nio.ByteBuffer

internal fun isLocalPromptMediaUrl(value: String): Boolean = com.valoser.futacha.shared.media.isAbsoluteLocalMediaPath(value) ||
    value.startsWith("file:/", true) || value.startsWith("content://", true)


internal suspend fun readLocalPromptPath(url: String): GenerationMetadata = withContext(AppDispatchers.io) {
    val path = localMediaSavePath(url).toPath()
    val fs = FileSystem.SYSTEM
    val before = fs.metadata(path)
    require(before.isRegularFile)
    fs.openReadOnly(path).use { file ->
        val size = file.size()
        val result = MediaGenerationMetadataReader().read(size) { offset, count ->
            require(offset >= 0 && count >= 0 && offset <= size - count)
            file.readOriginalMediaPrefix(offset, count)
        }
        val after = fs.metadata(path)
        check(file.size() == size && after.size == before.size && after.lastModifiedAtMillis == before.lastModifiedAtMillis) {
            "生成情報の読み取り中にファイルが変更されました"
        }
        result
    }
}

/** Reads the saved original in place. This operation cannot use the network or create a copy. */
internal suspend fun readLocalGenerationMetadata(url: String, platformContext: Context?): GenerationMetadata {
    require(isLocalPromptMediaUrl(url))
    if (!url.startsWith("content://", true)) return readLocalPromptPath(url)
    val resolver = requireNotNull(platformContext).contentResolver
    // On a worker of its own: cancelling stops the other app's open instead of waiting on it (OutsideDocuments).
    return com.valoser.futacha.shared.util.outsideCall(com.valoser.futacha.shared.util.OUTSIDE_QUESTION_WAIT) {
        val descriptor = com.valoser.futacha.shared.util.keepOpened<android.content.res.AssetFileDescriptor>(
            close = { opened -> runInterruptible { opened.close() } }
        ) { runInterruptible { openAsset(resolver, url.toUri())?.let(::keep) } } ?: error("保存済みの原本を開けません")
        descriptor.use { asset ->
            asset.createInputStream().use { input ->
                val channel = input.channel
                val initialSize = channel.size()
                val size = asset.declaredLength.takeIf { it >= 0 } ?: (initialSize - asset.startOffset)
                require(size >= 0)
                val result = MediaGenerationMetadataReader().read(size) { offset, count ->
                    require(offset >= 0 && count >= 0 && offset <= size - count)
                    currentCoroutineContext().ensureActive()
                    val bytes = ByteArray(count)
                    runInterruptible {
                        channel.position(asset.startOffset + offset)
                        val buffer = ByteBuffer.wrap(bytes)
                        while (buffer.hasRemaining()) {
                            check(channel.read(buffer) > 0) { "保存済みの原本が途中で終了しました" }
                            answered()
                        }
                    }
                    bytes
                }
                check(channel.size() == initialSize) { "生成情報の読み取り中にファイルが変更されました" }
                result
            }
        }
    }.getOrThrow()
}
