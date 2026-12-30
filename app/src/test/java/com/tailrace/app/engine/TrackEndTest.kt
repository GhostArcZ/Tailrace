package com.tailrace.app.engine

import com.tailrace.app.engine.android.TrackEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackEndTest {
    private fun end(vararg times: Long) = TrackEnd().apply { times.forEach { add(it) } }.time()

    @Test
    fun theLastPictureShowsAsLongAsTheOneBefore() {
        for (frame in listOf(16_667L, 33_333L, 40_000L, 66_667L)) assertEquals(5 * frame, end(0, frame, 2 * frame, 3 * frame, 4 * frame))
    }

    @Test
    fun picturesNeedntComeInTheOrderTheyAreShown() = assertEquals(500L, end(0, 400, 200, 100, 300))

    @Test
    fun soundSaysHowLongItLasts() =
        assertEquals("the last piece is shorter", 1_100L, TrackEnd().apply { add(0, 500); add(500, 500); add(1_000, 100) }.time())

    @Test
    fun whereThereIsLittleToGoBy() {
        assertNull(end())
        assertEquals(40_000L, end(0))
        assertEquals("a picture sent twice", 200L, end(0, 100, 100))
        assertEquals("one that stood still for a minute", 61_000_000L, end(0, 60_000_000))
    }
}
