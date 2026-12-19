package com.valoser.futacha.shared.ui.futaber

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A grip move that was not stored puts the stored order back; only the latest move counts. */
class FutaberDragOrderTest {
    private fun row(id: String) = FutaberPasteItem(id = id, text = id)
    private val a = row("a")
    private val b = row("b")
    private val c = row("c")
    private val stored = listOf(a, b, c)

    @Test fun aMoveNotStoredAfterTheFingerIsUpGoesBackAtOnce() {
        val order = FutaberDragOrder()
        order.started()
        val first = order.moved(listOf(b, a, c))
        order.stopped(stored)
        assertEquals(listOf(b, a, c), order.shown, "waits for the stored list")
        order.notSaved(first)
        assertNull(order.shown)
    }

    @Test fun aMoveNotStoredWhileTheFingerIsDownGoesBackWhenItIsLifted() {
        val order = FutaberDragOrder()
        order.started()
        val first = order.moved(listOf(b, a, c))
        order.notSaved(first)
        assertEquals(listOf(b, a, c), order.shown, "the finger still moves it")
        order.stopped(stored)
        assertNull(order.shown)
    }

    @Test fun anEarlierMoveNotStoredLeavesTheLaterOne() {
        val order = FutaberDragOrder()
        order.started()
        val first = order.moved(listOf(b, a, c))
        order.moved(listOf(b, c, a))
        order.notSaved(first)
        order.stopped(stored)
        assertEquals(listOf(b, c, a), order.shown, "the later move stores the whole order")
        order.storedChanged()
        assertNull(order.shown)
    }

    @Test fun aLaterMoveClearsAnEarlierFailureOfTheSameDrag() {
        val order = FutaberDragOrder()
        order.started()
        val first = order.moved(listOf(b, a, c))
        order.notSaved(first)
        order.moved(listOf(a, b, c))
        order.stopped(listOf(b, a, c))
        assertEquals(listOf(a, b, c), order.shown, "the latest move is still on its way")
    }

    @Test fun theStoredListComingBackWithTheMoveEndsIt() {
        val order = FutaberDragOrder()
        order.started()
        order.moved(listOf(b, a, c))
        order.storedChanged()
        assertEquals(listOf(b, a, c), order.shown, "not while the finger is down")
        order.stopped(listOf(b, a, c))
        assertNull(order.shown)
    }
}
