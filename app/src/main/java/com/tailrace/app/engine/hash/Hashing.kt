package com.tailrace.app.engine.hash

import com.tailrace.app.domain.model.HashAlgorithm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.digests.Blake3Digest
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32

/** Incremental hash of one algorithm, producing lowercase hex. */
interface Hasher {
    fun update(bytes: ByteArray, offset: Int, length: Int)

    fun hex(): String

    companion object {
        fun of(algorithm: HashAlgorithm): Hasher = when (algorithm) {
            HashAlgorithm.SHA256 -> DigestHasher(MessageDigest.getInstance("SHA-256"))
            HashAlgorithm.SHA512 -> DigestHasher(MessageDigest.getInstance("SHA-512"))
            HashAlgorithm.SHA1 -> DigestHasher(MessageDigest.getInstance("SHA-1"))
            HashAlgorithm.MD5 -> DigestHasher(MessageDigest.getInstance("MD5"))
            HashAlgorithm.CRC32 -> Crc32Hasher()
            HashAlgorithm.BLAKE3 -> Blake3Hasher()
        }

        fun hexOf(algorithm: HashAlgorithm, bytes: ByteArray): String =
            of(algorithm).apply { update(bytes, 0, bytes.size) }.hex()
    }
}

private class DigestHasher(private val digest: MessageDigest) : Hasher {
    override fun update(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
    override fun hex(): String = digest.digest().toHex()
}

private class Crc32Hasher : Hasher {
    private val crc = CRC32()
    override fun update(bytes: ByteArray, offset: Int, length: Int) = crc.update(bytes, offset, length)

    /** Big-endian, 8 hex digits, as `crc32` tools print it. */
    override fun hex(): String = "%08x".format(crc.value)
}

private class Blake3Hasher : Hasher {
    private val digest = Blake3Digest()
    override fun update(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
    override fun hex(): String = ByteArray(digest.digestSize).also { digest.doFinal(it, 0) }.toHex()
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/** Streams a file through a [Hasher] off the main thread, reporting progress from 0 to 1. */
object FileHasher {
    private const val BUFFER_BYTES = 1 shl 20
    private const val PROGRESS_STEP = 0.01f

    suspend fun hash(
        open: () -> InputStream,
        sizeBytes: Long?,
        algorithm: HashAlgorithm,
        onProgress: (Float) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        val hasher = Hasher.of(algorithm)
        val buffer = ByteArray(BUFFER_BYTES)
        var done = 0L
        var reported = -1f
        open().use { input ->
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                hasher.update(buffer, 0, read)
                done += read
                if (sizeBytes != null && sizeBytes > 0) {
                    val fraction = (done.toFloat() / sizeBytes).coerceIn(0f, 1f)
                    if (fraction - reported >= PROGRESS_STEP) {
                        reported = fraction
                        onProgress(fraction)
                    }
                }
            }
        }
        onProgress(1f)
        hasher.hex()
    }
}
