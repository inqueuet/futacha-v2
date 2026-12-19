package com.valoser.futacha.shared.media.analysis


import com.valoser.futacha.shared.media.video.model.MosaicBounds
import kotlin.math.abs

internal data class TrackingStep(val bounds: MosaicBounds, val uncertain: Boolean)


internal fun sceneChanged(a: AnalysisFrame?, b: AnalysisFrame): Boolean {
    require(b.gray.size == b.width * b.height)
    if (a == null) return false
    require(a.gray.size == a.width * a.height)
    if (a.width != b.width || a.height != b.height || abs(b.timeUs - a.timeUs) > 500_000) return true
    var difference = 0L; var count = 0
    for (i in b.gray.indices step 32) {
        difference += abs((a.gray[i].toInt() and 255) - (b.gray[i].toInt() and 255))
        count++
    }
    return count > 0 && difference.toDouble() / count > 48
}

internal fun validateTrackingFrame(frame: AnalysisFrame) {
    require(frame.gray.size == frame.width * frame.height) { "追尾用の輝度画像がありません" }
}

/** JNI entry points are kept by the Android release rules. */
internal object TrackingNative {
    private val library = com.valoser.futacha.shared.util.NativeOnce { System.loadLibrary("futacha_tracking_bridge") }
    /** Before the first tracker: every other entry point takes a tracker [create] made. */
    fun ensureLoaded() = library.get()
    external fun create(): Long
    external fun destroy(tracker: Long)
    external fun seed(tracker: Long, gray: ByteArray, width: Int, height: Int,
                      x: Float, y: Float, w: Float, h: Float): Int
    external fun step(tracker: Long, gray: ByteArray, width: Int, height: Int,
                      sceneCut: Boolean, output: FloatArray): Int
}

// A missing bridge is an UnsatisfiedLinkError (later NoClassDefFoundError), which the editors'
// `catch (Exception)` never saw; report it as an ordinary failure (B-13).
private fun createNativeTracker(): Long = try { TrackingNative.ensureLoaded(); TrackingNative.create() }
    catch (failure: LinkageError) { throw IllegalStateException("追尾ライブラリを読み込めません", failure) }

/** The same sparse LK tracker, thresholds and cumulative polygon as iOS/desktop. */
internal class OpticalFlowTracker constructor() : AutoCloseable {
    private var pointer = createNativeTracker().also { check(it != 0L) { "追尾ライブラリを読み込めません" } }

    fun seed(frame: AnalysisFrame, region: MosaicBounds) {
        check(pointer != 0L); validateTrackingFrame(frame)
        require(region == region.constrained() && listOf(region.centerX, region.centerY, region.width, region.height).all(Float::isFinite))
        check(TrackingNative.seed(pointer, frame.gray, frame.width, frame.height,
            region.centerX, region.centerY, region.width, region.height) == 0) { "追尾の開始位置を読み取れません" }
    }

    fun step(frame: AnalysisFrame, sceneCut: Boolean = false): TrackingStep {
        check(pointer != 0L); validateTrackingFrame(frame)
        val output = FloatArray(5)
        check(TrackingNative.step(pointer, frame.gray, frame.width, frame.height, sceneCut, output) == 0) { "動画の追尾処理に失敗しました" }
        return TrackingStep(MosaicBounds(output[0], output[1], output[2], output[3]).constrained(), output[4] != 0f)
    }

    override fun close() {
        if (pointer != 0L) { TrackingNative.destroy(pointer); pointer = 0L }
    }
}
