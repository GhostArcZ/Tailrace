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

    @Test
    fun othersNeedNothing() {
        assertNull("from the start", end(0, 120, 40, 80))
        assertNull("in order", end(23, 63, 103))
        assertNull("none", end())
    }
}
