package com.tailrace.app.engine.torrent

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PriorityPlanTest {
    private fun span(first: Int, last: Int, pad: Boolean = false, size: Long = 1_000) = FileSpan(first, last, pad, size)

    /** Three files over ten pieces: A in 0–2, B in 2–4 (sharing piece 2 with A), C in 5–9. */
    private val three = listOf(span(0, 2), span(2, 4), span(5, 9))

    @Test
    fun piecesOnlyOfASkippedFileAreNotFetched() {
        val plan = PriorityPlan.of("101", three, 10, firstLast = false)

        assertArrayEquals(intArrayOf(4, 0, 4), plan.files)
        // Piece 2 is A's too: it is fetched, B's part of it going to libtorrent's parts file.
        assertArrayEquals(intArrayOf(4, 4, 4, 0, 0, 4, 4, 4, 4, 4), plan.pieces)
    }

    @Test
    fun aSharedPieceTakesTheHigherPriority() {
        // A low, B high: piece 2 is B's priority.
        val plan = PriorityPlan.of("32", three.take(2), 5, firstLast = false)

        assertArrayEquals(intArrayOf(1, 1, 7, 7, 7), plan.pieces)
    }

    @Test
    fun paddingIsNeverFetched() {
        // A v2 torrent: a padding file between A and B, listed by index like any other.
        val spans = listOf(span(0, 1), span(1, 1, pad = true), span(2, 3))
        val plan = PriorityPlan.of("110", spans, 4, firstLast = false)

        assertArrayEquals(intArrayOf(4, 0, 0), plan.files)
        assertArrayEquals(intArrayOf(4, 4, 0, 0), plan.pieces)
    }

    @Test
    fun emptyFilesGiveNoPieces() {
        val spans = listOf(span(0, 1), span(2, 1, size = 0), span(2, 3))
        val plan = PriorityPlan.of("120", spans, 4, firstLast = true)

        assertEquals(7, plan.files[1])
        assertArrayEquals(intArrayOf(7, 7, 0, 0), plan.pieces)
    }

    @Test
    fun withoutFirstAndLastThePiecesAreWhatTheFilesGive() {
        val plan = PriorityPlan.of("121", three, 10, firstLast = false)

        assertArrayEquals(plan.derived, plan.pieces)
    }

    @Test
    fun firstAndLastPiecesAreRaisedOnlyForWantedFiles() {
        val plan = PriorityPlan.of("101", three, 10, firstLast = true)

        // A's ends (0, 2) and C's (5, 9) raised; B is left out, so 3 and 4 stay unfetched.
        assertArrayEquals(intArrayOf(7, 4, 7, 0, 0, 7, 4, 4, 4, 7), plan.pieces)
        // What the files alone give is kept apart: libtorrent sets that itself when files change.
        assertArrayEquals(intArrayOf(4, 4, 4, 0, 0, 4, 4, 4, 4, 4), plan.derived)
    }

    @Test
    fun noOrAShortChoiceMeansNormal() {
        assertArrayEquals(intArrayOf(4, 4, 4), PriorityPlan.of(null, three, 10, firstLast = false).files)
        assertArrayEquals(intArrayOf(0, 4, 4), PriorityPlan.of("0", three, 10, firstLast = false).files)
    }

    @Test
    fun piecesPastTheEndAreIgnored() {
        // A layout claiming more pieces than there are never reaches past the array.
        val plan = PriorityPlan.of(null, listOf(span(0, 12)), 10, firstLast = true)

        assertEquals(10, plan.pieces.size)
        assertEquals(7, plan.pieces[0])
    }

    @Test
    fun plansCompareByContent() {
        assertEquals(PriorityPlan.of("101", three, 10, false), PriorityPlan.of("101", three, 10, false))
        assertNotEquals(PriorityPlan.of("101", three, 10, false), PriorityPlan.of("100", three, 10, false))
        assertNotEquals(PriorityPlan.of("101", three, 10, false), PriorityPlan.of("101", three, 10, true))
    }

    @Test
    fun wantsMoreOnlyForAFileSkippedBefore() {
        assertTrue(PriorityPlan.wantsMore("010", "110"))
        // Past the end of the string a file is Normal: one made longer wants nothing new.
        assertFalse(PriorityPlan.wantsMore("01", "011"))
        assertTrue(PriorityPlan.wantsMore("010", null))
        // Skipped more, or a priority changed among wanted files: nothing more to fetch.
        assertFalse(PriorityPlan.wantsMore("111", "100"))
        assertFalse(PriorityPlan.wantsMore("123", "321"))
        assertFalse(PriorityPlan.wantsMore(null, "0"))
    }
}
