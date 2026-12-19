package com.valoser.futacha.shared.util

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** What a copy made public must hold: its size when the source told it, and whether nothing at all is a whole copy. */
internal class CopyExpectation(val knownBytes: Long?, val emptyIsWhole: Boolean)

/** A copy that ended short of what its source told (or empty where nothing is no whole copy): nothing is published. */
internal class ShortCopyException(message: String) : IOException(message)

/**
 * Copies [input] to [output] and checks what was copied before anything is made public (a gallery row, a Downloads
 * row): a source that was empty, or ended early with a normal end of stream, made a hole or a cut file that was
 * published as saved. `InputStream.copyTo` alone says nothing of that; a structural test makes every public copy use
 * this. Returns the bytes copied.
 */
internal fun copyCounted(input: InputStream, output: OutputStream, expected: CopyExpectation, bufferSize: Int = 64 * 1024): Long {
    val copied = input.copyTo(output, bufferSize)
    if (copied == 0L && !expected.emptyIsWhole) throw ShortCopyException("the copy is empty")
    val known = expected.knownBytes
    if (known != null && known >= 0 && copied != known) throw ShortCopyException("copied $copied of $known bytes")
    return copied
}
