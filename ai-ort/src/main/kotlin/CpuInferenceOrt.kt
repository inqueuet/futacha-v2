package com.valoser.futacha.aiort

import ai.onnxruntime.*
import com.valoser.futacha.shared.media.analysis.*
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// Made on the first use (none when the optional editors are disabled), and made again after a failure: the AI feature
// module may be installed into the running app after a first try found no library.
private val cpuOrtEnvironment = com.valoser.futacha.shared.util.NativeOnce {
    preloadOrtCore()
    OrtEnvironment.getEnvironment("futacha-offline-editing").apply { setTelemetry(false) }
}

/**
 * 11-8: fetched from Play into a running app, the feature's libraries are found through SplitCompat's class loader
 * paths, but the linker namespace does not search them for DT_NEEDED, so libonnxruntime4j_jni.so failed with
 * "library libonnxruntime.so not found" (API 35, --local-testing). Loading libonnxruntime.so by its full path first
 * makes it already loaded by name when ORT loads its JNI library. In the base reference app (debug, GitHub) the path is the
 * ordinary one and this changes nothing.
 */
private fun preloadOrtCore() {
    val loader = OrtCpuInferenceBackend::class.java.classLoader as? dalvik.system.BaseDexClassLoader ?: return
    loader.findLibrary("onnxruntime")?.let(System::load)
}

// A missing or unloadable ONNX Runtime is a LinkageError (UnsatisfiedLinkError, then
// ExceptionInInitializerError/NoClassDefFoundError), which callers catching Exception never saw (B-13).
private fun ortEnvironment(): OrtEnvironment = try { cpuOrtEnvironment.get() }
    catch (failure: LinkageError) { throw IllegalStateException("解析ライブラリを読み込めません", failure) }


private data class JvmTensorData(val buffer: FloatBuffer, val tensor: OnnxTensor)
private class JvmInferenceTensor(override val shape: List<Long>) : InferenceTensor {
    override val size = inferenceTensorSize(shape)
    val resource: InferenceResource<JvmTensorData>
    init {
        val buffer = ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val tensor = OnnxTensor.createTensor(ortEnvironment(), buffer, shape.toLongArray())
        resource = InferenceResource(JvmTensorData(buffer, tensor)) { it.tensor.close() }
    }
    override fun write(values: FloatArray) {
        require(values.size == size)
        writeSlice(values, 0)
    }
    override fun writeSlice(values: FloatArray, offset: Int) {
        validateSlice(values, offset)
        resource.retain().use { it.value.buffer.duplicate().apply { position(offset); put(values) } }
    }
    override fun read(): FloatArray = resource.retain().use { pin ->
        FloatArray(size).also { pin.value.buffer.duplicate().apply { position(0); get(it) } }
    }
    override fun close() = resource.close()
}

/** The ONNX Runtime CPU backend (11-7: moved here from `shared`, unchanged). */
internal object OrtCpuInferenceBackend : CpuInferenceBackend {
    // The environment first: it preloads libonnxruntime.so before any ORT class (SessionOptions, OnnxTensor) loads
    // the JNI library by name.
    override fun createTensor(shape: List<Long>): InferenceTensor { ortEnvironment(); return JvmInferenceTensor(shape.toList()) }
    override fun openSession(path: String): CpuInferenceSession { ortEnvironment(); return openCpuInferenceSession(path) }
}

/**
 * Found by name by [CpuInferenceBackends] (its first `current()`), so the name and the no-argument constructor are kept
 * (consumer-rules.pro). Registering loads no native code: ONNX Runtime loads with the first session, as before.
 */
class AiOrtEntry : Runnable {
    override fun run() = CpuInferenceBackends.install(OrtCpuInferenceBackend)
}

/** Blocking creation: caller must use a worker dispatcher and close an undelivered session. */
private fun openCpuInferenceSession(path: String): CpuInferenceSession {
    val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2); options.setInterOpNumThreads(1)
        options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        options.addConfigEntry("session.inter_op.allow_spinning", "0")
        ortEnvironment().createSession(path, options)
    }
    try { return JvmCpuSession(session, session.inputNames.toSet(), session.outputNames.toSet()) }
    catch (failure: Throwable) { session.close(); throw failure }
}

private class JvmCpuSession(
    session: OrtSession,
    override val inputNames: Set<String>,
    override val outputNames: Set<String>
) : CpuInferenceSession {
    private val resource = InferenceResource(session) { it.close() }
    private val mutex = Mutex()
    private val active = MutableStateFlow<InferenceResource<OrtSession.RunOptions>?>(null)

    override suspend fun run(inputs: Map<String, InferenceTensor>, outputs: Map<String, InferenceTensor>, onRunning: () -> Unit) = mutex.withLock {
        validateRun(inputs, outputs)
        withContext(AppDispatchers.io) {
            resource.retain().use { session ->
                val pins = mutableListOf<InferenceLease<JvmTensorData>>()
                try {
                    fun borrow(tensor: InferenceTensor): OnnxTensor =
                        (tensor as JvmInferenceTensor).resource.retain().also { pins += it }.value.tensor
                    val nativeInputs = inputs.mapValues { borrow(it.value) }
                    val nativeOutputs = outputs.mapValues { borrow(it.value) }
                    val options = InferenceResource(OrtSession.RunOptions()) { it.close() }
                    active.value = options
                    try {
                        suspendCancellableCoroutine { continuation ->
                            continuation.invokeOnCancellation { terminate(options) }
                            try {
                                if (resource.isClosed) throw CancellationException("推論セッションは終了しました")
                                if (continuation.isActive) {
                                    options.retain().use { run ->
                                        onRunning()
                                        session.value.run(nativeInputs, emptySet(), nativeOutputs, run.value).use { result ->
                                            check((0 until result.size()).none { result.isResultOwner(it) }) { "推論の出力バッファを再利用できません" }
                                        }
                                    }
                                }
                                if (resource.isClosed) throw CancellationException("推論セッションは終了しました")
                                continuation.resume(Unit)
                            } catch (failure: Throwable) {
                                continuation.resumeWithException(if (resource.isClosed) CancellationException("推論セッションは終了しました", failure) else failure)
                            }
                        }
                    } finally { active.compareAndSet(options, null); options.close() }
                } finally { pins.asReversed().forEach { it.close() } }
            }
        }
    }
    private fun terminate(options: InferenceResource<OrtSession.RunOptions>) {
        options.tryRetain()?.use { it.value.setTerminate(true) }
    }
    override fun close() {
        resource.close()
        active.value?.let(::terminate)
    }
}
