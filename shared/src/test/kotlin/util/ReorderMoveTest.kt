package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.model.BoardSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * 並べ替え（Phase 14 段 4、11-4）：Reorderable が知らせる 1 回の移動ごとの並び。6 か所すべてがこれを使う。
 * 1 回のドラッグで何行も動く事（スレ1447418590「ドラッグした時固まる」）は BoardDragReorderInstrumentedTest で見る。
 */
class ReorderMoveTest {
    private val boards = (1..5).map { BoardSummary("b$it", "B$it", "", "https://may.2chan.net/b$it/", "") }
    private fun List<BoardSummary>.move(from: String, to: String) = movedByKey(from, to) { it.id }

    @Test fun movesTheItemToTheOtherOnesPlace() {
        assertEquals(listOf("b2", "b1", "b3", "b4", "b5"), boards.move("b1", "b2").map { it.id })
        assertEquals(listOf("b5", "b1", "b2", "b3", "b4"), boards.move("b5", "b1").map { it.id })
        // Successive moves of one drag build on each other.
        val threeDown = listOf("b2", "b3", "b4").fold(boards) { order, to -> order.move("b1", to) }
        assertEquals(listOf("b2", "b3", "b4", "b1", "b5"), threeDown.map { it.id })
    }

    @Test fun anUnknownKeyOrTheSamePlaceLeavesTheList() {
        assertSame(boards, boards.move("gone", "b2"))
        assertSame(boards, boards.move("b1", "gone"))
        assertSame(boards, boards.move("b3", "b3"))
    }
}
