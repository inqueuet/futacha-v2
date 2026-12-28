package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.network.aimoge.timestampWithoutAimogeCount
import com.valoser.futacha.shared.util.FileWriteSink
import java.security.MessageDigest

/**
 * What a file holds, told from its own bytes and not from what its header says of it: where its page ends, and each
 * other part by its address with the digest of its body.
 */
internal class MhtContents(
    /** The bytes from the start of the file to the line that ends the page (its first part). */
    val pageEnd: Long,
    val parts: Map<String, String>,
)

/** What a new file holds, to tell whether it may take an earlier one's place; null contents: that cannot be told. */
internal class MhtHeld(val posts: List<Post>, val contents: MhtContents?)

/**
 * Reads a file's structure as its bytes go by: written (the new file) or read (an earlier one). Keeps the header block of
 * the message or of one part at a time (within the reader's own limits), one line, and a digest and an address a part;
 * never a page or a picture.
 *
 * [finish] gives null for everything it cannot account for in full: no closing line (the file was cut short), a part
 * without an address, a part inside a part, two different parts of one address, a header it cannot read. Such a file is
 * never taken for one whose content is known.
 */
internal class MhtContentScan {
    private enum class At { MessageHeader, PartHeader, Body, Ended }

    private var at = At.MessageHeader
    private var known = true
    private val line = GrowableBytes()
    private val header = GrowableBytes()

    /** The bytes seen so far, and where the line being read started. */
    private var seen = 0L
    private var lineStart = 0L

    /** The start of this line went to the digest already (a body without line breaks). */
    private var lineContinues = false
    private var delimiter = ByteArray(0)
    private var partsSeen = 0
    private var pageEnd = -1L

    /** The part being read: its address, or null for the text before the first part and for the page. */
    private var address: String? = null
    private val digest = MessageDigest.getInstance("SHA-256")
    private val undigested = GrowableBytes(DIGEST_BATCH_BYTES)
    private val parts = HashMap<String, String>()

    fun take(bytes: ByteArray, offset: Int, count: Int) {
        if (!known || at == At.Ended) return
        var from = offset
        for (i in offset until offset + count) {
            if (bytes[i] != LF) continue
            keep(bytes, from, i)
            seen += i + 1 - from
            lineEnded()
            if (!known || at == At.Ended) return
            lineStart = seen
            from = i + 1
        }
        keep(bytes, from, offset + count)
        seen += offset + count - from
    }

    fun finish(): MhtContents? {
        // The closing line of a file may lack its line break.
        if (known && at == At.Body && line.size > 0) lineEnded()
        return if (known && at == At.Ended && pageEnd >= 0) MhtContents(pageEnd, parts) else null
    }

    private fun keep(bytes: ByteArray, from: Int, until: Int) {
        if (until <= from) return
        if (line.size + (until - from) > MAX_LINE_BYTES) {
            if (at != At.Body) { known = false; return }
            digestLine()
            lineContinues = true
        }
        line.append(bytes, until - from, from)
    }

    private fun lineEnded() {
        when (at) {
            At.MessageHeader, At.PartHeader -> headerLine()
            At.Body -> {
                val kind = if (lineContinues) null else delimiterKind()
                if (kind == null) digestLine() else partEnded(closing = kind)
            }
            At.Ended -> Unit
        }
        line.clear()
        lineContinues = false
    }

    private fun headerLine() {
        val isBlank = line.size == 0 || (line.size == 1 && line[0] == CR)
        if (at == At.PartHeader && delimiterKind() != null) { known = false; return }
        if (header.size + line.size + 1 > FUTABER_MHT_MAX_MESSAGE_HEADER_BYTES) { known = false; return }
        header.appendFrom(line, line.size)
        header.append(LINE_BREAK, 1)
        if (!isBlank) return
        val values = FutaberMhtReader.readHeaderBlock(header.toByteArray())
        header.clear()
        val type = values?.get("content-type").orEmpty()
        val isMultipart = type.startsWith("multipart/", ignoreCase = true)
        if (values == null) { known = false; return }
        if (at == At.MessageHeader) {
            val boundary = headerParameter(type, "boundary")?.takeIf { it.isNotEmpty() }
            if (!isMultipart || boundary == null) { known = false; return }
            delimiter = "--$boundary".encodeToByteArray()
        } else {
            partsSeen++
            val isPage = partsSeen == 1
            if (isMultipart || isPage != type.startsWith("text/html", ignoreCase = true)) { known = false; return }
            address = if (isPage) null else values["content-location"]?.trim()?.takeIf { it.isNotEmpty() } ?: run { known = false; return }
        }
        at = At.Body
    }

