package com.tailrace.app.engine.hash

import com.tailrace.app.domain.model.HashAlgorithm

/** Cleans up and checks a hash the user pasted or typed. */
object HashInput {
    sealed interface Check {
        data object Empty : Check
        data class Valid(val hex: String) : Check
        data object NotHex : Check
        data class WrongLength(val expected: Int, val actual: Int) : Check
    }

    private val hex = Regex("^[0-9a-f]+$")
    private val bsdLine = Regex("""^\s*[A-Za-z0-9-]+\s*\(.*\)\s*=\s*([0-9A-Fa-f]+)\s*$""")
    private val prefix = Regex("""^(sha-?256|sha-?512|sha-?1|md5|crc-?32|blake3)\s*[:=]\s*""", RegexOption.IGNORE_CASE)
    private val knownLengths = HashAlgorithm.entries.map { it.hexLength }.toSet()

    /**
     * Lowercase hex with spaces removed. Also accepts `sha256:…`, a `sha256sum` line
     * (`<hash>  <file>`) and a BSD-style line (`SHA256 (file) = <hash>`).
     */
    fun normalize(raw: String): String {
        val text = raw.trim()
        bsdLine.matchEntire(text)?.let { return it.groupValues[1].lowercase() }
        val noPrefix = text.replace(prefix, "")
        val words = noPrefix.split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.lowercase() }
        // "<hash>  <file name>": the first word is the hash when what follows isn't hex.
        // A hash shown in groups ("9f86d081 884c7d65 …") is all hex, so it is joined instead.
        val first = words.firstOrNull().orEmpty()
        val restIsHex = words.drop(1).all { hex.matches(it) }
        if (words.size > 1 && !restIsHex && first.length in knownLengths && hex.matches(first)) return first
        val joined = words.joinToString("")
        // "<hash>  2024": a file name can be all hex too. Groups are shorter than a hash of this length, and make one together.
        if (words.size == 2 && restIsHex && first.length in knownLengths && first.length > HashAlgorithm.CRC32.hexLength && joined.length !in knownLengths) return first
        return joined
    }

    /**
     * Algorithm implied by the length. 64 characters fit SHA-256 and BLAKE3: keep [current]
     * when it's one of those, otherwise pick SHA-256.
     */
    fun detect(normalized: String, current: HashAlgorithm): HashAlgorithm? {
        if (!hex.matches(normalized)) return null
        return when (normalized.length) {
            HashAlgorithm.CRC32.hexLength -> HashAlgorithm.CRC32
            HashAlgorithm.MD5.hexLength -> HashAlgorithm.MD5
            HashAlgorithm.SHA1.hexLength -> HashAlgorithm.SHA1
            HashAlgorithm.SHA256.hexLength ->
                if (current == HashAlgorithm.BLAKE3) HashAlgorithm.BLAKE3 else HashAlgorithm.SHA256
            HashAlgorithm.SHA512.hexLength -> HashAlgorithm.SHA512
            else -> null
        }
    }

    fun check(raw: String, algorithm: HashAlgorithm): Check {
        val value = normalize(raw)
        return when {
            value.isEmpty() -> Check.Empty
            !hex.matches(value) -> Check.NotHex
            value.length != algorithm.hexLength -> Check.WrongLength(algorithm.hexLength, value.length)
            else -> Check.Valid(value)
        }
    }

    fun matches(expected: String, actual: String): Boolean = normalize(expected) == actual.lowercase()

    /** `9f86d0…0a08`, for badges. */
    fun short(hash: String, keep: Int = 6): String =
        if (hash.length <= keep * 2 + 1) hash else "${hash.take(keep)}…${hash.takeLast(4)}"
}
