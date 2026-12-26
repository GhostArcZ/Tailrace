package com.tailrace.app.engine.hash

import com.tailrace.app.domain.model.HashAlgorithm
import com.tailrace.app.engine.hash.HashInput.Check
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Expected values computed independently with Python's hashlib, zlib and the blake3 package. */
class HashVectorsTest {
    private val abc = "abc".toByteArray()
    private val fox = "The quick brown fox jumps over the lazy dog".toByteArray()

    private fun hex(algorithm: HashAlgorithm, bytes: ByteArray) = Hasher.hexOf(algorithm, bytes)

    @Test
    fun emptyInput() {
        val empty = ByteArray(0)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hex(HashAlgorithm.SHA256, empty))
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", hex(HashAlgorithm.SHA1, empty))
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", hex(HashAlgorithm.MD5, empty))
        assertEquals("00000000", hex(HashAlgorithm.CRC32, empty))
        assertEquals("af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262", hex(HashAlgorithm.BLAKE3, empty))
        assertEquals(
            "cf83e1357eefb8bdf1542850d66d8007d620e4050b5715dc83f4a921d36ce9ce47d0d13c5d85f2b0ff8318d2877eec2f63b931bd47417a81a538327af927da3e",
            hex(HashAlgorithm.SHA512, empty),
        )
    }

    @Test
    fun abc() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex(HashAlgorithm.SHA256, abc))
        assertEquals(
            "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f",
            hex(HashAlgorithm.SHA512, abc),
        )
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", hex(HashAlgorithm.SHA1, abc))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", hex(HashAlgorithm.MD5, abc))
        assertEquals("352441c2", hex(HashAlgorithm.CRC32, abc))
        assertEquals("6437b3ac38465133ffb63b75273a8db548c558465d79db03fd359c6cd5bd9d85", hex(HashAlgorithm.BLAKE3, abc))
    }

    @Test
    fun quickBrownFox() {
        assertEquals("d7a8fbb307d7809469ca9abcb0082e4f8d5651e46d3cdb762d02d0bf37c9e592", hex(HashAlgorithm.SHA256, fox))
        assertEquals("2fd4e1c67a2d28fced849ee1bb76e7391b93eb12", hex(HashAlgorithm.SHA1, fox))
        assertEquals("9e107d9d372bb6826bd81d3542a419d6", hex(HashAlgorithm.MD5, fox))
        assertEquals("414fa339", hex(HashAlgorithm.CRC32, fox))
        assertEquals("2f1514181aadccd913abd94cfa592701a5686ab23f8df1dff1b74710febc6d4a", hex(HashAlgorithm.BLAKE3, fox))
    }

    @Test
    fun streamingAcrossChunksMatchesAndReportsProgress() = runBlocking {
        // 1,054,200 bytes: more than the 1 MiB read buffer and many BLAKE3 chunks.
        val big = ByteArray(251 * 4200) { (it % 251).toByte() }
        val progress = mutableListOf<Float>()
        val sha = FileHasher.hash({ big.inputStream() }, big.size.toLong(), HashAlgorithm.SHA256) { progress += it }
        assertEquals("b69ccd834ed854f356ead65c5e6c20c2b91f6bdaa2ef561d1f0e3e024d010a67", sha)
        assertEquals("ff36c0b89db9104ae56c29c62d2f0c7c5f4890b162c5eaf69924a537fe9d8cc3", FileHasher.hash({ big.inputStream() }, null, HashAlgorithm.BLAKE3))
        assertEquals("6a98fb59", FileHasher.hash({ big.inputStream() }, null, HashAlgorithm.CRC32))
        assertTrue(progress.isNotEmpty())
        assertEquals(1f, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> b >= a })
    }
}

class HashInputTest {
    private val sha256 = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"

    @Test
    fun normalizesCommonPasteFormats() {
        assertEquals(sha256, HashInput.normalize("  ${sha256.uppercase()}  "))
        assertEquals(sha256, HashInput.normalize("sha256:$sha256"))
        assertEquals(sha256, HashInput.normalize("SHA-256 = $sha256"))
        assertEquals(sha256, HashInput.normalize("$sha256  ubuntu-26.04.iso"))
        assertEquals(sha256, HashInput.normalize("SHA256 (ubuntu-26.04.iso) = $sha256"))
        assertEquals(sha256, HashInput.normalize(sha256.chunked(8).joinToString(" ")))
    }

    @Test
    fun detectsAlgorithmFromLength() {
        assertEquals(HashAlgorithm.CRC32, HashInput.detect("cbf43926", HashAlgorithm.SHA256))
        assertEquals(HashAlgorithm.MD5, HashInput.detect("900150983cd24fb0d6963f7d28e17f72", HashAlgorithm.SHA256))
        assertEquals(HashAlgorithm.SHA1, HashInput.detect("a9993e364706816aba3e25717850c26c9cd0d89d", HashAlgorithm.MD5))
        assertEquals(HashAlgorithm.SHA256, HashInput.detect(sha256, HashAlgorithm.MD5))
        assertEquals("64 chars keeps BLAKE3 when chosen", HashAlgorithm.BLAKE3, HashInput.detect(sha256, HashAlgorithm.BLAKE3))
        assertEquals(HashAlgorithm.SHA512, HashInput.detect("a".repeat(128), HashAlgorithm.SHA256))
        assertNull(HashInput.detect("abc", HashAlgorithm.SHA256))
        assertNull(HashInput.detect("zz".repeat(16), HashAlgorithm.SHA256))
    }

    @Test
    fun validatesLengthAndCharacters() {
        assertEquals(Check.Empty, HashInput.check("   ", HashAlgorithm.SHA256))
        assertEquals(Check.Valid(sha256), HashInput.check(sha256.uppercase(), HashAlgorithm.SHA256))
        assertEquals(Check.WrongLength(expected = 32, actual = 64), HashInput.check(sha256, HashAlgorithm.MD5))
        assertEquals(Check.NotHex, HashInput.check("xyz", HashAlgorithm.MD5))
    }

    @Test
    fun matchingIgnoresCaseAndFormatting() {
        assertTrue(HashInput.matches("SHA256:${sha256.uppercase()}", sha256))
        assertEquals("9f86d0…0a08", HashInput.short(sha256))
    }
}
