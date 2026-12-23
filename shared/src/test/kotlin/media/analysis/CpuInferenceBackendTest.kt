package com.valoser.futacha.shared.media.analysis

import com.valoser.futacha.shared.media.*
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import kotlin.random.Random
import kotlin.test.*
import org.junit.Rule

/** 11-7: the runtime is looked up by name once, and without it the editors say so where a missing model is said. */
class CpuInferenceBackendTest {
    @get:Rule val never = NeverCalled()

    private object Fake : CpuInferenceBackend {
        override fun createTensor(shape: List<Long>): InferenceTensor = error("unused")
        override fun openSession(path: String): CpuInferenceSession = error("unused")
    }

    class TestEntry : Runnable {
        override fun run() { runs++; target?.install(Fake) }
        companion object {
            internal var target: CpuInferenceBackendRegistry? = null
            var runs = 0
        }
    }

    @AfterTest fun reset() { TestEntry.target = null; TestEntry.runs = 0 }

    @Test fun aMissingEntryIsLookedUpOnceUntilRetried() {
        val registry = CpuInferenceBackendRegistry("com.valoser.futacha.missing.NoEntry")
        assertNull(registry.current())
        assertNull(registry.current())
        registry.retry()
        assertNull(registry.current())
        registry.install(Fake)
        assertSame(Fake, registry.current())
    }

    @Test fun theEntryFoundByNameRegistersTheRuntimeOnce() {
        val registry = CpuInferenceBackendRegistry(TestEntry::class.java.name)
        TestEntry.target = registry
        assertSame(Fake, registry.current())
        assertSame(Fake, registry.current())
        assertEquals(1, TestEntry.runs)
    }

    @Test fun theEditorsSayTheRuntimeIsMissingBeforeLookingForModels() = runBlocking {
        val directory = FileSystem.SYSTEM_TEMPORARY_DIRECTORY.resolve("backend-missing-${Random.nextLong()}")
        val gate = MediaFeatureGate().apply { update(MediaFeatureSettings(imageEditorEnabled = true, videoEditorEnabled = true)) }
        val store = ModelStore(gate, { directory }, { never("no download in this test") })
        try {
            val permit = gate.permit(MediaFeature.IMAGE_EDITOR)!!
            val detector = assertFailsWith<IllegalStateException> {
                SensitiveDetector.open(DetectorModel.REAL, store, gate, permit) { null }
            }
            assertEquals("AI の部品がまだありません", detector.message)
            val segmenter = assertFailsWith<IllegalStateException> { MobileSamSegmenter.open(store, gate, permit) { null } }
            assertEquals("AI の部品がまだありません", segmenter.message)
        } finally {
            store.closeAndAwait()
            FileSystem.SYSTEM.deleteRecursively(directory, mustExist = false)
        }
    }
}
