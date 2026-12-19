package com.valoser.futacha.shared.media.analysis

import org.junit.Assert.assertTrue
import org.junit.Test

/** A run never writes two outputs into one buffer, nor an output into an input (2026-12-15: outputs were not compared). */
class InferenceRunBuffersTest {
    private class Tensor(override val shape: List<Long>) : InferenceTensor {
        override val size: Int = inferenceTensorSize(shape)
        override fun write(values: FloatArray) = Unit
        override fun writeSlice(values: FloatArray, offset: Int) = Unit
        override fun read(): FloatArray = FloatArray(size)
        override fun close() = Unit
    }

    private val session = object : CpuInferenceSession {
        override val inputNames = setOf("image")
        override val outputNames = setOf("masks", "scores")
        override suspend fun run(inputs: Map<String, InferenceTensor>, outputs: Map<String, InferenceTensor>, onRunning: () -> Unit) = Unit
        override fun close() = Unit
    }

    private fun refused(block: () -> Unit) = runCatching(block).exceptionOrNull() is IllegalArgumentException

    @Test fun twoOutputsOnOneBufferAreRefused() {
        val shared = Tensor(listOf(1, 4))
        assertTrue(refused { session.validateRun(mapOf("image" to Tensor(listOf(1, 3))), mapOf("masks" to shared, "scores" to shared)) })
    }

    @Test fun twoBuffersOfTheSameShapeAreTwoBuffers() {
        assertTrue(!refused {
            session.validateRun(mapOf("image" to Tensor(listOf(1, 3))), mapOf("masks" to Tensor(listOf(1, 4)), "scores" to Tensor(listOf(1, 4))))
        })
    }

    @Test fun anOutputOnAnInputBufferIsRefused() {
        val image = Tensor(listOf(1, 3))
        assertTrue(refused { session.validateRun(mapOf("image" to image), mapOf("masks" to image)) })
    }
}
