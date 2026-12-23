@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.SaveLocation
import kotlinx.coroutines.delay
import java.security.MessageDigest

/**
 * The size and SHA-256 of a content that went through [ContentCount] to its end. A name, a size or a count never says
 * that two files are the same (a picture of the same name in another thread, a file cut on the way, another app's edit
 * of the same length); only two equal digests do.
 *
 * Counted piece by piece as the content is written or read (no copy of it is made, whatever its size), on the thread
 * that writes or reads it.
 */
class ContentDigest private constructor(val size: Long, val sha256: String) {
    override fun equals(other: Any?): Boolean = other is ContentDigest && other.size == size && other.sha256 == sha256
    override fun hashCode(): Int = sha256.hashCode()
    override fun toString(): String = "$size bytes $sha256"

    internal companion object {
        /** What an earlier save noted down: something to compare a file with ([ProvenContent]), no proof by itself. */
        fun recorded(size: Long, sha256: String) = ContentDigest(size, sha256)
    }

    /** Counts a content as it goes by; [end] once it is whole. */
    internal class ContentCount {
        private val sha = MessageDigest.getInstance("SHA-256")
        var size = 0L
            private set

        fun add(bytes: ByteArray, offset: Int, length: Int) {
            sha.update(bytes, offset, length)
            size += length
        }

        /** The digest of all that went by; called once. */
        fun end(): ContentDigest = ContentDigest(size, sha.digest().joinToString("") { "%02x".format(it) })
    }
}

/** This sink, with everything written to it counted in [count]. */
internal fun FileWriteSink.counted(count: ContentDigest.ContentCount): FileWriteSink {
    val into = this
    return object : FileWriteSink {
        override val identity: String? get() = into.identity
        override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
            into.write(bytes, offset, length)
            count.add(bytes, offset, length)
        }
    }
}

/** What reading a file to its end found. A failed lookup or read is [NotRead], never "not there" and never a content. */
internal sealed interface ContentThere {
    data object Missing : ContentThere
    data class Read(val digest: ContentDigest) : ContentThere
    data class NotRead(val cause: Throwable) : ContentThere
}

/** The content under [relativePath] now, read to its end in pieces. */
internal suspend fun FileSystem.contentThere(base: SaveLocation, relativePath: String): ContentThere =
    when (val there = presence(base, relativePath)) {
        FilePresence.Missing -> ContentThere.Missing
        is FilePresence.Unknown -> ContentThere.NotRead(there.cause)
        FilePresence.Exists -> readByteStream(base, relativePath) { source ->
            val count = ContentDigest.ContentCount()
            val buffer = ByteArray(CONTENT_READ_BUFFER_BYTES)
            while (true) {
                val read = readWaitingThroughEmptyReads { source.read(buffer, 0, buffer.size) }
                if (read < 0) break
                count.add(buffer, 0, read)
            }
            count.end()
        }.fold({ ContentThere.Read(it) }, { ContentThere.NotRead(it) })
    }

/**
 * The file under [relativePath] was read to its end just now and holds exactly [digest]. Only [proveContent] makes one,
 * so a file can be removed as "the one that was there", or used again as "the one saved before", only after its bytes
 * were looked at.
 */
class ProvenContent private constructor(val base: SaveLocation, val relativePath: String, val digest: ContentDigest) {
    internal companion object {
        suspend fun FileSystem.proveContent(base: SaveLocation, relativePath: String, expected: ContentDigest): ProvenContent? =
            when (val there = contentThere(base, relativePath)) {
                is ContentThere.Read -> if (there.digest == expected) ProvenContent(base, relativePath, expected) else null
                ContentThere.Missing -> null
                is ContentThere.NotRead -> {
                    Logger.w("ContentProof", "Could not read $relativePath to its end: ${there.cause.message}")
                    null
                }
            }
    }
}

/** The waits before a file just written is read again, for a storage that shows a write a little later. */
internal val READ_BACK_WAITS_MILLIS = longArrayOf(0L, 200L, 800L)

/**
 * Whether the file just written under [relativePath] reads back as [written]. A storage of another app may answer that
 * a write worked and keep a part of it, or nothing: the earlier file goes only once the new one was read back.
 */
internal suspend fun FileSystem.readsBackAs(base: SaveLocation, relativePath: String, written: ContentDigest): Boolean {
    for (wait in READ_BACK_WAITS_MILLIS) {
        if (wait > 0) delay(wait)
        when (val there = contentThere(base, relativePath)) {
            is ContentThere.Read -> if (there.digest == written) return true
            ContentThere.Missing -> Unit
            is ContentThere.NotRead -> throw java.io.IOException("Could not read $relativePath back", there.cause)
        }
    }
    return false
}

private const val CONTENT_READ_BUFFER_BYTES = 64 * 1024
