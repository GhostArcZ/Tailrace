package com.tailrace.app.engine.hash

/**
 * The BLAKE3 hash (github.com/BLAKE3-team/BLAKE3-specs): 32 bytes, without a key, fed piece by piece.
 * Written here because the only library that has it brings a whole cryptography suite along.
 *
 * A message is cut into chunks of 1024 bytes, each read in blocks of 64. The chunks are the leaves of a
 * binary tree: finished subtrees wait on [stack] until the one beside them is finished too.
 */
internal class Blake3 {
    private val chainingValue = IV.copyOf()

    /** The block being gathered. It is worked in only once more comes after it: the last one is treated differently. */
    private val block = ByteArray(BLOCK_BYTES)
    private var blockSize = 0
    private var blocksDone = 0
    private var chunk = 0L

    /** Chaining values of finished subtrees, eight words each, the biggest first: one for every bit set in [chunk]. */
    private val stack = IntArray(MAX_DEPTH * CV_WORDS)
    private var stacked = 0

    private val words = IntArray(BLOCK_WORDS)
    private val out = IntArray(CV_WORDS)

    fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        var at = offset
        var left = length
        while (left > 0) {
            if (blockSize == BLOCK_BYTES) {
                load(block, 0)
                blockDone()
                blockSize = 0
            }
            if (blockSize == 0) {
                // Whole blocks straight from the input, but for the last.
                while (left > BLOCK_BYTES) {
                    load(bytes, at)
                    blockDone()
                    at += BLOCK_BYTES
                    left -= BLOCK_BYTES
                }
            }
            val take = minOf(left, BLOCK_BYTES - blockSize)
            bytes.copyInto(block, blockSize, at, at + take)
            blockSize += take
            at += take
            left -= take
        }
    }

    /** The hash of all that was given to [update]; that may go on afterwards. */
    fun digest(): ByteArray {
        block.fill(0, blockSize, BLOCK_BYTES)
        load(block, 0)
        var cv = chainingValue
        var size = blockSize
        var counter = chunk
        var flags = startFlag() or CHUNK_END
        val parent = IntArray(CV_WORDS)
        for (i in stacked - 1 downTo 0) {
            compress(cv, counter, size, flags, parent)
            stack.copyInto(words, 0, i * CV_WORDS, (i + 1) * CV_WORDS)
            parent.copyInto(words, CV_WORDS)
            cv = IV
            counter = 0
            size = BLOCK_BYTES
            flags = PARENT
        }
        val root = IntArray(CV_WORDS)
        compress(cv, counter, size, flags or ROOT, root)
        return ByteArray(HASH_BYTES) { i -> (root[i ushr 2] ushr (8 * (i and 3))).toByte() }
    }

    private fun startFlag() = if (blocksDone == 0) CHUNK_START else 0

    /** [words] holds a full block that isn't the message's last. */
    private fun blockDone() {
        val last = blocksDone == BLOCKS_IN_CHUNK - 1
        compress(chainingValue, chunk, BLOCK_BYTES, startFlag() or if (last) CHUNK_END else 0, out)
        if (!last) {
            out.copyInto(chainingValue)
            blocksDone++
            return
        }
        chunk++
        // Joined with each finished subtree of its own size, as many as the new count of chunks ends in zeros.
        var count = chunk
        while (count and 1L == 0L) {
            stacked--
            stack.copyInto(words, 0, stacked * CV_WORDS, (stacked + 1) * CV_WORDS)
            out.copyInto(words, CV_WORDS)
            compress(IV, 0, BLOCK_BYTES, PARENT, out)
            count = count ushr 1
        }
        out.copyInto(stack, stacked * CV_WORDS)
        stacked++
        IV.copyInto(chainingValue)
        blocksDone = 0
    }

    private fun load(from: ByteArray, offset: Int) {
        var at = offset
        for (i in 0 until BLOCK_WORDS) {
            words[i] = (from[at].toInt() and 0xff) or
                ((from[at + 1].toInt() and 0xff) shl 8) or
                ((from[at + 2].toInt() and 0xff) shl 16) or
                (from[at + 3].toInt() shl 24)
            at += 4
        }
    }

    /** One block ([words]) worked into [cv]; the first half of the state goes to [into], which may be [cv]. */
    @Suppress("LongMethod")
    private fun compress(cv: IntArray, counter: Long, size: Int, flags: Int, into: IntArray) {
        val m = words
        val order = ORDER
        var v0 = cv[0]
        var v1 = cv[1]
        var v2 = cv[2]
        var v3 = cv[3]
        var v4 = cv[4]
        var v5 = cv[5]
        var v6 = cv[6]
        var v7 = cv[7]
        var v8 = IV[0]
        var v9 = IV[1]
        var v10 = IV[2]
        var v11 = IV[3]
        var v12 = counter.toInt()
        var v13 = (counter ushr 32).toInt()
        var v14 = size
        var v15 = flags
        var o = 0
        while (o < order.size) {
            // The columns, then the diagonals.
            v0 += v4 + m[order[o]]; v12 = (v12 xor v0).rotateRight(16); v8 += v12; v4 = (v4 xor v8).rotateRight(12)
            v0 += v4 + m[order[o + 1]]; v12 = (v12 xor v0).rotateRight(8); v8 += v12; v4 = (v4 xor v8).rotateRight(7)
            v1 += v5 + m[order[o + 2]]; v13 = (v13 xor v1).rotateRight(16); v9 += v13; v5 = (v5 xor v9).rotateRight(12)
            v1 += v5 + m[order[o + 3]]; v13 = (v13 xor v1).rotateRight(8); v9 += v13; v5 = (v5 xor v9).rotateRight(7)
            v2 += v6 + m[order[o + 4]]; v14 = (v14 xor v2).rotateRight(16); v10 += v14; v6 = (v6 xor v10).rotateRight(12)
            v2 += v6 + m[order[o + 5]]; v14 = (v14 xor v2).rotateRight(8); v10 += v14; v6 = (v6 xor v10).rotateRight(7)
            v3 += v7 + m[order[o + 6]]; v15 = (v15 xor v3).rotateRight(16); v11 += v15; v7 = (v7 xor v11).rotateRight(12)
            v3 += v7 + m[order[o + 7]]; v15 = (v15 xor v3).rotateRight(8); v11 += v15; v7 = (v7 xor v11).rotateRight(7)
            v0 += v5 + m[order[o + 8]]; v15 = (v15 xor v0).rotateRight(16); v10 += v15; v5 = (v5 xor v10).rotateRight(12)
            v0 += v5 + m[order[o + 9]]; v15 = (v15 xor v0).rotateRight(8); v10 += v15; v5 = (v5 xor v10).rotateRight(7)
            v1 += v6 + m[order[o + 10]]; v12 = (v12 xor v1).rotateRight(16); v11 += v12; v6 = (v6 xor v11).rotateRight(12)
            v1 += v6 + m[order[o + 11]]; v12 = (v12 xor v1).rotateRight(8); v11 += v12; v6 = (v6 xor v11).rotateRight(7)
            v2 += v7 + m[order[o + 12]]; v13 = (v13 xor v2).rotateRight(16); v8 += v13; v7 = (v7 xor v8).rotateRight(12)
            v2 += v7 + m[order[o + 13]]; v13 = (v13 xor v2).rotateRight(8); v8 += v13; v7 = (v7 xor v8).rotateRight(7)
            v3 += v4 + m[order[o + 14]]; v14 = (v14 xor v3).rotateRight(16); v9 += v14; v4 = (v4 xor v9).rotateRight(12)
            v3 += v4 + m[order[o + 15]]; v14 = (v14 xor v3).rotateRight(8); v9 += v14; v4 = (v4 xor v9).rotateRight(7)
            o += BLOCK_WORDS
        }
        into[0] = v0 xor v8
        into[1] = v1 xor v9
        into[2] = v2 xor v10
        into[3] = v3 xor v11
        into[4] = v4 xor v12
        into[5] = v5 xor v13
        into[6] = v6 xor v14
        into[7] = v7 xor v15
    }

    private companion object {
        const val HASH_BYTES = 32
        const val BLOCK_BYTES = 64
        const val BLOCK_WORDS = 16
        const val BLOCKS_IN_CHUNK = 16
        const val CV_WORDS = 8

        /** Enough for 2^54 chunks: 2^64 bytes. */
        const val MAX_DEPTH = 55

        const val CHUNK_START = 1
        const val CHUNK_END = 2
        const val PARENT = 4
        const val ROOT = 8

        /** SHA-256's, as BLAKE3 has it. */
        val IV = intArrayOf(
            0x6a09e667, 0xbb67ae85.toInt(), 0x3c6ef372, 0xa54ff53a.toInt(),
            0x510e527f, 0x9b05688c.toInt(), 0x1f83d9ab, 0x5be0cd19,
        )

        private val PERMUTATION = intArrayOf(2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8)

        /** Which word of the block each step takes, for the seven rounds one after another. */
        val ORDER: IntArray = IntArray(7 * BLOCK_WORDS).also { order ->
            for (i in 0 until BLOCK_WORDS) order[i] = i
            for (i in BLOCK_WORDS until order.size) order[i] = order[i - BLOCK_WORDS - i % BLOCK_WORDS + PERMUTATION[i % BLOCK_WORDS]]
        }
    }
}
