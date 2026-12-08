@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
package com.valoser.futacha

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.valoser.futacha.shared.media.MediaFeature
import com.valoser.futacha.shared.media.MediaFeatureGate
import com.valoser.futacha.shared.media.MediaFeatureSettings
import com.valoser.futacha.shared.media.analysis.AnalysisModel
import com.valoser.futacha.shared.media.analysis.AnalysisModelSpec
import com.valoser.futacha.shared.media.analysis.CpuInferenceBackends
import com.valoser.futacha.shared.media.analysis.DetectionSettings
import com.valoser.futacha.shared.media.analysis.ImageSensitiveAnalyser
import com.valoser.futacha.shared.media.analysis.ModelDistribution
import com.valoser.futacha.shared.media.analysis.ModelDownloader
import com.valoser.futacha.shared.media.analysis.ModelStore
import com.valoser.futacha.shared.media.edit.EditRaster
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/**
 * Phase 12, 12-2: one detection run to the end through the ONNX Runtime the app finds, which in a benchmarkRelease
 * build is only the :feature_ai split once it has been imported. The same steps, model and image as the inference
 * contract's genitalDetectionsCoverTheExpectedPixelsAfterNativeInference (shared/src/inferenceTestFixtures): the
 * fixture detector model and an 80x48 raster, nothing fetched. The candidates go to the broadcast's result data
 * (`futacha detect|backend=…|candidates=…`) for tools/dev/ai-split.sh, which compares them with what
 * BenchmarkDetectionReferenceInstrumentedTest prints from the debug build (ORT in the base) on the same device.
 *
 * Only in the benchmarkRelease build (this source set and its manifest); DUMP, so only the shell can send to it.
 */
class BenchmarkDetectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val pending = goAsync()
        Thread {
            val line = runCatching { runBlocking { detectOnce(context) } }
                .onFailure { Log.e(TAG, "The benchmark detection failed", it) }
                .getOrElse { "futacha detect|error=${it.javaClass.name}: ${it.message}" }
            Log.i(TAG, line)
            pending.resultData = line
            pending.resultCode = if (line.contains("|candidates=")) Activity.RESULT_OK else Activity.RESULT_CANCELED
            pending.finish()
        }.start()
    }

    private suspend fun detectOnce(context: Context): String {
        // The split may have arrived after the first look in this process.
        com.google.android.play.core.splitcompat.SplitCompat.install(context.applicationContext)
        CpuInferenceBackends.retry()
        val backend = CpuInferenceBackends.current() ?: run {
            // The registry swallows why the entry did not load; ask once more here to report it.
            val why = runCatching {
                (Class.forName(CpuInferenceBackends.ENTRY_CLASS).getDeclaredConstructor().newInstance() as Runnable).run()
            }.exceptionOrNull()?.let { "${it.javaClass.name}: ${it.message} / cause ${it.cause}" } ?: "the entry ran but installed nothing"
            return "futacha detect|error=no ONNX Runtime ($why)"
        }
        val data = DETECTOR.decodeBase64()!!.toByteArray()
        val hash = data.toByteString().sha256().hex()
        val spec = AnalysisModelSpec(AnalysisModel.NUDE_NET, "fixture", "fixture", "https://model.test", data.size.toLong(), hash,
            ModelDistribution("https://model.test/detector.onnx", data.size.toLong(), hash))
        val gate = MediaFeatureGate().apply { update(MediaFeatureSettings(imageEditorEnabled = true)) }
        val permit = gate.permit(MediaFeature.IMAGE_EDITOR)!!
        val path = context.cacheDir.resolve("benchmark-detection").toOkioPath()
        FileSystem.SYSTEM.deleteRecursively(path, mustExist = false)
        val store = ModelStore(gate, directory = { path }, downloader = { ModelDownloader { _, _ -> error("Unexpected network") } }, models = listOf(spec))
        return try {
            store.import(spec.id, permit) { Buffer().write(data) }
            val original = EditRaster(80, 48, IntArray(80 * 48) { if (it % 80 < 40) 0xffff0000.toInt() else 0xff00ff00.toInt() })
            val candidates = ImageSensitiveAnalyser.detect(original, DetectionSettings(), store, gate, permit) { _, _ -> }
            "futacha detect|backend=${backend.javaClass.name}|candidates=${candidates.map { "${it.label}:${it.bounds}" }}"
        } finally {
            store.closeAndAwait()
            FileSystem.SYSTEM.deleteRecursively(path, mustExist = false)
        }
    }

    private companion object {
        const val TAG = "BenchmarkDetection"
        const val ACTION = "com.valoser.futacha.action.RUN_BENCHMARK_DETECTION"
        /** InferenceFixtures.detector() (shared/src/inferenceTestFixtures), byte for byte. */
        const val DETECTOR = "CAg6mQIKHwoFc2hhcGUSBXplcm9zIg9Db25zdGFudE9mU2hhcGUKLAoFemVyb3MKB2luZGljZXMKBnZhbHVlcxIHb3V0cHV0MCIJU2NhdHRlck5EEghkZXRlY3RvcioRCAMQBzoEARa0EEIFc2hhcGUqLwgKCAMQBzoeAAAAAAEAAAIAAAMAAAgAAAABAAEBAAIBAAMBABIBQgdpbmRpY2VzKjYIChABIigAACBDAADAQgAAoEIAAKBCzcxMPwAAcEMAAMBCAAAgQgAAIEJmZmY/QgZ2YWx1ZXNaIgoGaW1hZ2VzEhgKFggBEhIKAggBCgIIAwoDCMACCgMIwAJiHgoHb3V0cHV0MBITChEIARINCgIIAQoCCBYKAwi0EEIECgAQDQ=="
    }
}
