package com.valoser.futacha.shared.audio.voicevox

import com.valoser.futacha.shared.download.AssetDistribution
import com.valoser.futacha.shared.download.AssetDownloader
import com.valoser.futacha.shared.testing.NeverCalled
import kotlinx.coroutines.*
import okio.*
import okio.Path.Companion.toPath
import kotlin.random.Random
import kotlin.test.*
import org.junit.Rule

/**
 * The voice data's turns: a mark belongs to its pack, the state is shown in the turn that decided it and checked again
 * after any change, a slow verification holds up no other reader, and an install's clean-up never changes how it ended.
 */
class VoiceAssetTurnsTest {
    @get:Rule val never = NeverCalled()

    private val pack = VoicePack("/fixture/0.vvm".toPath(), "/fixture/dict".toPath())

    /** A pack that failed verification is marked; a replacement whose removal of the former pack fails is ready. */
    @Test fun aMarkBelongsToItsPackAndNeverRefusesTheNextOne() = runBlocking<Unit> {
        val f = VoiceAssetFailureFixture()
        try {
            f.speaker.speak("壊れた音声")
            f.assets.refresh()
            assertEquals(VoiceAssetStage.FAILED, f.assets.state.value.stage, "the store marked the corrupt pack")
            val current = f.root.resolve(VoiceAssetManifest.PACK)
            val staging = f.root.resolve("${VoiceAssetManifest.PACK}.staging")
            val model = f.root.resolve("verified.vvm")
            FileSystem.SYSTEM.write(model) { writeUtf8("new model") }
            VoiceAssetManifest.files.forEach { file ->
                FileSystem.SYSTEM.createDirectories(staging.resolve("dict"))
                FileSystem.SYSTEM.write(staging.resolve("dict").resolve(file.name)) { writeUtf8("new") }
            }
            var refusedRemovals = 0
            val formerStays = object : ForwardingFileSystem(f.fileSystem) {
                override fun delete(path: Path, mustExist: Boolean) {
                    val setAside = f.root.resolve("${VoiceAssetManifest.PACK}.previous")
                    if (".previous" in path.toString() && FileSystem.SYSTEM.exists(setAside) && FileSystem.SYSTEM.exists(current)) {
                        refusedRemovals++
                        throw IOException("the former pack cannot be removed")
                    }
                    super.delete(path, mustExist)
                }
            }
            promoteVerifiedVoicePack(formerStays, model, staging, current)
            assertTrue(refusedRemovals > 0, "the removal of the former pack was refused")
            f.assets.refresh()
            assertTrue(f.assets.state.value.ready, "the new pack is not refused by the former pack's mark: ${f.assets.state.value}")
        } finally { f.close() }
    }

    @Test fun anEarlierVersionsMarkBesideTheFolderIsStillRead() = runBlocking<Unit> {
        val f = VoiceAssetFailureFixture()
        try {
            f.assets.refresh()
            assertTrue(f.assets.state.value.ready)
            FileSystem.SYSTEM.write(f.root.resolve("${VoiceAssetManifest.PACK}.invalid")) { writeUtf8("verification failed\n") }
            f.assets.refresh()
            assertEquals(VoiceAssetStage.FAILED, f.assets.state.value.stage)
        } finally { f.close() }
    }

    /** A delete by another store (a runtime of an earlier screen) moves [VoiceAssetStore.changes]; a refresh then sees it. */
    @Test fun aChangeByAnotherStoreIsCountedAndTheNextCheckSeesIt() = runBlocking<Unit> {
        val f = VoiceAssetFailureFixture()
        try {
            f.assets.refresh()
            assertTrue(f.assets.state.value.ready)
            val before = f.assets.changes.value
            VoiceAssetStore({ f.root }, { Long.MAX_VALUE }, downloader = { never("no transfer") }).delete()
            assertEquals(before + 1, f.assets.changes.value)
            f.assets.refresh()
            assertEquals(VoiceAssetStage.MISSING, f.assets.state.value.stage)
        } finally { f.close() }
    }

    @Test fun aTurnIsClosedOnceItsBlockEndsAndAFailedChangeIsCountedToo() = runBlocking<Unit> {
        val access = VoiceAssetAccess()
        val read = access.inspect { this }
        assertFalse(read.open)
        val leased = mutableListOf<VoiceAssetAccess.Turn>()
        access.lease { leased += this; pack }.close()
        assertFalse(leased.single().open)
        assertFailsWith<IOException> { access.mutate { throw IOException("a change that failed part way") } }
        assertEquals(1L, access.changes.value)
    }

    /** A check that is running holds up a delete until its turn ends, so nothing comes between the check and what it shows. */
    @Test fun aDeleteWaitsForACheckInItsTurn() = runBlocking<Unit> {
        val access = VoiceAssetAccess()
        val checking = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val check = async { access.inspect { checking.complete(Unit); release.await(); "shown" } }
        withTimeout(1_000) { checking.await() }
        var deleted = false
        val deletion = launch { access.mutate { deleted = true } }
        repeat(5) { yield() }
        assertFalse(deleted, "the delete came between a check and what it showed")
        release.complete(Unit)
        assertEquals("shown", withTimeout(1_000) { check.await() })
        withTimeout(1_000) { deletion.join() }
        assertTrue(deleted)
    }

