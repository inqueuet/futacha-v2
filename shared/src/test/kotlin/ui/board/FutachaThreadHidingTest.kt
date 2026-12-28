package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.snapshots.Snapshot
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.PictureNgInput
import com.valoser.futacha.shared.classic.PictureVerdicts
import com.valoser.futacha.shared.ui.board.thread.FutachaThreadHiding
import com.valoser.futacha.shared.ui.board.thread.ReadAloudSegment
import com.valoser.futacha.shared.ui.board.thread.ThreadReadAloudRunnerCallbacks
import com.valoser.futacha.shared.ui.board.thread.ThreadScreenReadAloudDependencies
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

/** ふたちゃ's voice waits while the rules or a picture are being looked at, and says nothing of what they hide. */
class FutachaThreadHidingTest {
    private val rule = ClassicNgRule("r", ClassicNgKind.THREAD_IMAGE_PHASH, "*", "0000000000000000", 0L)
    private val posts = listOf("1", "2", "3")
    private fun hiding() = FutachaThreadHiding().apply { pictureInput = PictureNgInput(posts, listOf(rule), 8) }

    @Test fun nothingIsReadBeforeTheRulesAndThePictureSaidSo() = runBlocking {
        val hiding = hiding()
        val waiting = async { hiding.mayBeRead("1") }
        repeat(20) { yield() }
        assertTrue(waiting.isActive, "the rules have not looked at the page")
        hiding.hiddenIds = setOf("3")
        Snapshot.sendApplyNotifications()
        repeat(20) { yield() }
        assertTrue(waiting.isActive, "its picture is not judged")
        assertEquals(false, hiding.mayBeRead("3"), "what the rules hide needs no picture")
        hiding.pictures = PictureVerdicts(hiding.pictureInput, setOf("2"), emptySet(), ended = true)
        Snapshot.sendApplyNotifications()
        assertEquals(true, withTimeout(5_000) { waiting.await() })
        assertEquals(false, hiding.mayBeRead("2"))
    }

    @Test fun theReadingLeavesOutWhatMayNotBeRead() = runBlocking {
        val segments = posts.mapIndexed { index, id -> ReadAloudSegment(index, id, "本文$id") }
        val hiding = hiding().apply {
            hiddenIds = emptySet()
            pictures = PictureVerdicts(pictureInput, setOf("2"), setOf("3"), ended = true)
        }
        val spoken = mutableListOf<String>()
        val dependencies = ThreadScreenReadAloudDependencies(currentSegments = { segments }, mayBeRead = hiding::mayBeRead)
        val _ = dependencies.runSession(0, segments, { true }, { false },
            ThreadReadAloudRunnerCallbacks(speakSegment = { spoken += it.body }, hintNextSegments = { told -> told.forEach { next -> spoken += "next ${next.body}" } }))
        assertEquals(listOf("本文1"), spoken)
    }
}
