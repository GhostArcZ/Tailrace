package com.tailrace.app.engine.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PartContentTest {
    @get:Rule val temp = TemporaryFolder()

    private val ts = HlsFixtures.bytes("ts/seg0.ts")

    private fun file(bytes: ByteArray) = temp.newFile().apply { writeBytes(bytes) }

    private fun packets(bytes: ByteArray) = PartContent.packets(file(bytes))

    @Test
    fun `a whole part is joined whole`() {
        assertEquals(0L until ts.size, packets(ts))
    }

    @Test
    fun `half a packet at the end is left out`() {
        assertEquals(0L until ts.size - 188L, packets(ts.copyOf(ts.size - 100)))
        assertEquals(0L until ts.size, packets(ts + ByteArray(50)))
    }

    @Test
    fun `what comes before the first packet is left out`() {
        val before = ByteArray(1_234) { (it * 31).toByte() }
        assertEquals(before.size.toLong() until (before.size + ts.size).toLong(), packets(before + ts))
        assertEquals(70L until 70L + ts.size, packets(ByteArray(70) { 1 } + ts))
    }

    @Test
    fun `what isn't a transport stream is left alone`() {
        val sound = ByteArray(5_000) { (it * 7).toByte() }
        assertEquals(0L until 5_000, packets(sound))
        assertEquals(0L until 300, packets(ByteArray(300) { 0x47 }))
        assertTrue(packets(ByteArray(0)).isEmpty())
        // Packets of 192 bytes, as some recorders write them.
        val other = ByteArray(192 * 20) { if (it % 192 == 4) 0x47 else 0 }
        assertEquals(0L until other.size, packets(other))
    }

    @Test
    fun `a web page is told from a part`() {
        assertTrue(PartContent.isWebPage(file("\n <!DOCTYPE html><title>Sign in</title>".toByteArray())))
        assertTrue(PartContent.isWebPage(file("\uFEFF<HTML><body>Error</body>".toByteArray())))
        assertFalse(PartContent.isWebPage(file(ts)))
        assertFalse(PartContent.isWebPage(file(ByteArray(0))))
        assertFalse(PartContent.isWebPage(file(HlsFixtures.bytes("fmp4/init.mp4"))))
    }

    @Test
    fun `a picture that begins like a packet is left out as well`() {
        // "GIF89a", and as long as makes the whole a number of packets.
        val packet = ByteArray(188) { if (it == 0) 0x47 else 1 }
        val stream = (1..8).fold(ByteArray(0)) { all, _ -> all + packet }
        val gif = "GIF89a".toByteArray() + ByteArray(188 - 6) { 2 }
        assertEquals(188L until 188L * 9, packets(gif + stream))
    }
}
