package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.util.measureAvailableStorageBytes
import kotlin.concurrent.Volatile

/**
 * Whether history auto-saves should be skipped because free space is low (Phase 9 decision J: checked
 * inside the existing refresh, so history updates and watch-word alerts keep running). The system's
 * "storage low" flag differs by device, so the app measures itself. An unknown value is not low.
 */
object AutoSaveStoragePolicy {
    /** Below this many free bytes auto-saves are skipped. */
    const val MIN_FREE_BYTES: Long = 500L * 1024 * 1024

    @Volatile
    private var probe: (() -> Long?)? = null

    /** Called by the app host with its application context; lives for the process. */
    fun install(platformContext: android.content.Context) {
        val context = platformContext.applicationContext ?: platformContext
        probe = { measureAvailableStorageBytes(context) }
    }

    internal fun installProbeForTest(value: (() -> Long?)?) { probe = value }

    fun isStorageLow(): Boolean = isLow(runCatching { probe?.invoke() }.getOrNull())

    internal fun isLow(freeBytes: Long?): Boolean = freeBytes != null && freeBytes in 0 until MIN_FREE_BYTES
}
