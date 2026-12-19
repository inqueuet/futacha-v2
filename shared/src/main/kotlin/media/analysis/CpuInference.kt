package com.valoser.futacha.shared.media.analysis

/** Reusable FLOAT CPU buffer. Owned by an analysis session, never the UI or renderer. Public only for `:ai-ort`. */
interface InferenceTensor : AutoCloseable {
    val shape: List<Long>
    val size: Int
    fun write(values: FloatArray)
    /** Row writes avoid allocating a second full-size RGB float buffer. */
    fun writeSlice(values: FloatArray, offset: Int)
    fun read(): FloatArray
}

/** Public only for `:ai-ort`, which holds the ONNX Runtime behind it (11-7). */
interface CpuInferenceSession : AutoCloseable {
    val inputNames: Set<String>
    val outputNames: Set<String>
    /** One run per session at a time. Cancellation returns only after native execution ends.
     * [onRunning] reports the inference phase from the worker after all buffers are retained. */
    suspend fun run(inputs: Map<String, InferenceTensor>, outputs: Map<String, InferenceTensor>, onRunning: () -> Unit = {})
}


fun inferenceTensorSize(shape: List<Long>): Int {
    require(shape.size in 1..8)
    var size = 1L
    for (dimension in shape) {
        require(dimension > 0 && dimension <= MAX_TENSOR_ELEMENTS / size) { "推論テンソルのサイズが不正です" }
        size *= dimension
    }
    return size.toInt()
}
fun CpuInferenceSession.validateRun(inputs: Map<String, InferenceTensor>, outputs: Map<String, InferenceTensor>) {
    require(inputs.keys == inputNames) { "モデルの入力名が一致しません" }
    require(outputs.isNotEmpty() && outputs.keys.all { it in outputNames }) { "モデルの出力名が一致しません" }
    require(inputs.values.none { input -> outputs.values.any { it === input } }) { "推論の入出力バッファは分離してください" }
    // Two outputs written into one buffer would leave one of them as the other's values (2026-12-15: only inputs
    // against outputs were checked). Told apart by identity: two buffers of the same shape are two buffers.
    val outputBuffers = outputs.values.toList()
    require(outputBuffers.indices.all { i -> (0 until i).none { j -> outputBuffers[j] === outputBuffers[i] } }) {
        "推論の出力バッファは出力ごとに分けてください"
    }
}
private const val MAX_TENSOR_ELEMENTS = 16L * 1024 * 1024

fun InferenceTensor.validateSlice(values: FloatArray, offset: Int) {
    require(offset >= 0 && offset <= size && values.size <= size - offset)
}

/**
 * The CPU inference runtime behind [CpuInferenceSession] (11-7). `:ai-ort` holds the ONNX Runtime one, so `shared` sees
 * only this. Public only for `:ai-ort`.
 */
interface CpuInferenceBackend {
    fun createTensor(shape: List<Long>): InferenceTensor
    /** Blocking creation: the caller uses a worker dispatcher and closes an undelivered session. */
    fun openSession(path: String): CpuInferenceSession
}

/**
 * Where the runtime is registered. The first [current] without one looks up `:ai-ort`'s entry by name (it is not on
 * `shared`'s classpath, and with 11-8 it may arrive later), so no Application has to register it. A failed lookup is
 * remembered; [retry] (after the runtime has been fetched) allows one more.
 */
object CpuInferenceBackends {
    const val ENTRY_CLASS = "com.valoser.futacha.aiort.AiOrtEntry"
    private val registry = CpuInferenceBackendRegistry(ENTRY_CLASS)
    fun install(backend: CpuInferenceBackend) = registry.install(backend)
    fun current(): CpuInferenceBackend? = registry.current()
    fun retry() = registry.retry()
}

internal class CpuInferenceBackendRegistry(private val entryClass: String) {
    @Volatile private var backend: CpuInferenceBackend? = null
    @Volatile private var looked = false

    fun install(backend: CpuInferenceBackend) { this.backend = backend }

    @Synchronized fun current(): CpuInferenceBackend? {
        backend?.let { return it }
        if (!looked) {
            looked = true
            // The entry's run() calls install(); a missing or broken entry leaves the runtime missing.
            val _ = runCatching { (Class.forName(entryClass).getDeclaredConstructor().newInstance() as Runnable).run() }
        }
        return backend
    }

    @Synchronized fun retry() { looked = false }
}

/** The registered runtime, or the reason, shown where a missing model is shown. */
internal fun requireCpuInferenceBackend(
    backend: CpuInferenceBackend?,
    installer: AiFeatureInstaller? = AiFeatureInstallers.current
): CpuInferenceBackend {
    if (backend != null) return backend
    // 11-8: an AI entry used without the runtime starts fetching it (the model dialog shows how far it is).
    if (installer == null) throw IllegalStateException(AI_FEATURE_MISSING_MESSAGE)
    installer.install()
    throw IllegalStateException(AI_FEATURE_FETCHING_MESSAGE)
}
