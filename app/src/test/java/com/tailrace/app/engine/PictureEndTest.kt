package com.tailrace.app.engine

import com.tailrace.app.engine.android.PictureEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PictureEndTest {
    private fun end(vararg times: Long) = PictureEnd().apply { times.forEach(::add) }.time()

    @Test
    fun picturesThatStartAfterTheSoundLastThatMuchLonger() =
        assertEquals(23L + 160 + 40 + 23, end(23, 23 + 120, 23 + 40, 23 + 80, 23 + 160))

    @Test
    fun theLastShownNeedntBeTheLastStored() = assertEquals(10L + 160 + 40 + 10, end(10, 10 + 160, 10 + 80, 10 + 40, 10 + 120))

    /** The sound can start long before: the last picture isn't to stand still for all that time. */
    @Test
    fun theyLastNoLongerThanPicturesWait() = assertEquals(3000L + 160 + 40 + 80, end(3000, 3000 + 120, 3000 + 40, 3000 + 80, 3000 + 160))

    /** Without it the last one shown would have no time at all. */
    @Test
    fun picturesThatStartAtOnceEndWhenTheLastIsOver() = assertEquals(120L + 40, end(0, 120, 40, 80))

    @Test
    fun othersNeedNothing() {
        assertNull("in order", end(23, 63, 103))
        assertNull("none", end())
    }
}