    private fun partEnded(closing: Boolean) {
        digestBatch()
        val ended = address
        if (ended != null) {
            val value = digest.digest().joinToString("") { it.toUByte().toString(16).padStart(2, '0') }
            val earlier = parts.put(ended, value)
            if (earlier != null && earlier != value) known = false
        } else {
            digest.reset()
            if (partsSeen == 1) pageEnd = lineStart
        }
        address = null
        at = if (closing) At.Ended else At.PartHeader
    }

    /** The line without its line break: the same base64 text in lines of another length is not taken for another picture. */
    private fun digestLine() {
        if (address != null) {
            var size = line.size
            if (size > 0 && line[size - 1] == CR) size--
            if (undigested.size + size > DIGEST_BATCH_BYTES) digestBatch()
            undigested.appendFrom(line, size)
        }
        line.clear()
    }

    private fun digestBatch() {
        if (undigested.size > 0) digest.update(undigested.toByteArray())
        undigested.clear()
    }

    /** True for the closing line, false for one that starts a part, null for any other line (as the reader tells them). */
    private fun delimiterKind(): Boolean? {
        if (delimiter.isEmpty() || line.size < delimiter.size) return null
        for (i in delimiter.indices) if (line[i] != delimiter[i]) return null
        val rest = line.toByteArray().decodeToString(delimiter.size).trimEnd('\r', ' ', '\t')
        return when (rest) {
            "" -> false
            "--" -> true
            else -> null
        }
    }

    private companion object {
        const val LF = '\n'.code.toByte()
        const val CR = '\r'.code.toByte()
        val LINE_BREAK = byteArrayOf(LF)
        const val MAX_LINE_BYTES = 64 * 1024
        const val DIGEST_BATCH_BYTES = 64 * 1024
    }
}

/** Writes to [sink] and shows [scan] the same bytes. */
internal class ScannedSink(private val sink: FileWriteSink, private val scan: MhtContentScan) : FileWriteSink {
    override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
        sink.write(bytes, offset, length)
        scan.take(bytes, offset, length)
    }
}

/**
 * Whether [now] holds every one of [earlier]: a post is held by one of the same number that still has its text, its
 * facts and the addresses of its files. The board takes the text or the picture of a deleted post away and may show the
 * post all the same, so a number, or a count of posts, proves nothing of what is in it.
 */
internal fun everyMhtPostIsIn(now: List<Post>, earlier: List<Post>): Boolean {
    val byId = now.groupBy { it.id }
    return earlier.all { old -> byId[old.id].orEmpty().any { new -> holdsAllOfPost(new, old) } }
}

/** What the board changes on a living post (そうだね, the replies to it, how long the thread lives) is not looked at. */
private fun holdsAllOfPost(new: Post, old: Post): Boolean {
    // A notice put before or after the text leaves the text whole inside it.
    if (!new.messageHtml.contains(old.messageHtml)) return false
    val facts = listOf<(Post) -> String?>({ timestampWithoutAimogeCount(it.timestamp) }, Post::posterId, Post::author, Post::subject, Post::mail)
    if (facts.any { fact -> !fact(old).isNullOrBlank() && fact(new) != fact(old) }) return false
    return fileAddresses(new).containsAll(fileAddresses(old))
}

private fun fileAddresses(post: Post): Set<String> = buildSet {
    post.imageUrl?.let(::add)
    post.thumbnailUrl?.let(::add)
    post.attachments.forEach { file -> add(file.url); file.thumbnailUrl?.let(::add) }
}
