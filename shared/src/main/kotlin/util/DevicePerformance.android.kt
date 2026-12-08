package com.valoser.futacha.shared.util

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager

public fun detectDevicePerformanceProfile(platformContext: Context?): DevicePerformanceProfile {
    val context = platformContext
    val activityManager = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memoryClassMb = activityManager?.memoryClass
    // 少ないRAM端末: 128MB以下を目安にする（old/low-endデバイス）
    val isLowRam = (activityManager?.isLowRamDevice == true) ||
        (memoryClassMb != null && memoryClassMb <= 128)

    val availableBytes = measureAvailableStorageBytes(context)
    val availableMb = availableBytes?.div(1024 * 1024)
    // 空き容量が1GB未満なら低ストレージ扱い
    val isLowStorage = availableMb != null && availableMb in 0..1024

    return DevicePerformanceProfile(
        isLowRam = isLowRam,
        isLowStorage = isLowStorage,
        totalRamMb = memoryClassMb,
        availableStorageMb = availableMb
    )
}

/**
 * Free space the user can actually use on the app's data volume. Allocatable bytes include cached data the
 * system can clear on demand; usableSpace alone flagged devices whose space was mostly reclaimable cache.
 * Null when it cannot be measured; callers do not treat an unknown value as low.
 */
internal fun measureAvailableStorageBytes(context: Context?): Long? {
    val cacheDir = context?.cacheDir ?: Environment.getDataDirectory()
    val allocatableBytes = context?.let { ctx ->
        runCatching {
            val storageManager = ctx.getSystemService(StorageManager::class.java)
            storageManager?.getAllocatableBytes(storageManager.getUuidForPath(cacheDir))
        }.getOrNull()
    }
    return allocatableBytes ?: runCatching { cacheDir.usableSpace }.getOrNull()?.takeIf { it > 0L }
}
