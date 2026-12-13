package com.valoser.futacha.shared.util

/**
 * Whether a big file's next whole-size array still fits in the app's heap, asked before the array is made. A file
 * that does not fit is then refused with a message, instead of the app stalling in garbage collection and failing
 * with an out-of-memory error part way. Sizes up to [ALWAYS_FITS_BYTES] are never refused (every ordinary file).
 */
internal object HeapHeadroom {
    /** Up to this, a need is never checked. */
    const val ALWAYS_FITS_BYTES: Long = 8L * 1024 * 1024

    /** What the heap can still take, in bytes. A test replaces it; the app uses the runtime's figures. */
    @Volatile
    var available: () -> Long = ::runtimeHeadroom

    /** Throws [NotEnoughMemoryException] when [bytes] more do not fit (after one collection, since the figure counts garbage). */
    // One collection before refusing: the runtime's figure counts garbage, and a file refused for garbage is refused wrongly.
    @Suppress("ExplicitGarbageCollectionCall")
    fun require(bytes: Long) {
        if (bytes <= ALWAYS_FITS_BYTES || bytes <= available()) return
        Runtime.getRuntime().gc()
        if (bytes > available()) throw NotEnoughMemoryException(bytes)
    }

    /**
     * The free heap less an eighth of it: not every free byte can be had. The runtime keeps part for itself (the JVM's
     * collector keeps a tenth back), a large array needs one run of free space, and other threads (drawing, decoding)
     * go on asking for memory. Counting every free byte let a 32 MiB read through with 48 MiB of a 128 MiB heap in use,
     * and the next small allocation ran out (BoundedReadMemoryTest).
     */
    private fun runtimeHeadroom(): Long = Runtime.getRuntime().let {
        it.maxMemory() - (it.totalMemory() - it.freeMemory()) - it.maxMemory() / RESERVED_FRACTION
    }

    private const val RESERVED_FRACTION = 8L
}

/** A file too big for the memory left; said to the user as [NOT_ENOUGH_MEMORY_MESSAGE]. */
internal class NotEnoughMemoryException(val neededBytes: Long) : IllegalStateException(NOT_ENOUGH_MEMORY_MESSAGE)

internal const val NOT_ENOUGH_MEMORY_MESSAGE = "ファイルが大きすぎるか、メモリが足りないため読み込めませんでした"