    /** A slow verification (a lease's load hashes hundreds of MB) holds up neither another speaker nor a status check. */
    @Test fun aSlowVerificationHoldsUpNoOtherReader() = runBlocking<Unit> {
        val access = VoiceAssetAccess()
        val verifying = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = async(Dispatchers.Default) { access.lease { verifying.complete(Unit); release.await(); pack } }
        try {
            withTimeout(1_000) { verifying.await() }
            assertEquals("status", withTimeout(1_000) { access.inspectUnlessMutating { "status" } })
            withTimeout(1_000) { access.lease { pack } }.close()
            assertEquals("metadata", withTimeout(1_000) { access.inspect { "metadata" } })
        } finally { release.complete(Unit); slow.await().close() }
    }

    /** Once a delete waits for a speaker, a status check skips and a new speaker is refused at once. */
    @Test fun aWaitingDeleteStopsNewReadersAtOnce() = runBlocking<Unit> {
        val access = VoiceAssetAccess()
        val speaking = access.lease { pack }
        var deleted = false
        val deletion = launch(start = CoroutineStart.UNDISPATCHED) { access.mutate { deleted = true } }
        try {
            assertNull(withTimeout(1_000) { access.inspectUnlessMutating { "status" } })
            val refused = assertFailsWith<VoicePackUnavailableException> { withTimeout(1_000) { access.lease { pack } } }
            assertEquals(VOICE_PACK_BUSY_MESSAGE, refused.message)
            assertFalse(deleted)
        } finally { speaking.close() }
        withTimeout(1_000) { deletion.join() }
        assertTrue(deleted)
    }

    private enum class Ending { TRANSFER_FAILS, CANCELLED, NO_SPACE }
    private enum class Fault { CLOSE, STAGING }

    /** Every ending an install reaches here, against its transport's close and its staging's removal failing. */
    @Test fun anInstallsCleanUpNeverChangesHowItEnded() = runBlocking<Unit> {
        val injected = mutableMapOf<Pair<Ending, Fault>, Int>()
        for (ending in Ending.entries) for (faults in listOf(emptySet(), setOf(Fault.CLOSE), setOf(Fault.STAGING), Fault.entries.toSet())) {
            val root = FileSystem.SYSTEM_TEMPORARY_DIRECTORY.resolve("voice-ending-${Random.nextLong()}")
            val former = root.resolve("former-data")
            FileSystem.SYSTEM.createDirectories(root)
            FileSystem.SYSTEM.write(former) { writeUtf8("kept") }
            var stagingArmed = false
            val fs = object : ForwardingFileSystem(FileSystem.SYSTEM) {
                override fun delete(path: Path, mustExist: Boolean) {
                    if (stagingArmed && Fault.STAGING in faults && path.name == "${VoiceAssetManifest.PACK}.staging") {
                        injected.merge(ending to Fault.STAGING, 1, Int::plus)
                        throw IOException("the staging folder cannot be removed")
                    }
                    super.delete(path, mustExist)
                }
            }
            val started = CompletableDeferred<Unit>()
            val transport = object : AssetDownloader, AutoCloseable {
                override suspend fun download(distribution: AssetDistribution, sink: BufferedSink) {
                    stagingArmed = true
                    started.complete(Unit)
                    when (ending) {
                        Ending.TRANSFER_FAILS -> throw IOException("the transfer was cut")
                        else -> awaitCancellation()
                    }
                }
                override fun close() {
                    if (Fault.CLOSE in faults) {
                        injected.merge(ending to Fault.CLOSE, 1, Int::plus)
                        throw IOException("the transport cannot be closed")
                    }
                }
            }
            val space = if (ending == Ending.NO_SPACE) {
                FileSystem.SYSTEM.write(root.resolve("${VoiceAssetManifest.dictionary.sha256}.part")) { writeUtf8("1234567") }
                stagingArmed = true
                VoiceAssetManifest.STAGING_SPACE_BYTES - 7
            } else Long.MAX_VALUE
            val store = VoiceAssetStore({ root }, { space }, fs, downloader = { transport })
            val label = "$ending with $faults"
            try {
                when (ending) {
                    Ending.TRANSFER_FAILS -> {
                        val failure = assertFailsWith<IOException>(label) { store.install() }
                        assertEquals("the transfer was cut", failure.message, label)
                        assertEquals(VoiceAssetStage.FAILED, store.state.value.stage, label)
                    }
                    Ending.CANCELLED -> {
                        val install = launch(Dispatchers.Default) { store.install() }
                        withTimeout(5_000) { started.await() }
                        install.cancelAndJoin()
                        assertTrue(install.isCancelled, label)
                        assertEquals(VoiceAssetStage.PAUSED, store.state.value.stage, label)
                    }
                    Ending.NO_SPACE -> {
                        val failure = assertFailsWith<VoiceAssetUserException>(label) { store.install() }
                        assertEquals(VOICE_ASSET_CAPACITY_FAILURE, failure.message, label)
                        assertEquals(VOICE_ASSET_CAPACITY_FAILURE, store.state.value.message, label)
                    }
                }
                assertEquals("kept", FileSystem.SYSTEM.read(former) { readUtf8() }, label)
            } finally { FileSystem.SYSTEM.deleteRecursively(root, false) }
        }
        // Zero is not a pass: every fault was made in every ending.
        for (ending in Ending.entries) for (fault in Fault.entries) {
            assertTrue((injected[ending to fault] ?: 0) > 0, "no $fault fault was made when the install ended by $ending")
        }
    }
}
