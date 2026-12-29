package com.tailrace.app.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressBeatsTest {
    private var on = true
    private val beats = ProgressBeats { on }

    @Test
    fun progressIsRedrawnRarelyWhileTheScreenIsOff() {
        assertTrue((1..5).all { beats.next() })
        on = false
        assertEquals(4, (1..60).count { beats.next() })
        assertFalse(beats.next())
        // Up to date as soon as someone looks again.
        on = true
        assertTrue(beats.next())
    }
}
