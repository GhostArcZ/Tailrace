package com.tailrace.app.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException
import kotlin.random.Random

class ChannelCopyTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun aFileOfSeveralStepsIsCopiedWhole() {
        val bytes = Random(1).nextBytes(20 * 1024 * 1024 + 7)
        val from = temp.newFile().apply { writeBytes(bytes) }
        val to = temp.newFile().apply { writeText("abc") }
        var checks = 0

        RandomAccessFile(to, "rw").use { out -> from.inputStream().channel.use { assertEquals(bytes.size.toLong(), out.channel.appendAll(it, at = 3) { checks++ }) } }

        assertArrayEquals("abc".toByteArray() + bytes, to.readBytes())
        assertTrue("asked $checks times whether to go on", checks > 1)
    }

    @Test(expected = CancellationException::class)
    fun aStoppedCopyEnds() {
        val from = temp.newFile().apply { writeBytes(ByteArray(10)) }
        RandomAccessFile(temp.newFile(), "rw").use { out -> from.inputStream().channel.use { out.channel.appendAll(it, at = 0) { throw CancellationException() } } }
    }
}
