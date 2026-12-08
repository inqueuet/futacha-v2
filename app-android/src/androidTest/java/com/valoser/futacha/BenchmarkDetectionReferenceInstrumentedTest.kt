@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
package com.valoser.futacha

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.media.MediaFeature
import com.valoser.futacha.shared.media.MediaFeatureGate
import com.valoser.futacha.shared.media.MediaFeatureSettings
import com.valoser.futacha.shared.media.analysis.AnalysisModel
import com.valoser.futacha.shared.media.analysis.AnalysisModelSpec
import com.valoser.futacha.shared.media.analysis.CpuInferenceBackends
import com.valoser.futacha.shared.media.analysis.DetectionSettings
import com.valoser.futacha.shared.media.analysis.ImageSensitiveAnalyser
import com.valoser.futacha.shared.media.analysis.InferenceFixtures
import com.valoser.futacha.shared.media.analysis.ModelDistribution
import com.valoser.futacha.shared.media.analysis.ModelDownloader
import com.valoser.futacha.shared.media.analysis.ModelStore
import com.valoser.futacha.shared.media.edit.EditRaster
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Phase 12, 12-2: the reference for BenchmarkDetectionReceiver (benchmarkRelease). The same detection — the fixture
 * detector model, the same 80x48 raster — on the debug build, whose base has the ONNX Runtime. The line it reports
 * (`futacha-detect=…`) is compared by tools/dev/ai-split.sh with the receiver's line from the imported split on the
 * same device. Records only; CpuInferenceInstrumentedTest asserts the detection itself.
 */
class BenchmarkDetectionReferenceInstrumentedTest {
    @Test fun detectionReference() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val backend = CpuInferenceBackends.current()
        assertNotNull("the debug build has the ONNX Runtime in its base", backend)
        val data = InferenceFixtures.detector()
        val hash = data.toByteString().sha256().hex()
        val spec = AnalysisModelSpec(AnalysisModel.NUDE_NET, "fixture", "fixture", "https://model.test", data.size.toLong(), hash,
            ModelDistribution("https://model.test/detector.onnx", data.size.toLong(), hash))
        val gate = MediaFeatureGate().apply { update(MediaFeatureSettings(imageEditorEnabled = true)) }
        val permit = gate.permit(MediaFeature.IMAGE_EDITOR)!!
        val path = context.cacheDir.resolve("benchmark-detection-reference").toOkioPath()
        FileSystem.SYSTEM.deleteRecursively(path, mustExist = false)
        val store = ModelStore(gate, directory = { path }, downloader = { ModelDownloader { _, _ -> error("Unexpected network") } }, models = listOf(spec))
        try {
            store.import(spec.id, permit) { Buffer().write(data) }
            val original = EditRaster(80, 48, IntArray(80 * 48) { if (it % 80 < 40) 0xffff0000.toInt() else 0xff00ff00.toInt() })
            val candidates = ImageSensitiveAnalyser.detect(original, DetectionSettings(), store, gate, permit) { _, _ -> }
            val line = "futacha detect|backend=${backend!!.javaClass.name}|candidates=${candidates.map { "${it.label}:${it.bounds}" }}"
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("futacha-detect", line) })
        } finally {
            store.closeAndAwait()
            FileSystem.SYSTEM.deleteRecursively(path, mustExist = false)
        }
    }
}
