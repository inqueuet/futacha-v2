package com.valoser.futacha.shared.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import com.valoser.futacha.shared.media.MediaFeature
import com.valoser.futacha.shared.media.MediaFeatureGate
import com.valoser.futacha.shared.media.MediaFeatureSettings
import com.valoser.futacha.shared.media.analysis.AnalysisModel
import com.valoser.futacha.shared.media.analysis.AnalysisModelSpec
import com.valoser.futacha.shared.media.analysis.ModelDistribution
import com.valoser.futacha.shared.media.analysis.ModelDownloader
import com.valoser.futacha.shared.media.analysis.ModelStore
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okio.BufferedSink
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import kotlin.random.Random
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

// 12-6: the media feature gate and the editors' model store moved from FutachaApp's content (remember, the store
// closed on dispose) into the Activity's ViewModel. These pin who owns them, that the content turning the gate off
// still ends the store's work, and that the ViewModel's end closes the store.
@OptIn(ExperimentalCoroutinesApi::class)
class FutachaAppViewModelAnalysisModelsTest {
    private val directory = FileSystem.SYSTEM_TEMPORARY_DIRECTORY.resolve("app-vm-models-${Random.nextLong()}")
    private val enabled = MediaFeatureSettings(imageEditorEnabled = true, videoEditorEnabled = true)
    private val payload = "verified onnx fixture".encodeToByteArray()
    private val spec = payload.toByteString().sha256().hex().let { sha ->
        AnalysisModelSpec(AnalysisModel.NUDE_NET, "test model", "test", "https://model.test", payload.size.toLong(), sha,
            ModelDistribution("https://model.test/model.onnx", payload.size.toLong(), sha))
    }
    private val transferStarted = CompletableDeferred<Unit>()
    private val gates = mutableListOf<MediaFeatureGate>()

    @BeforeTest fun setUp() = Dispatchers.setMain(StandardTestDispatcher())
    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
        FileSystem.SYSTEM.deleteRecursively(directory, false)
    }

    private fun viewModel() = FutachaAppViewModel(
        AppStateStore(BaseInMemoryPlatformStateStorage()),
        compatibilityStore = null,
        createAnalysisModels = { gate ->
            gates += gate
            ModelStore(gate, { directory }, {
                ModelDownloader { _: ModelDistribution, sink: BufferedSink ->
                    sink.write(payload, 0, 3); sink.emit(); transferStarted.complete(Unit)
                    awaitCancellation()
                }
            }, models = listOf(spec))
        }, lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()))
    )

    private fun ViewModelStore.hold(viewModel: FutachaAppViewModel): FutachaAppViewModel =
        ViewModelProvider.create(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T = viewModel as T
        })[FutachaAppViewModel::class]

    @Test fun theStoreIsMadeOnFirstUseWithTheViewModelsOwnGate() {
        val viewModel = viewModel()
        assertEquals(0, gates.size, "made before anything read it")
        val store = viewModel.analysisModels
        assertSame(store, viewModel.analysisModels)
        assertSame(viewModel.mediaFeatureGate, gates.single())
        // One gate per ViewModel, as it was one per remembered state store.
        assertNotSame(viewModel.mediaFeatureGate, viewModel().mediaFeatureGate)
    }

    @Test fun theContentTurningTheGateOffEndsADownloadAndTheStoreServesTheNextPermit() = runBlocking<Unit> {
        withTimeout(10_000) {
            val viewModel = viewModel()
            val gate = viewModel.mediaFeatureGate
            gate.update(enabled)
            val download = async { viewModel.analysisModels.download(AnalysisModel.NUDE_NET, gate.permit(MediaFeature.IMAGE_EDITOR)!!) }
            transferStarted.await()
            // What FutachaApp's content does when it leaves composition.
            gate.update(MediaFeatureSettings.Disabled)
            assertFailsWith<CancellationException> { download.await() }
            // The content that comes back sets the gate again; the same store answers (it was not closed).
            gate.update(enabled)
            assertNull(viewModel.analysisModels.verified(AnalysisModel.NUDE_NET, gate.permit(MediaFeature.IMAGE_EDITOR)!!))
            viewModel.analysisModels.closeAndAwait()
        }
    }

    @Test fun theViewModelsEndClosesTheStore() = runBlocking<Unit> {
        withTimeout(10_000) {
            val owner = ViewModelStore()
            val viewModel = owner.hold(viewModel())
            viewModel.mediaFeatureGate.update(enabled)
            val store = viewModel.analysisModels
            owner.clear()
            assertFailsWith<CancellationException> {
                store.verified(AnalysisModel.NUDE_NET, viewModel.mediaFeatureGate.permit(MediaFeature.IMAGE_EDITOR)!!)
            }
        }
    }

    @Test fun aViewModelThatNeverReadItMakesNoStore() {
        val owner = ViewModelStore()
        owner.hold(viewModel())
        owner.clear()
        assertEquals(0, gates.size)
    }
}
