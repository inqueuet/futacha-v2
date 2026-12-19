package com.valoser.futacha.shared.util

import android.content.Context
import android.os.Looper
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException

/**
 * The free space for a write that needs a number of bytes: every decision to write or not (a database move, a copy, a
 * voice download) asks here. When the plain free space (usableSpace) is short but the cache the system may clear would
 * cover the write, the system is asked to clear it (StorageManager.allocateBytes), as Android asks of a large write
 * (2026-12-15: usableSpace alone left a move or a download waiting on a phone full of clearable cache).
 * The answer is the free bytes after asking; when asking fails, the plain free space (never more than is free).
 * Clearing may take long, so on the main thread nothing is asked: the answer there is the plain free space.
 * AndroidApiPlacesArchitectureTest keeps the raw reads of free space here (and in a measure and a shown number).
 */
internal object DiskSpace {
    fun freeFor(context: Context, directory: File, required: Long): Long {
        val storage = context.getSystemService(StorageManager::class.java)
        return freeFor(
            required,
            mayClear = Looper.getMainLooper().thread !== Thread.currentThread() && storage != null,
            usable = { directory.usableSpace },
            allocatable = { storage.getAllocatableBytes(storage.getUuidForPath(directory)) },
            allocate = { bytes -> storage.allocateBytes(storage.getUuidForPath(directory), bytes) },
        )
    }

    /** [freeFor] with the system's calls given (tests). */
    internal fun freeFor(
        required: Long,
        mayClear: Boolean,
        usable: () -> Long,
        allocatable: () -> Long,
        allocate: (Long) -> Unit,
    ): Long {
        val before = usable()
        if (before >= required || !mayClear) return before
        val clearable = try {
            allocatable()
        } catch (_: IOException) {
            return before // the volume is not known: what is free now
        }
        if (clearable < required) return before // clearing would not be enough: nothing is cleared for nothing
        try {
            allocate(required)
        } catch (_: IOException) {
            // The system could not clear enough; what it did clear still counts below.
        }
        return usable()
    }
}
