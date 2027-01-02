package com.tailrace.app.ui.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueOrderTest {
    private val rowOf: (Long) -> Float = { 100f }

    @Test
    fun aRowCanBeDraggedAgainOnceItsOrderIsSaved() {
        val order = QueueOrder(listOf(1, 2, 3))
        order.lift(1)
        assertTrue(order.drag(60f, rowOf))
        val saved = order.drop()
        assertEquals(listOf(2L, 1L, 3L), saved)
        // The queue comes back as it was saved.
        order.follow(saved!!)
        order.lift(1)
        assertTrue(order.drag(60f, rowOf))
        assertEquals(listOf(2L, 3L, 1L), order.drop())
    }

    @Test
    fun aRowMovesPastHalfOfItsNeighbourHoweverHighThatIs() {
        val order = QueueOrder(listOf(1, 2, 3))
        val tall: (Long) -> Float = { if (it == 2L) 300f else 100f }
        order.lift(1)
        assertFalse(order.drag(140f, tall))
        assertTrue(order.drag(20f, tall))
        assertEquals(listOf(2L, 1L, 3L), order.ids)
        // Held where the finger is: what the neighbour's height made of the way is taken off.
        assertEquals(-140f, order.offset, 0.01f)
        // Far in one go passes several.
        order.drag(400f, tall)
        assertEquals(listOf(2L, 3L, 1L), order.ids)
    }

    @Test
    fun aDownloadStartingDuringADragLeavesTheOrderOfTheRest() {
        val order = QueueOrder(listOf(1, 2, 3, 4))
        order.lift(4)
        order.drag(-160f, rowOf)
        assertEquals(listOf(1L, 4L, 2L, 3L), order.ids)
        order.follow(listOf(2, 3, 4, 5))
        assertEquals(listOf(4L, 2L, 3L, 5L), order.ids)
        assertEquals(4L, order.dragged)
        assertEquals(listOf(4L, 2L, 3L, 5L), order.drop())
    }

    @Test
    fun aDragTakenAwayPutsEverythingBack() {
        val order = QueueOrder(listOf(1, 2, 3))
        order.lift(1)
        order.drag(260f, rowOf)
        order.putBack()
        assertEquals(listOf(1L, 2L, 3L), order.ids)
        order.lift(1)
        assertNull("nothing moved, nothing to save", order.drop())
    }

    @Test
    fun anOrderBeingSavedIsNotTakenBackByTheOneBeforeIt() {
        val order = QueueOrder(listOf(1, 2, 3))
        assertTrue(order.moveOne(3, -1))
        // The database speaks once more before the new order is in it.
        order.follow(listOf(1, 2, 3))
        assertEquals(listOf(1L, 3L, 2L), order.ids)
        order.follow(listOf(1, 3, 2))
        assertEquals(listOf(1L, 3L, 2L), order.ids)
    }

    @Test
    fun anOrderThatCouldNotBeSavedDoesNotStayOnScreen() {
        val order = QueueOrder(listOf(1, 2, 3))
        order.moveOne(3, -1)
        order.follow(listOf(1, 2, 3))
        order.follow(listOf(1, 2, 3))
        assertEquals(listOf(1L, 2L, 3L), order.ids)
    }
}
