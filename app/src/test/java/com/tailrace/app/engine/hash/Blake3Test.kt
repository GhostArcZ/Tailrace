package com.tailrace.app.engine.hash

import org.bouncycastle.crypto.digests.Blake3Digest
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.random.Random

/** The app's own BLAKE3 against Bouncy Castle's, at the lengths where blocks, chunks and the tree over them change. */
class Blake3Test {
    private fun reference(bytes: ByteArray): ByteArray {
        val digest = Blake3Digest()
        digest.update(bytes, 0, bytes.size)
        return ByteArray(digest.digestSize).also { digest.doFinal(it, 0) }
    }

    @Test
    fun `the same as another implementation at every edge`() {
        val edges = listOf(0, 1, 63, 64, 65, 127, 128, 1023, 1024, 1025, 2047, 2048, 2049, 3072, 3073, 4096, 5121, 8192, 16_384, 31_744, 65_536, 102_400, 1_000_003)
        for (length in edges) {
            val bytes = Random(length).nextBytes(length)
            assertArrayEquals("$length bytes", reference(bytes), Blake3().apply { update(bytes, 0, length) }.digest())
        }
    }

    @Test
    fun `how the bytes are handed over makes no difference`() {
        val bytes = Random(7).nextBytes(200_000)
        val expected = reference(bytes)
        for (seed in 0 until 20) {
            val random = Random(seed)
            val hash = Blake3()
            var at = 0
            while (at < bytes.size) {
                val n = minOf(random.nextInt(1, if (seed % 2 == 0) 100 else 9_000), bytes.size - at)
                hash.update(bytes, at, n)
                at += n
            }
            assertArrayEquals("split $seed", expected, hash.digest())
        }
    }
}
