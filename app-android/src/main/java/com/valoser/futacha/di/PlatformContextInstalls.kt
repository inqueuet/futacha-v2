package com.valoser.futacha.di

import android.app.Application
import com.valoser.futacha.shared.service.AutoSaveNetworkPolicy
import com.valoser.futacha.shared.service.AutoSaveStoragePolicy
import com.valoser.futacha.shared.service.initializeAndroidThreadSavePlatformProtection
import com.valoser.futacha.shared.ui.toshiaki.initializeCompatPostPlatformContext
import com.valoser.futacha.shared.ui.image.AndroidImageClipboard
import com.valoser.futacha.shared.ui.picker.AndroidPhotoLibrary
import com.valoser.futacha.shared.util.initializeAndroidPersistentLogging
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The `install(applicationContext)` group of the shared module (12-6): the process-wide holders that keep the
 * application context for code without one (the persistent log, the save's foreground protection, the compatibility
 * post's carrier info, the auto-save's network and storage checks, the photo library, the image clipboard).
 *
 * Every process runs it, the light :ai and test processes too, as before (FutachaApplication.onCreate calls
 * [installAll] right after Hilt injected it, before the light-process return). The holders stay where they are;
 * only who hands them the context moved here. The order is the one onCreate had.
 */
@Singleton
class PlatformContextInstalls @Inject constructor(
    private val application: Application,
    @ApplicationScope private val applicationScope: dagger.Lazy<kotlinx.coroutines.CoroutineScope>,
) {
    fun installAll() {
        initializeAndroidPersistentLogging(application)
        initializeAndroidThreadSavePlatformProtection(application)
        initializeCompatPostPlatformContext(application)
        // Background auto-saves in a UI-less worker process need the context to
        // tell Wi-Fi from metered data; without it they assume metered.
        AutoSaveNetworkPolicy.install(application)
        // Auto-saves in history refreshes are skipped when free space is low (Phase 9, decision J).
        AutoSaveStoragePolicy.install(application)
        AndroidPhotoLibrary.install(application)
        AndroidImageClipboard.install(application)
        // Phase 14 11-D6: a running download (voice data, analysis model) keeps the process out of the cached-app
        // freezer (a WorkManager job, no notification).
        val work = com.valoser.futacha.BackgroundWork.of(application)
        com.valoser.futacha.shared.util.TransferKeepAlive.install { onResult ->
            com.valoser.futacha.TransferKeepAliveWorker.enqueue(work, applicationScope.get(), onResult)
        }
    }
}
