package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation

/**
 * Phase 14 stage 4 (12-B4): the reads that hold a file whole, for the small in-memory and temporary-folder file
 * systems of the tests. They were the defaults of [FileSystem], where a platform that forgot to override them still
 * compiled; the platform must now stream them itself.
 */
internal interface WholeReadFileSystemDefaults : FileSystem {
    override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> =
        runSuspendCatchingPreservingCancellation { readWhole(readBytes(path).getOrThrow(), block) }

    override suspend fun <T> readByteStream(
        base: SaveLocation,
        relativePath: String,
        block: suspend (FileReadSource) -> T
    ): Result<T> = runSuspendCatchingPreservingCancellation { readWhole(readBytes(base, relativePath).getOrThrow(), block) }

    override suspend fun linkOrCopy(fromPath: String, toPath: String): Result<Unit> =
        runSuspendCatchingPreservingCancellation {
            writeBytes(toPath, readBytes(fromPath).getOrThrow()).getOrThrow()
        }
}

private suspend fun <T> readWhole(payload: ByteArray, block: suspend (FileReadSource) -> T): T {
    var position = 0
    return block(object : FileReadSource {
        override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
            if (length == 0) return 0
            if (position == payload.size) return -1
            val count = minOf(length, payload.size - position)
            payload.copyInto(bytes, offset, position, position + count)
            position += count
            return count
        }
    })
}
