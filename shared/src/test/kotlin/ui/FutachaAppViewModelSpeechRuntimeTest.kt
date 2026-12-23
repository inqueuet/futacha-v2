package com.valoser.futacha.shared.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import com.valoser.futacha.shared.audio.SpeechRuntime
import com.valoser.futacha.shared.audio.voicevox.VoiceAssetStage
import com.valoser.futacha.shared.audio.voicevox.VoiceAssetStore
import com.valoser.futacha.shared.audio.voicevox.VoiceNativeSession
import com.valoser.futacha.shared.audio.voicevox.VoicePack
import com.valoser.futacha.shared.audio.voicevox.VoicePcmPlayer
import com.valoser.futacha.shared.audio.voicevox.VoicePlatform
import com.valoser.futacha.shared.download.AssetDistribution
import com.valoser.futacha.shared.download.AssetDownloader
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okio.BufferedSink
import okio.FileSystem
import kotlin.random.Random
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

// 12-6: the read-aloud runtime moved from FutachaApp's content (remember, closed on dispose) into the Activity's
// ViewModel. These pin who makes it, what leaving composition does to it, and that the ViewModel's end closes it.
@OptIn(ExperimentalCoroutinesApi::class)
class FutachaAppViewModelSpeechRuntimeTest {
    private val root = FileSystem.SYSTEM_TEMPORARY_DIRECTORY.resolve("app-vm-speech-${Random.nextLong()}")
    private val started = CompletableDeferred<Unit>()
    private var transfers = 0
    private val platform = object : VoicePlatform {
        override val available = true
        override val unavailableReason = ""
        override fun directory() = root
        override fun availableBytes(required: Long) = Long.MAX_VALUE
        override fun createNative(pack: VoicePack): VoiceNativeSession = error("no native model")
        override fun createPlayer(): VoicePcmPlayer = error("no audio")
    }
    private val assets = VoiceAssetStore({ root }, { Long.MAX_VALUE }, downloader = {
        object : AssetDownloader {
            override suspend fun download(distribution: AssetDistribution, sink: BufferedSink) {
                transfers++
                sink.writeUtf8("partial"); sink.emit(); started.complete(Unit)
                awaitCancellation()
            }
        }
    })
    private var made = 0

    @BeforeTest fun setUp() = Dispatchers.setMain(StandardTestDispatcher())
    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
        FileSystem.SYSTEM.deleteRecursively(root, false)
    }

    private fun viewModel() = FutachaAppViewModel(
        AppStateStore(BaseInMemoryPlatformStateStorage()),
        compatibilityStore = null,
        createSpeechRuntime = { made++; SpeechRuntime(null, platform, assets) }, lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()))
    )

    /** Held in a store as the Activity holds it, so clearing the store ends the ViewModel as finishing does. */
    private fun ViewModelStore.hold(viewModel: FutachaAppViewModel): FutachaAppViewModel =
        ViewModelProvider.create(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T = viewModel as T
        })[FutachaAppViewModel::class]

    @Test fun theRuntimeIsMadeOnFirstUseAndIsTheSameForTheViewModelsLife() {
        val viewModel = viewModel()
        assertEquals(0, made, "made before anything read it")
        val first = viewModel.speechRuntime
        assertSame(first, viewModel.speechRuntime)
        viewModel.onAppContentLeavesComposition()
        assertSame(first, viewModel.speechRuntime, "leaving composition made a new runtime")
        assertEquals(1, made)
    }

    @Test fun leavingCompositionStopsTheDownloadButKeepsTheRuntimeOpen() = runBlocking<Unit> {
        withTimeout(5_000) {
            val viewModel = viewModel()
            val download = viewModel.speechRuntime.downloadVoiceAssets()
            started.await()
            viewModel.onAppContentLeavesComposition()
            download.join()
            assertTrue(download.isCancelled)
            assertEquals(VoiceAssetStage.PAUSED, assets.state.value.stage)
            // Not closed: the content that comes back can start it again.
            val again = viewModel.speechRuntime.downloadVoiceAssets()
            assertTrue(again.isActive)
            viewModel.speechRuntime.close()
            again.join()
        }
    }

    @Test fun theViewModelsEndClosesTheRuntime() = runBlocking<Unit> {
        withTimeout(5_000) {
            val store = ViewModelStore()
            val viewModel = store.hold(viewModel())
            val download = viewModel.speechRuntime.downloadVoiceAssets()
            started.await()
            store.clear()
            download.join()
            assertEquals(1, transfers)
            assertFailsWith<IllegalStateException> { viewModel.speechRuntime.downloadVoiceAssets() }
        }
    }

    @Test fun aViewModelThatNeverReadItMakesNoRuntime() {
        val store = ViewModelStore()
        val viewModel = store.hold(viewModel())
        viewModel.onAppContentLeavesComposition()
        store.clear()
        assertEquals(0, made)
        assertFalse(FileSystem.SYSTEM.exists(root))
    }
}
